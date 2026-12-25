#!/usr/bin/env python3
"""Turns Natural Earth's 110m land polygons (ne_110m_land.geojson, public domain) into the land bit mask the Map screen
draws its dots from. Python standard library only, offline.

    python3 tools/land_mask.py ne_110m_land.geojson app/src/main/assets/map/land_0p25.bin
    python3 tools/land_mask.py ne_110m_land.geojson --check app/src/main/assets/map/land_0p25.bin   # rebuild and compare

File format (all numbers big endian): "LND1", cols (u16), rows (u16), then cols * rows bits, row-major, most significant
bit first, no row padding. Row 0 is the northernmost: its cell centres are at latitude 90 - 0.5 * cell, column 0 is the
westernmost: centres at longitude -180 + 0.5 * cell. A set bit means the cell's CENTRE is on land. The default cell is
0.25 degree (1440 x 720 = 129,608 bytes).

How it rasterises: for each row, every polygon edge that crosses the row's latitude gives an x; the sorted xs are filled
in pairs (even-odd rule), so holes (the Caspian Sea) and the polygons' own winding do not matter. Edges are half open
([min y, max y)), so a vertex exactly on a row is counted once. Natural Earth cuts the polygons at the antimeridian and
closes Antarctica along latitude -90, so no wrapping is needed.
"""
import argparse
import json
import math
import struct
import sys

MAGIC = b"LND1"


def rings(geojson):
    """Every ring (outer and holes) of every Polygon or MultiPolygon, as lists of (lon, lat)."""
    out = []
    for feature in geojson["features"]:
        geometry = feature["geometry"]
        kind = geometry["type"]
        polygons = geometry["coordinates"] if kind == "MultiPolygon" else [geometry["coordinates"]] if kind == "Polygon" else []
        for polygon in polygons:
            for ring in polygon:
                out.append([(p[0], p[1]) for p in ring])
    return out


def rasterise(geojson, cols, rows):
    """A bytearray of cols * rows booleans (0 or 1), row-major from the north-west."""
    cell = 360.0 / cols
    if abs(180.0 / rows - cell) > 1e-9:
        raise ValueError("cells must be square: cols = 2 * rows")
    # Bucket edges by the rows they span, so each row looks only at its own edges.
    spans = [[] for _ in range(rows)]
    for ring in rings(geojson):
        for (x1, y1), (x2, y2) in zip(ring, ring[1:] + ring[:1]):
            if y1 == y2:
                continue
            lo, hi = (y1, y2) if y1 < y2 else (y2, y1)
            # rows whose centre latitude c satisfies lo <= c < hi; the centre of row r is 90 - (r + 0.5) * cell, so
            # c < hi is r > (90 - hi) / cell - 0.5 and c >= lo is r <= (90 - lo) / cell - 0.5. A value within 1e-9 of a
            # whole row counts as on it, so a vertex that float error puts a hair off a centre is still counted once.
            first = max(0, int(math.floor((90.0 - hi) / cell - 0.5 + 1e-9)) + 1)
            last = min(rows - 1, int(math.floor((90.0 - lo) / cell - 0.5 + 1e-9)))
            slope = (x2 - x1) / (y2 - y1)
            for r in range(first, last + 1):
                spans[r].append((x1, y1, slope))
    bits = bytearray(cols * rows)
    for r in range(rows):
        lat = 90.0 - (r + 0.5) * cell
        xs = sorted(x1 + (lat - y1) * slope for x1, y1, slope in spans[r])
        for a, b in zip(xs[0::2], xs[1::2]):
            # columns whose centre longitude -180 + (c + 0.5) * cell lies in [a, b)
            c0 = max(0, int(math.ceil((a + 180.0) / cell - 0.5)))
            c1 = min(cols, int(math.ceil((b + 180.0) / cell - 0.5)))
            if c1 > c0:
                base = r * cols
                bits[base + c0:base + c1] = b"\x01" * (c1 - c0)
    return bits


def pack(bits, cols, rows):
    out = bytearray(MAGIC + struct.pack(">HH", cols, rows))
    packed = bytearray((cols * rows + 7) // 8)
    for i, v in enumerate(bits):
        if v:
            packed[i >> 3] |= 0x80 >> (i & 7)
    return bytes(out + packed)


def unpack(data):
    if data[:4] != MAGIC:
        raise ValueError("not a land mask")
    cols, rows = struct.unpack(">HH", data[4:8])
    body = data[8:]
    if len(body) != (cols * rows + 7) // 8:
        raise ValueError("wrong length")
    return cols, rows, bytearray((body[i >> 3] >> (7 - (i & 7))) & 1 for i in range(cols * rows))


def is_land(bits, cols, rows, lat, lon):
    r = min(rows - 1, max(0, int((90.0 - lat) / (180.0 / rows))))
    c = min(cols - 1, max(0, int((lon + 180.0) / (360.0 / cols))))
    return bool(bits[r * cols + c])


def main(argv):
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("geojson")
    p.add_argument("output", nargs="?")
    p.add_argument("--cell", type=float, default=0.25, help="cell size in degrees (default 0.25)")
    p.add_argument("--check", metavar="FILE", help="rebuild and compare with FILE instead of writing")
    p.add_argument("--probe", nargs=2, type=float, metavar=("LAT", "LON"), action="append", help="print land or ocean at a point")
    a = p.parse_args(argv)
    cols = int(round(360.0 / a.cell))
    rows = cols // 2
    with open(a.geojson, encoding="utf-8") as f:
        bits = rasterise(json.load(f), cols, rows)
    data = pack(bits, cols, rows)
    land = sum(bits)
    print(f"{cols} x {rows} cells of {360.0 / cols} degrees, {land} land ({100.0 * land / len(bits):.1f}%), {len(data)} bytes")
    for lat, lon in a.probe or []:
        print(f"  {lat:8.3f} {lon:9.3f}: {'land' if is_land(bits, cols, rows, lat, lon) else 'ocean'}")
    if a.check:
        with open(a.check, "rb") as f:
            same = f.read() == data
        print("matches" if same else "DIFFERENT")
        return 0 if same else 1
    if a.output:
        with open(a.output, "wb") as f:
            f.write(data)
        print("wrote", a.output)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
