#!/usr/bin/env python3
"""A small JPEG with a GPS block in its EXIF, for the emulator measurements of docs/FREE_UP_SPACE.md (section 10).

    tools/freeup/make_gps_fixture.py OUT_DIR

Needs sips (macOS) on the host; no pip packages, nothing downloaded. Writes OUT_DIR/FREEUP_GPS_1.jpg, 320 x 240, about 64 KB,
with Make, DateTime and a GPS block (N 48 51 30, E 2 17 40) right after the start of the file. A read without location access
gives the same size with the GPS values zeroed; the original read gives the file's own bytes.
"""
import os
import struct
import subprocess
import sys
import zlib

out_dir = sys.argv[1]
os.makedirs(out_dir, exist_ok=True)
W, H = 320, 240


def png(path):
    raw = bytearray()
    for y in range(H):
        raw += b"\x00" + bytes(((x * 7 + y * 3) & 255, (x * y) & 255, (x ^ y) & 255)[c] for x in range(W) for c in range(3))

    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)

    open(path, "wb").write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(bytes(raw))) + chunk(b"IEND", b""))


def exif():
    # TIFF little endian. IFD0: Make, DateTime and the GPS pointer. GPS IFD: N 48 51 30, E 2 17 40.
    make = b"FreeUpProbe\0"
    dt = b"2025:06:01 12:00:00\0"
    n0 = 3
    ifd0_at = 8
    ifd0_len = 2 + n0 * 12 + 4
    make_at = ifd0_at + ifd0_len
    dt_at = make_at + len(make)
    gps_at = dt_at + len(dt)
    ng = 4
    gps_len = 2 + ng * 12 + 4
    lat_at = gps_at + gps_len
    lon_at = lat_at + 24
    ifd0 = struct.pack("<H", n0)
    ifd0 += struct.pack("<HHII", 0x010F, 2, len(make), make_at)
    ifd0 += struct.pack("<HHII", 0x0132, 2, len(dt), dt_at)
    ifd0 += struct.pack("<HHII", 0x8825, 4, 1, gps_at)
    ifd0 += struct.pack("<I", 0)
    gps = struct.pack("<H", ng)
    gps += struct.pack("<HHI", 0x0001, 2, 2) + b"N\0\0\0"
    gps += struct.pack("<HHII", 0x0002, 5, 3, lat_at)
    gps += struct.pack("<HHI", 0x0003, 2, 2) + b"E\0\0\0"
    gps += struct.pack("<HHII", 0x0004, 5, 3, lon_at)
    gps += struct.pack("<I", 0)
    lat = struct.pack("<IIIIII", 48, 1, 51, 1, 30, 1)
    lon = struct.pack("<IIIIII", 2, 1, 17, 1, 40, 1)
    tiff = b"II*\x00" + struct.pack("<I", ifd0_at) + ifd0 + make + dt + gps + lat + lon
    body = b"Exif\0\0" + tiff
    return b"\xff\xe1" + struct.pack(">H", len(body) + 2) + body


p = os.path.join(out_dir, "base.png")
png(p)
j = os.path.join(out_dir, "base.jpg")
subprocess.run(["sips", "-s", "format", "jpeg", p, "--out", j], capture_output=True, check=True)
data = open(j, "rb").read()
assert data[:2] == b"\xff\xd8"
out = os.path.join(out_dir, "FREEUP_GPS_1.jpg")
open(out, "wb").write(data[:2] + exif() + data[2:])
os.remove(p)
os.remove(j)
print(out, os.path.getsize(out))
