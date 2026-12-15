import random
import unittest

from closecircle_sim import geo, scenarios
from closecircle_sim.scenarios import Flush, Mark, Record, Revoke, Share, Upload, Wait

ZONE = scenarios.Zone(44.4355, 26.1025, 200)


def plan(name, members=1, seed=7, **options):
    return scenarios.build(name, ZONE, members, random.Random(seed), **options)


def distance(point):
    return geo.distance_m(ZONE.latitude, ZONE.longitude, point.latitude, point.longitude)


def sides(steps):
    """'I' or 'O' per uploaded point of member 0, by where the point is relative to the zone."""
    return "".join("I" if distance(s.point) <= ZONE.radius_m else "O"
                   for s in steps if isinstance(s, (Upload, Record)) and s.member == 0)


class ScenarioTest(unittest.TestCase):
    def test_every_scenario_builds_and_starts_outside_the_zone(self):
        for name in scenarios.SCENARIOS:
            with self.subTest(name):
                p = plan(name, members=2, interval_s=10, offline_s=120, walk_s=60)
                self.assertEqual(name, p.scenario)
                self.assertTrue(p.expected)
                self.assertGreater(p.duration_s(), 0)
                if name != "WALK":
                    self.assertTrue(sides(p.steps).startswith("OO"), "two baseline points outside")

    def test_the_same_seed_gives_the_same_plan(self):
        self.assertEqual(plan("WALK", members=3, seed=42).steps, plan("WALK", members=3, seed=42).steps)
        self.assertNotEqual(plan("WALK", members=3, seed=1).steps, plan("WALK", members=3, seed=2).steps)

    def test_walk_moves_every_member_and_stays_near_the_zone(self):
        p = plan("WALK", members=3, interval_s=10, walk_s=300)
        uploads = [s for s in p.steps if isinstance(s, Upload)]
        self.assertEqual({0, 1, 2}, {s.member for s in uploads})
        self.assertEqual(30 * 3, len(uploads))
        self.assertTrue(all(distance(s.point) < ZONE.radius_m * 3 + 60 for s in uploads))
        self.assertEqual(300, p.duration_s())

    def test_zone_crossing_enters_and_leaves_with_two_points_each(self):
        self.assertEqual("OOOOIIIOO", sides(plan("ZONE_CROSSING").steps))

    def test_border_oscillation_never_stays_two_points_on_the_new_side(self):
        p = plan("BORDER_OSCILLATION")
        self.assertEqual("OO" + "IO" * 5, sides(p.steps))
        border = [s.point for s in p.steps if isinstance(s, Upload) and s.note.startswith("border")]
        self.assertTrue(all(abs(distance(pt) - ZONE.radius_m) <= scenarios.BORDER_MARGIN_M + 0.1 for pt in border))

    def test_poor_accuracy_points_are_inside_but_imprecise(self):
        uploads = [s for s in plan("POOR_ACCURACY").steps if isinstance(s, Upload)][2:]
        self.assertEqual(6, len(uploads))
        self.assertTrue(all(s.point.accuracy_m == 1200 and distance(s.point) < ZONE.radius_m for s in uploads))

    def test_connection_loss_keeps_points_and_sends_them_on_reconnecting(self):
        p = plan("CONNECTION_LOSS", interval_s=15, offline_s=1800)
        kept = [s for s in p.steps if isinstance(s, Record)]
        self.assertEqual(120, len(kept))
        self.assertIn("I", sides(kept))
        self.assertTrue(sides(kept).startswith("O"))
        flush = next(i for i, s in enumerate(p.steps) if isinstance(s, Flush))
        self.assertGreater(flush, max(i for i, s in enumerate(p.steps) if isinstance(s, Record)))
        self.assertAlmostEqual(1800 + 30, p.duration_s())

    def test_delayed_updates_holds_a_point_back_until_a_newer_one_is_sent(self):
        steps = plan("DELAYED_UPDATES").steps
        record = next(i for i, s in enumerate(steps) if isinstance(s, Record))
        newest = next(i for i, s in enumerate(steps) if isinstance(s, Upload) and s.note.startswith("B"))
        flush = next(i for i, s in enumerate(steps) if isinstance(s, Flush))
        self.assertLess(record, newest)
        self.assertLess(newest, flush)

    def test_revocation_refuses_points_after_revoking_and_shares_again_at_the_end(self):
        steps = plan("REVOCATION").steps
        revoke = next(i for i, s in enumerate(steps) if isinstance(s, Revoke))
        after = [s for s in steps[revoke:] if isinstance(s, Upload)]
        self.assertTrue(after and all(s.expect_rejected for s in after))
        self.assertFalse(any(s.expect_rejected for s in steps[:revoke] if isinstance(s, Upload)))
        inside_before = [s for s in steps[:revoke] if isinstance(s, Upload) and distance(s.point) <= ZONE.radius_m]
        self.assertEqual(1, len(inside_before), "one point inside: the arrival is never confirmed")
        self.assertEqual(Share(0), steps[-1])

    def test_temporary_expiry_enters_within_the_sharing_minute(self):
        steps = plan("TEMPORARY_EXPIRY").steps
        self.assertEqual(Share(0, 1), steps[0])
        elapsed, entered, expired = 0, None, None
        for s in steps:
            if isinstance(s, Wait):
                elapsed += s.seconds
            if isinstance(s, Mark) and s.name == "entered":
                entered = elapsed
            if isinstance(s, Mark) and s.name == "expired":
                expired = elapsed
        self.assertLess(entered, 60)
        self.assertGreater(expired, 60)
        late = [s for s in steps if isinstance(s, Upload) and s.expect_rejected]
        self.assertEqual(2, len(late))
        self.assertEqual(Share(0), steps[-1])

    def test_every_selected_member_plays_the_scenario_from_another_side(self):
        for name in scenarios.SCENARIOS:
            if name == "WALK":
                continue
            with self.subTest(name):
                alone, together = plan(name, offline_s=120), plan(name, members=3, offline_s=120)
                movers = {s.member for s in together.steps if hasattr(s, "member")}
                self.assertEqual({0, 1, 2}, movers)
                self.assertEqual(alone.duration_s(), together.duration_s())
                self.assertEqual([s for s in alone.steps if isinstance(s, (Wait, Mark))],
                                 [s for s in together.steps if isinstance(s, (Wait, Mark))])
                for m in range(3):  # each member does what one member alone would do
                    own = [s for s in together.steps if getattr(s, "member", m) == m]
                    self.assertEqual([type(s) for s in alone.steps], [type(s) for s in own])

    def test_members_cross_the_border_together_in_different_places(self):
        steps = plan("ZONE_CROSSING", members=2).steps
        first, second = ([s.point for s in steps if isinstance(s, Upload) and s.member == m] for m in (0, 1))
        side = lambda points: "".join("I" if distance(p) <= ZONE.radius_m else "O" for p in points)
        self.assertEqual(side(first), side(second))
        self.assertGreater(geo.distance_m(first[0].latitude, first[0].longitude,
                                          second[0].latitude, second[0].longitude), 100)

    def test_one_member_gets_the_plan_it_always_had(self):
        self.assertEqual(plan("CONNECTION_LOSS", offline_s=120), plan("CONNECTION_LOSS", members=1, offline_s=120))
        self.assertNotIn("Every selected member", plan("REVOCATION").expected)

    def test_bad_arguments_are_refused(self):
        with self.assertRaises(ValueError):
            plan("TELEPORT")
        with self.assertRaises(ValueError):
            plan("WALK", members=0)
        with self.assertRaises(ValueError):
            plan("WALK", interval_s=0)


if __name__ == "__main__":
    unittest.main()
