#!/usr/bin/env python3
"""Fill the EMULATOR with a large synthetic library for performance runs (docs/PERFORMANCE.md).

  python3 tools/perf/make_library.py [--photos 15000] [--videos 1800] [--serial emulator-5556]
  python3 tools/perf/make_library.py --clean

Base pictures and clips are made on the host with ffmpeg (no downloads), pushed to /data/local/tmp (not scanned),
then copied on the device into /sdcard/DCIM/Perf under names that carry a date (IMG_20240115_123456_00042.jpg), so
the app's file-name date fallback spreads them over five years like a real phone. MediaStore picks every copy up
after one volume scan (copies stay pending until then); the script waits until the count is reached. --clean deletes the folder and its rows.
Never point --serial at a real phone.
"""
import argparse
import datetime as dt
import os
import random
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
WORK = os.path.join(ROOT, "tmp", "perf", "base")
DEVICE_BASE = "/data/local/tmp/perf-base"
DEVICE_DIR = "/sdcard/DCIM/Perf"


def adb(serial, *args, check=True, capture=False):
    cmd = ["adb", "-s", serial, *args]
    if capture:
        return subprocess.run(cmd, check=check, capture_output=True, text=True).stdout
    subprocess.run(cmd, check=check)


def count_rows(serial):
    out = adb(serial, "shell", "content query --uri content://media/external/file --projection _id "
              "--where \"relative_path LIKE 'DCIM/Perf/%' AND is_pending=0 AND media_type IN (1,3)\" | grep -c Row", check=False, capture=True)
    try:
        return int(out.strip() or 0)
    except ValueError:
        return 0


def make_bases():
    os.makedirs(WORK, exist_ok=True)
    sources = ["testsrc2", "smptehdbars", "mandelbrot", "cellauto", "rgbtestsrc", "life"]
    photos = []
    for i in range(24):
        out = os.path.join(WORK, f"p{i:02d}.jpg")
        if not os.path.exists(out):
            src = sources[i % len(sources)]
            hue = (i * 37) % 360
            subprocess.run([
                "ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", f"{src}=size=800x600:rate=1",
                "-vf", f"hue=h={hue},noise=alls={1 + i % 4}:allf=t", "-frames:v", "1", "-q:v", "7", out,
            ], check=True)
        photos.append(out)
    videos = []
    for i in range(4):
        out = os.path.join(WORK, f"v{i}.mp4")
        if not os.path.exists(out):
            subprocess.run([
                "ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", f"{sources[i]}=size=480x270:rate=24",
                "-t", str(2 + i * 2), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "veryfast", "-crf", "40", out,
            ], check=True)
        videos.append(out)
    return photos, videos


def names(count, prefix, ext, seed):
    """Dates over 2022-01-01..2026-12-20 in bursts: most days have a few, some have many, some none."""
    rnd = random.Random(seed)
    start = dt.datetime(2022, 1, 1)
    days = (dt.datetime(2026, 12, 20) - start).days
    out = []
    while len(out) < count:
        day = start + dt.timedelta(days=rnd.randrange(days))
        burst = 1 if rnd.random() < 0.7 else rnd.randrange(5, 40)
        for _ in range(burst):
            t = day + dt.timedelta(seconds=rnd.randrange(8 * 3600, 22 * 3600))
            out.append(f"{prefix}_{t:%Y%m%d_%H%M%S}_{len(out):05d}.{ext}")
            if len(out) == count:
                break
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--photos", type=int, default=15000)
    ap.add_argument("--videos", type=int, default=1800)
    ap.add_argument("--serial", default="emulator-5556")
    ap.add_argument("--albums", type=int, default=80)
    ap.add_argument("--clean", action="store_true")
    a = ap.parse_args()
    if not a.serial.startswith("emulator-"):
        sys.exit("make_library: emulators only")

    if a.clean:
        adb(a.serial, "wait-for-device")
        adb(a.serial, "shell", f"rm -rf {DEVICE_DIR} {DEVICE_BASE}", check=False)
        adb(a.serial, "shell", "content delete --uri content://media/external/file "
            "--where \"relative_path LIKE 'DCIM/Perf/%'\"", check=False)
        left = adb(a.serial, "shell", f"ls {DEVICE_DIR} 2>/dev/null | wc -l", check=False, capture=True).strip()
        print("make_library: cleaned, rows left:", count_rows(a.serial), "folder entries left:", left)
        return

    photos, videos = make_bases()
    adb(a.serial, "shell", f"mkdir -p {DEVICE_BASE} {DEVICE_DIR}")
    adb(a.serial, "push", "-q", *photos, *videos, DEVICE_BASE)
    # 60% in a camera folder, the rest over 79 albums of falling size (one per Zipf rank), like a real phone.
    rnd = random.Random(3)
    albums = [f"Album{k:02d}" for k in range(1, a.albums)]
    weights = [1 / k for k in range(1, a.albums)]

    def folder():
        return "Camera" if rnd.random() < 0.6 else rnd.choices(albums, weights)[0]
    lines = ["#!/system/bin/sh", f"cd {DEVICE_DIR} || exit 1", "mkdir -p Camera " + " ".join(albums)]
    for i, n in enumerate(names(a.photos, "IMG", "jpg", 1)):
        lines.append(f"cp {DEVICE_BASE}/p{i % len(photos):02d}.jpg {folder()}/{n}")
    for i, n in enumerate(names(a.videos, "VID", "mp4", 2)):
        lines.append(f"cp {DEVICE_BASE}/v{i % len(videos)}.mp4 {folder()}/{n}")
    script = os.path.join(WORK, "fill.sh")
    with open(script, "w") as f:
        f.write("\n".join(lines) + "\n")
    adb(a.serial, "push", "-q", script, f"{DEVICE_BASE}/fill.sh")
    t0 = time.time()
    adb(a.serial, "shell", f"sh {DEVICE_BASE}/fill.sh")
    # Files copied by the shell stay pending until a scan; scan the volume once instead of file by file.
    adb(a.serial, "shell", "content call --uri content://media --method scan_volume --arg external_primary")
    want = a.photos + a.videos
    while True:
        n = count_rows(a.serial)
        print(f"make_library: {n}/{want} rows after {time.time() - t0:.0f} s", flush=True)
        if n >= want or time.time() - t0 > 1800:
            break
        time.sleep(10)


if __name__ == "__main__":
    main()
