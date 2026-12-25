"""Checks for land_mask.py: python3 -B tools/test_land_mask.py (stdlib only, no files written)."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import land_mask  # noqa: E402

COLS, ROWS = 1440, 720  # 0.25 degree cells: row centres are at odd multiples of 0.125 degrees


def polygon(*points):
    ring = [list(p) for p in points] + [list(points[0])]
    return {"features": [{"geometry": {"type": "Polygon", "coordinates": [ring]}}]}


def row_of(lat):
    return int((90.0 - lat) / 0.25)


class RasteriseTest(unittest.TestCase):
    def test_a_vertex_exactly_on_a_row_centre_counts_once(self):
        # The left side runs up through (-2, 0.125), a row centre, as two edges that meet there. The row must be filled
        # from that vertex to the right side, not skipped because both edges claimed it or neither did.
        shape = polygon((0, -1), (-2, 0.125), (0, 2), (10, 2), (10, -1))
        bits = land_mask.rasterise(shape, COLS, ROWS)
        r = row_of(0.125)
        filled = [c for c in range(COLS) if bits[r * COLS + c]]
        self.assertTrue(filled, "row at latitude 0.125 is empty")
        self.assertAlmostEqual((filled[0] + 0.5) * 0.25 - 180.0, -2.0, delta=0.25)
        self.assertAlmostEqual((filled[-1] + 0.5) * 0.25 - 180.0, 10.0, delta=0.25)
        # The rows either side are filled too, so the shape has no hole at its widest row.
        for lat in (-0.125, 0.375):
            self.assertTrue(any(bits[row_of(lat) * COLS + c] for c in range(COLS)), lat)

    def test_a_horizontal_edge_on_a_row_centre_does_not_leave_a_stripe(self):
        # A square whose top and bottom edges lie on row centres: rows at those latitudes are inside by the half-open rule
        # (bottom included, top not), the rows between are inside, and nothing outside is filled.
        shape = polygon((0, -0.125), (4, -0.125), (4, 1.125), (0, 1.125))
        bits = land_mask.rasterise(shape, COLS, ROWS)
        for lat, inside in ((-0.375, False), (-0.125, True), (0.125, True), (1.125, False), (1.375, False)):
            row = [bits[row_of(lat) * COLS + c] for c in range(COLS)]
            self.assertEqual(any(row), inside, f"latitude {lat}")

    def test_pack_and_unpack_round_trip(self):
        bits = bytearray(COLS * ROWS)
        for i in range(0, len(bits), 7):
            bits[i] = 1
        cols, rows, again = land_mask.unpack(land_mask.pack(bits, COLS, ROWS))
        self.assertEqual((cols, rows, bytes(again)), (COLS, ROWS, bytes(bits)))


if __name__ == "__main__":
    unittest.main()
