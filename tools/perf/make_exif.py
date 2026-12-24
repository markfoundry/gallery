#!/usr/bin/env python3
"""Adds N photos to the EMULATOR that MediaStore cannot date: a generic name (DSC01234.JPG), a file time of now, and
an EXIF DateTimeOriginal from 2015-2019 with no offset and no GPS time (MediaStore then leaves DATE_TAKEN empty).
They go to /sdcard/DCIM/Perf/Exif, so make_library.py --clean removes them too. Emulator only."""
import os
import random
import struct
import subprocess
import sys

SERIAL = "emulator-5556"
WORK = os.path.join("tmp", "perf", "exif")
DEVICE_BASE = "/data/local/tmp/perf-exif"
DEVICE_DIR = "/sdcard/DCIM/Perf/Exif"


def adb(*args, capture=False):
    r = subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True)
    return r.stdout if capture else None


def exif_segment(date):
    """APP1 with IFD0 -> ExifIFD -> DateTimeOriginal (little endian TIFF)."""
    tiff = b"II" + struct.pack("<HI", 42, 8)
    exif_ifd = 8 + 2 + 12 + 4
    data_at = exif_ifd + 2 + 12 + 4
    tiff += struct.pack("<H", 1) + struct.pack("<HHII", 0x8769, 4, 1, exif_ifd) + struct.pack("<I", 0)
    value = date.encode() + b"\0"
    tiff += struct.pack("<H", 1) + struct.pack("<HHII", 0x9003, 2, len(value), data_at) + struct.pack("<I", 0)
    tiff += value
    payload = b"Exif\0\0" + tiff
    return b"\xff\xe1" + struct.pack(">H", len(payload) + 2) + payload


def with_exif(jpeg, date):
    assert jpeg[:2] == b"\xff\xd8"
    at = 2
    if jpeg[2:4] == b"\xff\xe0":  # keep JFIF's APP0 first
        at = 4 + struct.unpack(">H", jpeg[4:6])[0]
    return jpeg[:at] + exif_segment(date) + jpeg[at:]


def main():
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 300
    os.makedirs(WORK, exist_ok=True)
    rnd = random.Random(11)
    bases = []
    for i in range(6):
        out = os.path.join(WORK, f"b{i}.jpg")
        if not os.path.exists(out):
            subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", f"testsrc2=size=800x600:rate=1",
                            "-vf", f"hue=h={i * 60}", "-frames:v", "1", "-q:v", "7", out], check=True)
        bases.append(open(out, "rb").read())
    adb("shell", f"rm -rf {DEVICE_BASE}; mkdir -p {DEVICE_BASE} {DEVICE_DIR}")
    files = []
    for k in range(n):
        y, mo, d = rnd.randint(2015, 2019), rnd.randint(1, 12), rnd.randint(1, 28)
        h, mi, s = rnd.randint(8, 21), rnd.randint(0, 59), rnd.randint(0, 59)
        path = os.path.join(WORK, f"DSC{k:05d}.JPG")
        open(path, "wb").write(with_exif(bases[k % len(bases)], f"{y:04d}:{mo:02d}:{d:02d} {h:02d}:{mi:02d}:{s:02d}"))
        files.append(path)
    adb("push", "-q", *files, DEVICE_BASE)
    # cp gives each copy a file time of now: more than a day from its EXIF date, so MediaStore cannot place it.
    adb("shell", f"cp {DEVICE_BASE}/*.JPG {DEVICE_DIR}/ && rm -rf {DEVICE_BASE}")
    adb("shell", "content call --uri content://media --method scan_volume --arg external_primary")
    out = adb("shell", "content query --uri content://media/external/images/media --projection _id:datetaken:_display_name "
              f"--where \"relative_path='DCIM/Perf/Exif/'\"", capture=True)
    rows = [l for l in out.splitlines() if l.startswith("Row")]
    undated = [l for l in rows if "datetaken=NULL" in l]
    print(f"make_exif: {len(rows)} rows, {len(undated)} without DATE_TAKEN")


if __name__ == "__main__":
    main()
