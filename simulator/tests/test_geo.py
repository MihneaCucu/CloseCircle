import unittest

from closecircle_sim import geo


class GeoTest(unittest.TestCase):
    def test_destination_is_at_the_requested_distance(self):
        for distance in (15, 200, 1200):
            for bearing in (0, 90, 225):
                lat, lon = geo.destination(44.4355, 26.1025, distance, bearing)
                self.assertAlmostEqual(geo.distance_m(44.4355, 26.1025, lat, lon), distance, delta=0.05)

    def test_bearing_points_back_to_the_start(self):
        lat, lon = geo.destination(44.4355, 26.1025, 500, 30)
        self.assertAlmostEqual(geo.bearing(lat, lon, 44.4355, 26.1025), 210, delta=0.1)

    def test_longitude_wraps_around(self):
        _, lon = geo.destination(0, 179.9999, 1000, 90)
        self.assertLess(lon, -179)


if __name__ == "__main__":
    unittest.main()
