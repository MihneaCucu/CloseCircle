import random
import unittest
from datetime import datetime, timedelta, timezone

from closecircle_sim import scenarios
from closecircle_sim.api import ApiError
from closecircle_sim.runner import Runner, iso
from closecircle_sim.scenarios import Flush, Mark, Point, Record, Revoke, Share, Upload, Wait

GROUP = "2c76b551-b127-49b7-bfe7-9606f1e35da2"
HERE = Point(44.4355, 26.1025, 10)


class FakeClock:
    def __init__(self):
        self.moment = datetime(2026, 12, 14, 20, 0, tzinfo=timezone.utc)

    def now(self):
        return self.moment

    def sleep(self, seconds):
        self.moment += timedelta(seconds=seconds)


class FakeAccount:
    """Plays the backend's sharing rule: uploads are refused while sharing is off."""

    def __init__(self, name):
        self.user_id = name + "-id"
        self.display_name = name
        self.sharing_on = True
        self.uploads = []
        self.calls = []

    def upload(self, group_id, latitude, longitude, accuracy_m, recorded_at, upload_key):
        if not self.sharing_on:
            raise ApiError("POST", "/locations", 403, {"code": "LOCATION_SHARING_DISABLED"})
        self.uploads.append((recorded_at, latitude, longitude, accuracy_m))

    def share(self, group_id, minutes=None):
        self.sharing_on = True
        self.calls.append(("share", minutes))

    def stop_sharing(self, group_id):
        self.sharing_on = False
        self.calls.append(("revoke",))


def run(steps, accounts=None, should_continue=lambda: True):
    accounts = accounts or [FakeAccount("Ana")]
    clock = FakeClock()
    plan = scenarios.Plan("TEST", "test", list(steps))
    report = Runner(GROUP, accounts, should_continue, clock, log=lambda _: None, poll_s=5).run(plan)
    return report, accounts, clock


class RunnerTest(unittest.TestCase):
    def test_points_are_recorded_now_and_marks_are_timed(self):
        report, (ana,), _ = run([Upload(0, HERE), Wait(15), Mark("half"), Upload(0, HERE)])
        self.assertEqual(["2026-12-14T20:00:00.000Z", "2026-12-14T20:00:15.000Z"], [u[0] for u in ana.uploads])
        self.assertEqual([{"name": "half", "at": "2026-12-14T20:00:15.000Z"}], report["marks"])
        self.assertFalse(report["stoppedEarly"])
        self.assertEqual("2026-12-14T20:00:15.000Z", report["finishedAt"])

    def test_kept_points_are_sent_oldest_first_with_their_own_time(self):
        report, (ana,), _ = run([Record(0, HERE), Wait(10), Record(0, Point(1, 2, 3)), Wait(10), Flush(0)])
        self.assertEqual([("2026-12-14T20:00:00.000Z", 44.4355, 26.1025, 10),
                          ("2026-12-14T20:00:10.000Z", 1, 2, 3)], ana.uploads)
        accepted = [e for e in report["events"] if e["kind"] == "upload"]
        self.assertTrue(all(e["outcome"] == "accepted" and e["at"] == "2026-12-14T20:00:20.000Z" for e in accepted))

    def test_a_refusal_is_recorded_and_the_run_goes_on(self):
        report, (ana,), _ = run([Revoke(0), Upload(0, HERE, expect_rejected=True), Upload(0, HERE), Share(0, 1)])
        uploads = [e for e in report["events"] if e["kind"] == "upload"]
        self.assertEqual(["refused 403 LOCATION_SHARING_DISABLED"] * 2, [e["outcome"] for e in uploads])
        self.assertEqual(["refused", "accepted"], [e["expected"] for e in uploads])
        self.assertEqual([("revoke",), ("share", 1)], ana.calls)
        self.assertEqual(["revoke", "share"], [e["kind"] for e in report["events"] if e["kind"] != "upload"])

    def test_each_member_uploads_as_themself(self):
        _, (ana, bob), _ = run([Upload(0, HERE), Upload(1, HERE), Upload(1, HERE)],
                               accounts=[FakeAccount("Ana"), FakeAccount("Bob")])
        self.assertEqual((1, 2), (len(ana.uploads), len(bob.uploads)))

    def test_a_scenario_stopped_through_the_api_stops_during_a_wait(self):
        answers = iter([True, True, False])  # before the upload, before the wait, after 5 s of it
        report, (ana,), clock = run([Upload(0, HERE), Wait(60), Upload(0, HERE)],
                                    should_continue=lambda: next(answers))
        self.assertTrue(report["stoppedEarly"])
        self.assertEqual(1, len(ana.uploads))
        self.assertEqual(datetime(2026, 12, 14, 20, 0, 5, tzinfo=timezone.utc), clock.moment)

    def test_a_scenario_stopped_while_sending_kept_points_sends_no_more(self):
        answers = iter([True] * 6 + [True, True, False])  # 6 steps, then the first 2 kept points, then stopped
        logs = []
        steps = [Record(0, HERE), Record(0, HERE), Record(0, HERE), Record(0, HERE), Record(0, HERE), Flush(0),
                 Upload(0, HERE)]
        plan = scenarios.Plan("TEST", "test", steps)
        ana = FakeAccount("Ana")
        report = Runner(GROUP, [ana], lambda: next(answers), FakeClock(), log=logs.append).run(plan)
        self.assertTrue(report["stoppedEarly"])
        self.assertEqual(3, len(ana.uploads), "the 1st is sent unchecked, the 2nd and 3rd after a check")
        self.assertEqual(2, report["unsentPoints"])
        self.assertIn("2 stored points not sent", logs[-1])

    def test_a_scenario_stopped_before_reconnecting_counts_the_points_left_on_the_device(self):
        answers = iter([True, True, False])
        report, (ana,), _ = run([Record(0, HERE), Record(0, HERE), Flush(0)], should_continue=lambda: next(answers))
        self.assertEqual(([], 2), (ana.uploads, report["unsentPoints"]))

    def test_a_whole_scenario_plays_against_the_fake(self):
        plan = scenarios.build("REVOCATION", scenarios.Zone(44.4355, 26.1025, 200), 1, random.Random(1))
        ana = FakeAccount("Ana")
        report = Runner(GROUP, [ana], clock=FakeClock(), log=lambda _: None).run(plan)
        uploads = [e for e in report["events"] if e["kind"] == "upload"]
        self.assertTrue(all(e["outcome"].startswith("accepted" if e["expected"] == "accepted" else "refused")
                            for e in uploads))
        self.assertTrue(ana.sharing_on, "sharing is switched back on at the end")

    def test_marks_call_the_hook_while_the_scenario_waits_there(self):
        seen = []
        clock = FakeClock()
        plan = scenarios.Plan("TEST", "test", [Mark("a"), Wait(10), Mark("b")])
        Runner(GROUP, [FakeAccount("Ana")], clock=clock, log=lambda _: None,
               on_mark=lambda name: seen.append((name, clock.now().second))).run(plan)
        self.assertEqual([("a", 0), ("b", 10)], seen)

    def test_iso_uses_utc_with_milliseconds(self):
        moment = datetime(2026, 12, 14, 22, 0, 0, 123456, tzinfo=timezone(timedelta(hours=2)))
        self.assertEqual("2026-12-14T20:00:00.123Z", iso(moment))


if __name__ == "__main__":
    unittest.main()
