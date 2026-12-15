"""The pass/fail rules of SE-01 – SE-08 (SCRUM-27, T-19).

Every function here works on recorded data only: the run report of a scenario, what the observer (the group's
owner) saw through the API at named moments, and the observer's zone notifications. verify.py collects that data;
keeping the rules separate makes them unit-testable without a backend.

A result is PASS when every check holds, FAIL when one does not, and NOT VERIFIABLE when the backend is not
configured to show the behaviour (for example, no freshness window), so a missing setting never counts as a pass.
"""
from dataclasses import dataclass, field
from datetime import datetime, timedelta

PASS, FAIL, NOT_VERIFIABLE = "PASS", "FAIL", "NOT VERIFIABLE"

DELAYED_AFTER = timedelta(minutes=15)  # CF-24
REVOCATION_LIMIT_S = 5.0  # CNF-05
POOR_ACCURACY_M = 1200.0


@dataclass
class Result:
    se: str
    title: str
    expected: str
    checks: list = field(default_factory=list)  # (ok, text)
    measurements: dict = field(default_factory=dict)
    unverifiable: str = None  # why the behaviour could not be checked

    @property
    def status(self):
        if self.unverifiable:
            return NOT_VERIFIABLE
        return PASS if self.checks and all(ok for ok, _ in self.checks) else FAIL

    def check(self, ok, text):
        self.checks.append((bool(ok), text))
        return bool(ok)


TITLES = {
    "SE-01": ("The device loses its connection for 30 minutes",
              "The location shows as last known with its age; on reconnecting, the stored updates are processed in "
              "order."),
    "SE-02": ("A delayed update arrives after a newer one", "It is ignored for display."),
    "SE-03": ("Sharing is revoked while an arrival notification is pending", "The notification is cancelled."),
    "SE-04": ("Temporary sharing expires while the person is in a zone",
              "No more notifications are sent; the location disappears from the map."),
    "SE-05": ("Poor accuracy (1200 m) near the zone border", "No entry or exit is triggered."),
    "SE-06": ("A member is removed from the group",
              "They immediately lose access to the group's locations, and the others to theirs."),
    "SE-07": ("An invitation is used after it expired", "It is refused with a clear message."),
    "SE-08": ("The position oscillates at the zone border", "The anti-oscillation rule prevents repeated "
              "notifications."),
}


def new_result(se):
    title, expected = TITLES[se]
    return Result(se, title, expected)


# --- helpers over recorded data ---

def ts(text):
    """Parses the API's UTC timestamps (any number of fraction digits, trailing Z)."""
    return datetime.fromisoformat(text.replace("Z", "+00:00"))


def mark(report, name):
    for m in report["marks"]:
        if m["name"] == name:
            return ts(m["at"])
    raise KeyError(f"the run report has no mark {name!r}")


def uploads(report, note_prefix=""):
    return [e for e in report["events"] if e["kind"] == "upload" and e.get("note", "").startswith(note_prefix)]


def zone_events(notifications, member_id, since):
    """The member's zone notifications whose event happened at or after ``since``, oldest event first."""
    events = []
    for n in notifications:
        data = n.get("data") or {}
        if n.get("type") in ("ZONE_ENTRY", "ZONE_EXIT") and data.get("memberId") == member_id \
                and ts(data["eventAt"]) >= since:
            events.append({"type": n["type"], "eventAt": ts(data["eventAt"]), "createdAt": ts(n["createdAt"]),
                           "delayed": bool(data.get("delayed"))})
    return sorted(events, key=lambda e: e["eventAt"])


def _types(events):
    return ", ".join(e["type"] for e in events) or "none"


def _seconds(delta):
    return round(delta.total_seconds(), 1)


# --- the scenarios ---

def se01(report, member_id, at_reconnect, at_reconnected, notifications):
    """CONNECTION_LOSS. ``at_reconnect``/``at_reconnected``: the observer's entry for the member just before and just
    after the kept points were sent (None if the member was not on the map)."""
    r = new_result("SE-01")
    recent_for = ((at_reconnect or {}).get("freshness") or {}).get("recentForSeconds")
    if recent_for is None:
        r.unverifiable = "the backend shows no freshness status: set CLOSECIRCLE_LOCATION_RECENTFORSECONDS (CF-17: 300)"
        return r
    baseline = uploads(report, "baseline")
    kept = uploads(report, "offline")
    offline_for = mark(report, "reconnect") - ts(baseline[-1]["recordedAt"])
    r.measurements["offline"] = f"{_seconds(offline_for)} s"
    if offline_for.total_seconds() <= recent_for:
        r.unverifiable = (f"offline for {_seconds(offline_for)} s, not longer than the {recent_for} s recent window: "
                          "use a longer --offline")
        return r

    before = at_reconnect or {}
    r.check(before.get("freshness", {}).get("status") == "LAST_KNOWN"
            and before.get("location") and ts(before["location"]["recordedAt"]) == ts(baseline[-1]["recordedAt"]),
            f"while offline the observer saw the last point before the outage as LAST_KNOWN "
            f"(saw {before.get('freshness', {}).get('status')})")
    times = [ts(e["recordedAt"]) for e in kept]
    r.check(kept and all(e["outcome"] == "accepted" for e in kept) and times == sorted(times),
            f"all {len(kept)} kept points were accepted, sent oldest first")
    after = at_reconnected or {}
    r.check(after.get("location") and ts(after["location"]["recordedAt"]) == times[-1]
            and after.get("freshness", {}).get("status") == "RECENT",
            "after reconnecting the newest kept point is the position, shown as RECENT")

    events = zone_events(notifications, member_id, mark(report, "baseline-done"))
    first_inside = next((ts(e["recordedAt"]) for e in kept if e.get("note", "").startswith("offline, inside")), None)
    entries = [e for e in events if e["type"] == "ZONE_ENTRY"]
    r.check(len(events) == 1 and len(entries) == 1 and entries[0]["eventAt"] == first_inside,
            f"one ZONE_ENTRY with the real time of the first point inside (got {_types(events)})")
    if entries:
        late = entries[0]["createdAt"] - entries[0]["eventAt"]
        r.measurements["arrival notified after"] = f"{_seconds(late)} s"
        should_be_delayed = late > DELAYED_AFTER
        r.check(entries[0]["delayed"] == should_be_delayed,
                f"marked delayed = {entries[0]['delayed']}, expected {should_be_delayed} "
                f"(notified {_seconds(late)} s after the event; CF-24: more than 15 min)")
    return r


def se02(report, at_end):
    """DELAYED_UPDATES. ``at_end``: the observer's entry for the member after the late point was sent."""
    r = new_result("SE-02")
    newest = uploads(report, "B")[0]
    late = uploads(report, "M")[0]
    r.check(ts(late["recordedAt"]) < ts(newest["recordedAt"]), "the late point M was recorded before B")
    r.check(late["outcome"] == "accepted", f"the late point was stored ({late['outcome']})")
    location = (at_end or {}).get("location")
    r.check(location and ts(location["recordedAt"]) == ts(newest["recordedAt"]),
            "the observer still sees B, the newest point")
    return r


def se03(report, member_id, visible_before, disappeared_after_s, notifications):
    """REVOCATION. ``disappeared_after_s``: seconds from the revocation until the observer no longer saw the member
    (None if still visible after the polling limit)."""
    r = new_result("SE-03")
    r.check(visible_before, "the member was on the observer's map before revoking")
    if disappeared_after_s is not None:
        r.measurements["disappeared after"] = f"{disappeared_after_s:.2f} s"
    r.check(disappeared_after_s is not None and disappeared_after_s <= REVOCATION_LIMIT_S,
            "the member disappeared from the observer's map within 5 s (CNF-05)")
    after = [e for e in uploads(report) if ts(e["at"]) >= mark(report, "revoked")
             and ts(e["at"]) <= mark(report, "revocation-done")]
    r.check(after and all(e["outcome"] == "refused 403 LOCATION_SHARING_DISABLED" for e in after),
            f"the {len(after)} points sent after revoking were refused")
    events = zone_events(notifications, member_id, mark(report, "baseline-done"))
    r.check(not events, f"no zone notification for the pending arrival (got {_types(events)})")
    return r


def se04(report, member_id, visible_inside, gone_after_s, notifications):
    """TEMPORARY_EXPIRY. ``gone_after_s``: seconds after the "expired" mark until the observer no longer saw the
    member (None if still visible)."""
    r = new_result("SE-04")
    events = zone_events(notifications, member_id, mark(report, "baseline-done"))
    expired = mark(report, "expired")
    r.check([e["type"] for e in events] == ["ZONE_ENTRY"] and events[0]["eventAt"] < expired,
            f"exactly one ZONE_ENTRY, while sharing was on (got {_types(events)})")
    r.check(visible_inside, "the member was on the observer's map while inside the zone")
    if gone_after_s is not None:
        r.measurements["gone after expiry check"] = f"{gone_after_s:.2f} s"
    r.check(gone_after_s is not None and gone_after_s <= REVOCATION_LIMIT_S,
            "after the sharing period ended the member was no longer on the observer's map")
    late = [e for e in uploads(report, "left after expiry")]
    r.check(late and all(e["outcome"] == "refused 403 LOCATION_SHARING_DISABLED" for e in late),
            "the points sent after expiry were refused, so leaving the zone notified nobody")
    return r


def se05(report, member_id, at_end, notifications):
    """POOR_ACCURACY. ``at_end``: the observer's entry for the member after the imprecise points."""
    r = new_result("SE-05")
    accuracy = (at_end or {}).get("accuracy")
    if accuracy is None:
        r.unverifiable = ("the backend shows no accuracy status: set CLOSECIRCLE_LOCATION_POORACCURACYTHRESHOLDM "
                          "(CF-16: 500)")
        return r
    poor = uploads(report, "inside, 1200 m")
    r.check(poor and all(e["outcome"] == "accepted" for e in poor),
            f"the {len(poor)} imprecise points were stored (CF-16)")
    events = zone_events(notifications, member_id, mark(report, "baseline-done"))
    r.check(not events, f"no zone notification although the points were inside the zone (got {_types(events)})")
    location = (at_end or {}).get("location") or {}
    r.check(accuracy.get("status") == "POOR" and location.get("accuracyM") == POOR_ACCURACY_M,
            f"the observer sees the position marked POOR (saw {accuracy.get('status')})")
    return r


def se06(observed):
    """Member removal; ``observed`` comes from verify.check_removal."""
    r = new_result("SE-06")
    r.check(observed["visibleBefore"], "the member was on the observer's map before the removal")
    if observed["goneAfterS"] is not None:
        r.measurements["gone from the map after"] = f"{observed['goneAfterS']:.2f} s"
    r.check(observed["goneAfterS"] is not None and observed["goneAfterS"] <= REVOCATION_LIMIT_S,
            "right after the removal the others no longer see the member")
    r.check(observed["latestStatus"] == 404, f"the removed member can no longer read the group's locations "
            f"(got {observed['latestStatus']})")
    r.check(observed["uploadStatus"] == 404, f"the removed member can no longer upload to the group "
            f"(got {observed['uploadStatus']})")
    r.check(not observed["groupStillListed"], "the group is gone from the removed member's group list")
    return r


def se07(observed, max_lifetime_s=300):
    """Expired invitation; ``observed`` comes from verify.check_expired_invitation."""
    r = new_result("SE-07")
    r.measurements["invitation lifetime"] = f"{observed['lifetimeS']:.0f} s"
    if observed["lifetimeS"] > max_lifetime_s:
        r.unverifiable = (f"invitations last {observed['lifetimeS']:.0f} s on this backend: set INVITATION_LIFETIME=1m "
                          "to check expiry without waiting")
        return r
    r.check(observed["listedBefore"], "the invitee saw the invitation while it was valid")
    r.check(not observed["listedAfter"], "after expiry it is no longer in the invitee's list")
    r.check(observed["acceptStatus"] == 409 and observed["acceptCode"] == "INVITATION_EXPIRED",
            f"accepting it is refused with 409 INVITATION_EXPIRED (got {observed['acceptStatus']} "
            f"{observed['acceptCode']})")
    r.check(bool(observed.get("acceptDetail")), f"the refusal explains why: \"{observed.get('acceptDetail')}\"")
    r.check(not observed["memberAfter"], "the invitee did not become a member")
    return r


def se08(report, member_id, notifications):
    """BORDER_OSCILLATION."""
    r = new_result("SE-08")
    border = uploads(report, "border")
    r.check(len(border) == 10 and all(e["outcome"] == "accepted" for e in border),
            f"{len(border)} border points were stored, alternating inside and outside")
    events = zone_events(notifications, member_id, mark(report, "baseline-done"))
    r.check(not events, f"no zone notification while oscillating (got {_types(events)})")
    return r
