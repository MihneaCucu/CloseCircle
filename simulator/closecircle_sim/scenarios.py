"""The scenarios, as plans of steps that the runner plays in real time.

A plan is a list of steps. Members are numbered by their position in the scenario's member list (0 is the one who
moves in single-member scenarios). Every point is recorded "now" when its step runs: the backend refuses points from
before sharing was switched on and points from the future, so the simulator cannot invent other timestamps. The only
way to send an old point is the one a real phone has: keep it while offline (Record) and send it later (Flush).

The zone rule on the backend (ZonePresence) needs 2 consecutive points on a new side to confirm a change, and the
first confirmation only sets the baseline. So every scenario starts with 2 points well outside the zone.
"""
from dataclasses import dataclass, field, replace

from . import geo

SCENARIOS = ("WALK", "ZONE_CROSSING", "BORDER_OSCILLATION", "POOR_ACCURACY", "CONNECTION_LOSS", "DELAYED_UPDATES",
             "REVOCATION", "TEMPORARY_EXPIRY")

GOOD_ACCURACY_M = 10.0
POOR_ACCURACY_M = 1200.0  # SE-05's example; the backend ignores anything worse than 500 m for zones
BORDER_MARGIN_M = 15.0  # how far inside/outside the border an oscillating point is
TEMPORARY_SHARING_MINUTES = 1  # the shortest duration the sharing API accepts
FAST_INTERVAL_S = 5  # TEMPORARY_EXPIRY has to enter the zone within that minute


@dataclass(frozen=True)
class Point:
    latitude: float
    longitude: float
    accuracy_m: float


@dataclass(frozen=True)
class Upload:
    """Send a point recorded now. ``expect_rejected``: the backend should refuse it (sharing is off)."""
    member: int
    point: Point
    note: str = ""
    expect_rejected: bool = False


@dataclass(frozen=True)
class Record:
    """Keep a point recorded now on the device, without sending it (offline, or held back)."""
    member: int
    point: Point
    note: str = ""


@dataclass(frozen=True)
class Flush:
    """Send every kept point of the member, oldest first, as a phone does on reconnecting (CF-18)."""
    member: int
    note: str = ""


@dataclass(frozen=True)
class Wait:
    seconds: float


@dataclass(frozen=True)
class Share:
    """Switch sharing on, permanently or for ``minutes``. This also resets the consent time on the backend."""
    member: int
    minutes: int = None


@dataclass(frozen=True)
class Revoke:
    member: int


@dataclass(frozen=True)
class Mark:
    """A named moment in the run report; scenario verification (T-19) compares results against these."""
    name: str


@dataclass
class Plan:
    scenario: str
    expected: str
    steps: list = field(default_factory=list)

    def duration_s(self):
        return sum(step.seconds for step in self.steps if isinstance(step, Wait))


@dataclass(frozen=True)
class Zone:
    latitude: float
    longitude: float
    radius_m: float

    def point(self, distance_m, bearing_deg, accuracy_m=GOOD_ACCURACY_M):
        lat, lon = geo.destination(self.latitude, self.longitude, distance_m, bearing_deg)
        return Point(lat, lon, accuracy_m)


def build(scenario, zone, members, rng, interval_s=15, offline_s=1800, walk_s=120):
    """The plan for ``scenario`` with ``members`` moving members (at least 1). ``rng`` is a seeded random.Random."""
    if scenario not in SCENARIOS:
        raise ValueError(f"unknown scenario {scenario!r}; choose one of {', '.join(SCENARIOS)}")
    if members < 1:
        raise ValueError("a scenario needs at least one member")
    if interval_s <= 0 or offline_s <= 0 or walk_s <= 0:
        raise ValueError("interval, offline time and walk time must be positive")
    builder = _BUILDERS[scenario]
    if scenario == "WALK":
        return builder(zone, members, rng, interval_s, walk_s)
    first = rng.uniform(0, 360)  # which side of the zone the first member comes from
    # Every selected member plays the scenario, each from another side of the zone, spread evenly around it.
    plans = []
    for m in range(members):
        bearing = (first + 360 * m / members) % 360
        if scenario == "CONNECTION_LOSS":
            plans.append(builder(zone, bearing, interval_s, offline_s))
        else:
            plans.append(builder(zone, bearing, interval_s))
    return _together(plans)


def _together(plans):
    """Merges one-member plans (member 0 each, same steps apart from positions) into one plan where member m follows
    plans[m]: everyone does each step at the same moment, and the waits and marks are shared."""
    if len(plans) == 1:
        return plans[0]
    merged = Plan(plans[0].scenario, plans[0].expected + " Every selected member does this at the same time.")
    if len({tuple(type(step) for step in p.steps) for p in plans}) != 1:
        raise ValueError(f"{plans[0].scenario}: the members' plans do not have the same steps")
    for steps in zip(*(p.steps for p in plans)):
        if isinstance(steps[0], (Wait, Mark)):
            merged.steps.append(steps[0])
        else:
            merged.steps += [replace(step, member=m) for m, step in enumerate(steps)]
    return merged


def _baseline(zone, bearing, interval_s, member=0):
    """Two points far outside: sets (or restores) "outside" as the confirmed state before the scenario proper."""
    far = zone.point(zone.radius_m * 3, bearing)
    return [Upload(member, far, "baseline"), Wait(interval_s), Upload(member, far, "baseline"), Wait(interval_s),
            Mark("baseline-done")]


def _walk(zone, members, rng, interval_s, walk_s):
    plan = Plan("WALK", "Every moving member shows up on the map with a fresh, accurate position.")
    positions = []
    for _ in range(members):
        positions.append(geo.destination(zone.latitude, zone.longitude, rng.uniform(0, zone.radius_m * 2),
                                         rng.uniform(0, 360)))
    for step in range(max(1, int(walk_s // interval_s))):
        for m in range(members):
            lat, lon = positions[m]
            # Stay within 3 radii of the zone: turn back towards it when too far away.
            if geo.distance_m(lat, lon, zone.latitude, zone.longitude) > zone.radius_m * 3:
                heading = geo.bearing(lat, lon, zone.latitude, zone.longitude)
            else:
                heading = rng.uniform(0, 360)
            positions[m] = geo.destination(lat, lon, rng.uniform(20, 60), heading)
            plan.steps.append(Upload(m, Point(*positions[m], round(rng.uniform(5, 35), 1)), f"walk {step + 1}"))
        plan.steps.append(Wait(interval_s))
    return plan


def _zone_crossing(zone, bearing, interval_s):
    plan = Plan("ZONE_CROSSING", "After baseline-done: one ZONE_ENTRY and then one ZONE_EXIT for every other member.")
    plan.steps += _baseline(zone, bearing, interval_s)
    r = zone.radius_m
    for distance, note in [(r * 2, "approaching"), (r * 1.3, "approaching"), (r * 0.5, "inside"),
                           (r * 0.2, "inside: entry confirmed"), (r * 0.3, "inside"), (r * 1.5, "outside"),
                           (r * 2.5, "outside: exit confirmed")]:
        plan.steps += [Upload(0, zone.point(distance, bearing), note), Wait(interval_s)]
    plan.steps.append(Mark("crossing-done"))
    return plan


def _border_oscillation(zone, bearing, interval_s):
    plan = Plan("BORDER_OSCILLATION",
                "After baseline-done: no zone notification, although the member crosses the border 10 times (SE-08).")
    plan.steps += _baseline(zone, bearing, interval_s)
    for k in range(10):
        inside = k % 2 == 0
        distance = zone.radius_m - BORDER_MARGIN_M if inside else zone.radius_m + BORDER_MARGIN_M
        plan.steps += [Upload(0, zone.point(distance, bearing), "border, inside" if inside else "border, outside"),
                       Wait(interval_s)]
    plan.steps.append(Mark("oscillation-done"))
    return plan


def _poor_accuracy(zone, bearing, interval_s):
    plan = Plan("POOR_ACCURACY", "After baseline-done: no zone notification; the latest position is marked as poor "
                "accuracy (SE-05, CF-16).")
    plan.steps += _baseline(zone, bearing, interval_s)
    for k in range(6):
        distance = zone.radius_m * (0.4 if k % 2 == 0 else 0.8)
        plan.steps += [Upload(0, zone.point(distance, bearing, POOR_ACCURACY_M), "inside, 1200 m accuracy"),
                       Wait(interval_s)]
    plan.steps.append(Mark("poor-accuracy-done"))
    return plan


def _connection_loss(zone, bearing, interval_s, offline_s):
    plan = Plan("CONNECTION_LOSS",
                "While offline the member's position ages from recent to last known. On reconnecting the kept points "
                "are sent in order: the newest becomes the position, and the arrival during the outage is notified "
                "with its real time, marked delayed if it was more than 15 minutes ago (SE-01, CF-18, CF-24).")
    plan.steps += _baseline(zone, bearing, interval_s)
    plan.steps.append(Mark("offline"))
    count = max(4, int(offline_s // interval_s))
    approach = max(2, count // 3)
    for k in range(count):
        if k < approach:
            distance = zone.radius_m * (2.5 - 1.3 * k / max(1, approach - 1))  # 2.5r → 1.2r, still outside
            note = "offline, outside"
        else:
            distance = zone.radius_m * 0.3
            note = "offline, inside"
        plan.steps += [Record(0, zone.point(distance, bearing), note), Wait(interval_s)]
    plan.steps += [Mark("reconnect"), Flush(0, "reconnected: sending kept points"), Mark("reconnected")]
    return plan


def _delayed_updates(zone, bearing, interval_s):
    plan = Plan("DELAYED_UPDATES", "The held-back point is older than the newest one when it arrives, so the "
                "latest position stays the newest point (SE-02, CF-15).")
    plan.steps += _baseline(zone, bearing, interval_s)
    r = zone.radius_m
    plan.steps += [
        Upload(0, zone.point(r * 2, bearing), "A"), Wait(interval_s),
        Record(0, zone.point(r * 2.2, bearing + 20), "M, held back"), Wait(interval_s),
        Upload(0, zone.point(r * 2.4, bearing + 40), "B, newest"), Mark("newest-sent"), Wait(interval_s),
        Flush(0, "M arrives late"), Mark("delayed-sent"),
    ]
    return plan


def _revocation(zone, bearing, interval_s):
    plan = Plan("REVOCATION", "After baseline-done: one point inside starts an arrival that is never confirmed. "
                "After revoke the member disappears from the map within 5 s, further points are refused and no "
                "ZONE_ENTRY is sent (SE-03, CF-25, CNF-05). Sharing is switched back on at the end.")
    plan.steps += _baseline(zone, bearing, interval_s)
    inside = zone.point(zone.radius_m * 0.3, bearing)
    plan.steps += [
        Upload(0, inside, "inside: arrival not yet confirmed"), Wait(interval_s),
        Mark("revoke"), Revoke(0), Mark("revoked"),
        Upload(0, inside, "inside after revoking", expect_rejected=True), Wait(interval_s),
        Upload(0, inside, "inside after revoking", expect_rejected=True),
        Mark("revocation-done"), Share(0),
    ]
    return plan


def _temporary_expiry(zone, bearing, interval_s):
    del interval_s  # the whole entry has to fit in the one-minute sharing window
    plan = Plan("TEMPORARY_EXPIRY", "Sharing for 1 minute: the member enters the zone (one ZONE_ENTRY), sharing "
                "expires while inside, the member disappears from the map and leaving sends no ZONE_EXIT (SE-04). "
                "Sharing is switched back on at the end.")
    far = zone.point(zone.radius_m * 3, bearing)
    inside = zone.point(zone.radius_m * 0.3, bearing)
    plan.steps += [
        Share(0, TEMPORARY_SHARING_MINUTES), Mark("temporary-sharing-on"),
        Upload(0, far, "baseline"), Wait(FAST_INTERVAL_S), Upload(0, far, "baseline"), Wait(FAST_INTERVAL_S),
        Mark("baseline-done"),
        Upload(0, inside, "inside"), Wait(FAST_INTERVAL_S), Upload(0, inside, "inside: entry confirmed"),
        Mark("entered"),
        # 4 points took 15 s; wait until the minute is over, with a margin.
        Wait(TEMPORARY_SHARING_MINUTES * 60 - 3 * FAST_INTERVAL_S + 10), Mark("expired"),
        Upload(0, far, "left after expiry", expect_rejected=True), Wait(FAST_INTERVAL_S),
        Upload(0, far, "left after expiry", expect_rejected=True),
        Mark("expiry-done"), Share(0),
    ]
    return plan


_BUILDERS = {
    "WALK": _walk,
    "ZONE_CROSSING": _zone_crossing,
    "BORDER_OSCILLATION": _border_oscillation,
    "POOR_ACCURACY": _poor_accuracy,
    "CONNECTION_LOSS": _connection_loss,
    "DELAYED_UPDATES": _delayed_updates,
    "REVOCATION": _revocation,
    "TEMPORARY_EXPIRY": _temporary_expiry,
}
