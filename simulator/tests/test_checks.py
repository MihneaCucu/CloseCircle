import random
import unittest
from datetime import timedelta

from closecircle_sim import checks, scenarios
from closecircle_sim.api import ApiError
from closecircle_sim.runner import Runner, iso
from closecircle_sim.verify import Verification, render_markdown
from tests.test_runner import FakeClock

ZONE = scenarios.Zone(44.4355, 26.1025, 200)
GROUP = "2c76b551-b127-49b7-bfe7-9606f1e35da2"
MEMBER = "member-id"


class Phone:
    """A member's account as the fake backend sees it: refuses points while sharing is off or expired."""

    def __init__(self, clock):
        self.clock = clock
        self.user_id = MEMBER
        self.display_name = "Ana"
        self.sharing_on = True
        self.expires = None

    def sharing_active(self):
        return self.sharing_on and (self.expires is None or self.clock.now() < self.expires)

    def upload(self, *args):
        if not self.sharing_active():
            raise ApiError("POST", "/locations", 403, {"code": "LOCATION_SHARING_DISABLED"})

    def share(self, group_id, minutes=None):
        self.sharing_on = True
        self.expires = self.clock.now() + timedelta(minutes=minutes) if minutes else None

    def stop_sharing(self, group_id):
        self.sharing_on = False


def play(name, on_mark=None, **options):
    clock = FakeClock()
    phone = Phone(clock)
    plan = scenarios.build(name, ZONE, 1, random.Random(5), **options)
    report = Runner(GROUP, [phone], clock=clock, log=lambda _: None, on_mark=on_mark).run(plan)
    return report


def notification(kind, event_at, created_at=None, delayed=False, member=MEMBER):
    return {"type": kind, "createdAt": created_at or event_at,
            "data": {"memberId": member, "eventAt": event_at, "delayed": delayed}}


def entry(recorded_at, freshness=None, accuracy=None, accuracy_m=10.0):
    item = {"userId": MEMBER, "location": {"recordedAt": recorded_at, "accuracyM": accuracy_m}}
    if freshness:
        item["freshness"] = {"status": freshness, "recentForSeconds": 300}
    if accuracy:
        item["accuracy"] = {"status": accuracy, "poorAccuracyThresholdM": 500}
    return item


def at(report, mark_name, seconds=0):
    return iso(checks.mark(report, mark_name) + timedelta(seconds=seconds))


class Se01Test(unittest.TestCase):
    def setUp(self):
        self.report = play("CONNECTION_LOSS", interval_s=15, offline_s=1800)
        baseline = checks.uploads(self.report, "baseline")
        kept = checks.uploads(self.report, "offline")
        self.first_inside = next(e["recordedAt"] for e in kept if e["note"] == "offline, inside")
        self.before = entry(baseline[-1]["recordedAt"], "LAST_KNOWN")
        self.after = entry(kept[-1]["recordedAt"], "RECENT")
        self.arrival = notification("ZONE_ENTRY", self.first_inside, at(self.report, "reconnected"), delayed=True)

    def test_passes_when_the_outage_is_shown_and_the_arrival_is_late_and_marked(self):
        r = checks.se01(self.report, MEMBER, self.before, self.after, [self.arrival])
        self.assertEqual(checks.PASS, r.status, r.checks)
        self.assertIn("arrival notified after", r.measurements)

    def test_fails_when_a_late_arrival_is_not_marked_delayed(self):
        self.arrival["data"]["delayed"] = False
        self.assertEqual(checks.FAIL, checks.se01(self.report, MEMBER, self.before, self.after, [self.arrival]).status)

    def test_fails_when_the_position_was_still_recent_or_a_departure_appears(self):
        recent = entry(self.before["location"]["recordedAt"], "RECENT")
        self.assertEqual(checks.FAIL, checks.se01(self.report, MEMBER, recent, self.after, [self.arrival]).status)
        exit_ = notification("ZONE_EXIT", at(self.report, "reconnected", 1))
        self.assertEqual(checks.FAIL, checks.se01(self.report, MEMBER, self.before, self.after,
                                                  [self.arrival, exit_]).status)

    def test_is_not_verifiable_without_freshness_or_with_a_short_outage(self):
        no_freshness = entry(self.before["location"]["recordedAt"])
        r = checks.se01(self.report, MEMBER, no_freshness, self.after, [self.arrival])
        self.assertEqual(checks.NOT_VERIFIABLE, r.status)
        short = play("CONNECTION_LOSS", interval_s=15, offline_s=120)
        self.assertEqual(checks.NOT_VERIFIABLE, checks.se01(short, MEMBER, self.before, self.after, []).status)

    def test_a_short_outage_must_not_be_marked_delayed(self):
        report = play("CONNECTION_LOSS", interval_s=5, offline_s=400)
        kept = checks.uploads(report, "offline")
        first_inside = next(e["recordedAt"] for e in kept if e["note"] == "offline, inside")
        before = entry(checks.uploads(report, "baseline")[-1]["recordedAt"], "LAST_KNOWN")
        after = entry(kept[-1]["recordedAt"], "RECENT")
        on_time = notification("ZONE_ENTRY", first_inside, at(report, "reconnected"), delayed=False)
        self.assertEqual(checks.PASS, checks.se01(report, MEMBER, before, after, [on_time]).status)
        on_time["data"]["delayed"] = True
        self.assertEqual(checks.FAIL, checks.se01(report, MEMBER, before, after, [on_time]).status)


class OtherScenarioTest(unittest.TestCase):
    def test_se02_the_newest_point_stays(self):
        report = play("DELAYED_UPDATES")
        newest = checks.uploads(report, "B")[0]["recordedAt"]
        late = checks.uploads(report, "M")[0]["recordedAt"]
        self.assertEqual(checks.PASS, checks.se02(report, entry(newest)).status)
        self.assertEqual(checks.FAIL, checks.se02(report, entry(late)).status)

    def test_se03_revocation(self):
        report = play("REVOCATION")
        self.assertEqual(checks.PASS, checks.se03(report, MEMBER, True, 0.3, []).status)
        self.assertEqual(checks.FAIL, checks.se03(report, MEMBER, True, 6.0, []).status)
        self.assertEqual(checks.FAIL, checks.se03(report, MEMBER, True, None, []).status)
        arrival = notification("ZONE_ENTRY", at(report, "revoke"))
        self.assertEqual(checks.FAIL, checks.se03(report, MEMBER, True, 0.3, [arrival]).status)

    def test_se03_the_points_after_revoking_must_be_refused(self):
        report = play("REVOCATION")
        for e in checks.uploads(report, "inside after revoking"):
            e["outcome"] = "accepted"
        self.assertEqual(checks.FAIL, checks.se03(report, MEMBER, True, 0.3, []).status)

    def test_se04_temporary_expiry(self):
        report = play("TEMPORARY_EXPIRY")
        self.assertTrue(all(e["outcome"].startswith("refused") for e in checks.uploads(report, "left after expiry")))
        arrival = notification("ZONE_ENTRY", at(report, "baseline-done", 1))
        self.assertEqual(checks.PASS, checks.se04(report, MEMBER, True, 0.1, [arrival]).status)
        departure = notification("ZONE_EXIT", at(report, "expired", 2))
        self.assertEqual(checks.FAIL, checks.se04(report, MEMBER, True, 0.1, [arrival, departure]).status)
        self.assertEqual(checks.FAIL, checks.se04(report, MEMBER, True, None, [arrival]).status)
        self.assertEqual(checks.FAIL, checks.se04(report, MEMBER, True, 0.1, []).status)

    def test_se05_poor_accuracy(self):
        report = play("POOR_ACCURACY")
        last = checks.uploads(report, "inside")[-1]["recordedAt"]
        poor = entry(last, accuracy="POOR", accuracy_m=1200.0)
        self.assertEqual(checks.PASS, checks.se05(report, MEMBER, poor, []).status)
        arrival = notification("ZONE_ENTRY", at(report, "baseline-done", 1))
        self.assertEqual(checks.FAIL, checks.se05(report, MEMBER, poor, [arrival]).status)
        self.assertEqual(checks.NOT_VERIFIABLE, checks.se05(report, MEMBER, entry(last), []).status)

    def test_se08_oscillation(self):
        report = play("BORDER_OSCILLATION")
        self.assertEqual(checks.PASS, checks.se08(report, MEMBER, []).status)
        flap = notification("ZONE_ENTRY", at(report, "baseline-done", 3))
        self.assertEqual(checks.FAIL, checks.se08(report, MEMBER, [flap]).status)

    def test_events_before_the_baseline_and_of_other_members_are_ignored(self):
        report = play("BORDER_OSCILLATION")
        stale = notification("ZONE_EXIT", at(report, "baseline-done", -1))
        other = notification("ZONE_ENTRY", at(report, "baseline-done", 2), member="someone-else")
        self.assertEqual(checks.PASS, checks.se08(report, MEMBER, [stale, other]).status)

    def test_se06_and_se07(self):
        removed = {"visibleBefore": True, "goneAfterS": 0.2, "latestStatus": 404, "uploadStatus": 404,
                   "groupStillListed": False}
        self.assertEqual(checks.PASS, checks.se06(removed).status)
        self.assertEqual(checks.FAIL, checks.se06({**removed, "uploadStatus": 201}).status)
        expired = {"lifetimeS": 60, "listedBefore": True, "listedAfter": False, "acceptStatus": 409,
                   "acceptCode": "INVITATION_EXPIRED", "acceptDetail": "This invitation has expired.",
                   "memberAfter": False}
        self.assertEqual(checks.PASS, checks.se07(expired).status)
        self.assertEqual(checks.FAIL, checks.se07({**expired, "acceptStatus": 200, "acceptCode": None}).status)
        self.assertEqual(checks.NOT_VERIFIABLE, checks.se07({"lifetimeS": 72 * 3600, "listedBefore": True}).status)

    def test_timestamps_with_any_precision_compare_equal(self):
        self.assertEqual(checks.ts("2026-12-14T21:23:46.241Z"), checks.ts("2026-12-14T21:23:46.241000Z"))

    def test_the_markdown_lists_every_result(self):
        ok = checks.new_result("SE-08")
        ok.check(True, "no zone notification")
        bad = checks.new_result("SE-02")
        bad.check(False, "the observer still sees B")
        text = render_markdown([bad, ok], {"date": "2026-12-15"})
        self.assertIn("| SE-02 | A delayed update arrives after a newer one | **FAIL** |", text)
        self.assertIn("✅ no zone notification", text)
        self.assertIn("❌ the observer still sees B", text)


class FakeBackend:
    """Just enough of the API for the orchestration: membership, sharing visibility and invitations."""

    def __init__(self, clock):
        self.clock = clock
        self.members = {}  # user id -> sharing on
        self.invitations = {}  # id -> (email, expires)


class FakeApiAccount:
    def __init__(self, backend, user_id, email):
        self.backend = backend
        self.user_id = user_id
        self.email = email
        self.display_name = user_id

    def _member(self):
        if self.user_id not in self.backend.members:
            raise ApiError("GET", "/groups", 404, {"code": "GROUP_NOT_FOUND"})

    def latest(self, group_id):
        self._member()
        return [{"userId": uid, "location": None} for uid, on in self.backend.members.items()
                if on and uid != self.user_id]

    def notifications(self):
        return []

    def invite(self, group_id, email):
        iid = f"inv-{len(self.backend.invitations)}"
        now = self.backend.clock.now()
        self.backend.invitations[iid] = (email, now + timedelta(seconds=60))
        return {"invitationId": iid, "createdAt": iso(now), "expiresAt": iso(now + timedelta(seconds=60))}

    def received_invitations(self):
        now = self.backend.clock.now()
        return [{"invitationId": i, "groupId": GROUP} for i, (email, exp) in self.backend.invitations.items()
                if email == self.email and exp > now]

    def accept_invitation(self, iid):
        if self.backend.invitations[iid][1] <= self.backend.clock.now():
            raise ApiError("POST", "/accept", 409, {"code": "INVITATION_EXPIRED", "detail": "This invitation expired."})
        self.backend.members[self.user_id] = False

    def share(self, group_id, minutes=None):
        self.backend.members[self.user_id] = True

    def upload(self, *args):
        self._member()

    def remove_member(self, group_id, user_id):
        del self.backend.members[user_id]

    def groups(self):
        return [{"groupId": GROUP}] if self.user_id in self.backend.members else []

    def members(self, group_id):
        return [{"userId": uid} for uid in self.backend.members]


class TimeModule:
    """time.monotonic/time.sleep over a FakeClock, for the polling helpers."""

    def __init__(self, clock):
        self.clock = clock
        self.start = clock.now()

    def monotonic(self):
        return (self.clock.now() - self.start).total_seconds()

    def sleep(self, seconds):
        self.clock.sleep(seconds)


class VerificationTest(unittest.TestCase):
    def setUp(self):
        self.clock = FakeClock()
        self.backend = FakeBackend(self.clock)
        self.owner = FakeApiAccount(self.backend, "owner", "owner@example.invalid")
        self.backend.members["owner"] = True
        self.created = []

        def new_account(label):
            account = FakeApiAccount(self.backend, label, f"{label}@example.invalid")
            self.created.append(account)
            return account

        self.verification = Verification(self.owner, None, GROUP, {"latitude": 44.4, "longitude": 26.1},
                                         play=None, new_account=new_account, log=lambda _: None,
                                         clock=TimeModule(self.clock), now=self.clock.now)

    def test_se06_removes_a_temporary_member_and_checks_both_sides(self):
        r = self.verification.run(["SE-06"])[0]
        self.assertEqual(checks.PASS, r.status, r.checks)
        self.assertNotIn("se06", self.backend.members)

    def test_se07_waits_for_the_invitation_to_expire_before_accepting(self):
        r = self.verification.run(["SE-07"])[0]
        self.assertEqual(checks.PASS, r.status, r.checks)
        self.assertGreaterEqual(self.clock.now() - FakeClock().now(), timedelta(seconds=60))

    def test_movement_scenarios_observe_at_their_marks(self):
        phone_clock = FakeClock()
        phone = Phone(phone_clock)

        def play_scenario(name, on_mark):
            plan = scenarios.build(name, ZONE, 1, random.Random(1))
            return Runner(GROUP, [phone], clock=phone_clock, log=lambda _: None, on_mark=on_mark).run(plan)

        owner = FakeApiAccount(self.backend, "owner", "owner@example.invalid")
        owner.latest = lambda group_id: [] if not phone.sharing_active() else [entry(iso(phone_clock.now()))]
        v = Verification(owner, phone, GROUP, {}, play_scenario, None, log=lambda _: None,
                         clock=TimeModule(phone_clock), now=phone_clock.now)
        r = v.run(["SE-03"])[0]
        self.assertEqual(checks.PASS, r.status, r.checks)
        self.assertEqual("0.00 s", r.measurements["disappeared after"])


if __name__ == "__main__":
    unittest.main()
