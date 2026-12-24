#!/usr/bin/env python3
"""Scripted jank measurements on the EMULATOR (docs/PERFORMANCE.md). Release build only.

  python3 tools/perf/measure.py install app/build/outputs/apk/release/app-release.apk
  python3 tools/perf/measure.py run [flow ...] [--runs 3] [--label before] [--out tmp/perf/results.jsonl]
  python3 tools/perf/measure.py trace <flow> [--seconds 12]      # atrace text + main-thread frame breakdown

Every run starts the app cold (force-stop), waits for `Fully drawn`, resets `dumpsys gfxinfo`, plays the flow's
gestures and reads the frame histogram back. One warm-up run per flow is played first and dropped (it fills the
system thumbnail cache). Touches are adb `input` for simple swipes and raw multi-touch events written to the
emulator's virtio touch device for pinch and long-press drags. Never point --serial at a real phone.
"""
import argparse
import json
import os
import re
import statistics
import struct
import subprocess
import sys
import tempfile
import time

# PERF_PKG measures a side-by-side install (an applicationIdSuffix build) without reinstalling between runs.
PKG = os.environ.get("PERF_PKG", "com.markfoundry.gallery")
ACT = f"{PKG}/com.markfoundry.gallery.MainActivity"
W, H = 1080, 2400
TOUCH_DEV = "/dev/input/event1"
SERIAL = "emulator-5556"


def sh(cmd, check=False):
    r = subprocess.run(["adb", "-s", SERIAL, "shell", cmd], capture_output=True, text=True, check=check)
    if "device offline" in r.stderr or "not found" in r.stderr and "device" in r.stderr:
        # The shared adb server dropped the transport (another tool restarted it): wait and try once more.
        subprocess.run(["adb", "-s", SERIAL, "wait-for-device"], timeout=120)
        r = subprocess.run(["adb", "-s", SERIAL, "shell", cmd], capture_output=True, text=True, check=check)
    return r.stdout


def adb(*args):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True).stdout


# ---------- raw multi-touch (pinch, long press + drag) ----------
EV_SYN, EV_KEY, EV_ABS = 0, 1, 3
BTN_TOUCH = 0x14A
SLOT, MT_X, MT_Y, TRACK = 0x2F, 0x35, 0x36, 0x39


def ev(t, c, v):
    return struct.pack("<qqHHi", 0, 0, t, c, v)


def raw(x, y):
    return int(x * 32767 / W), int(y * 32767 / H)


def frames_for(fingers_path, hold_ms=0):
    """fingers_path: list of steps, each a list of (x, y) per finger (None = finger up). Returns per-step bytes."""
    steps = []
    down = {}
    for step in fingers_path:
        b = b""
        for slot, p in enumerate(step):
            if p is None:
                if down.get(slot):
                    b += ev(EV_ABS, SLOT, slot) + ev(EV_ABS, TRACK, -1)
                    down[slot] = False
                continue
            x, y = raw(*p)
            b += ev(EV_ABS, SLOT, slot)
            if not down.get(slot):
                b += ev(EV_ABS, TRACK, 100 + slot)
                down[slot] = True
            b += ev(EV_ABS, MT_X, x) + ev(EV_ABS, MT_Y, y)
        if len(steps) == 0:
            b += ev(EV_KEY, BTN_TOUCH, 1)
        elif not any(down.values()):
            b += ev(EV_KEY, BTN_TOUCH, 0)
        b += ev(EV_SYN, 0, 0)
        steps.append(b)
    return steps


def play(steps, step_ms=16, holds=None):
    """Pushes the steps and plays them on the device with [step_ms] between them ([holds]: step -> extra ms)."""
    holds = holds or {}
    with tempfile.TemporaryDirectory() as d:
        for i, b in enumerate(steps):
            with open(os.path.join(d, f"{i:04d}.bin"), "wb") as f:
                f.write(b)
        sh("rm -rf /data/local/tmp/g && mkdir -p /data/local/tmp/g")
        adb("push", "-q", *[os.path.join(d, n) for n in sorted(os.listdir(d))], "/data/local/tmp/g/")
    lines = []
    for i in range(len(steps)):
        lines.append(f"cat /data/local/tmp/g/{i:04d}.bin > {TOUCH_DEV}")
        extra = holds.get(i, 0)
        lines.append(f"sleep {(step_ms + extra) / 1000:.3f}")
    sh("; ".join(lines))


def pinch(cx, cy, d0, d1, n=24):
    path = []
    for i in range(n + 1):
        d = d0 + (d1 - d0) * i / n
        path.append([(cx, cy - d / 2), (cx, cy + d / 2)])
    path.append([None, None])
    return frames_for(path)


def long_drag(x, y0, y1, n=60):
    path = [[(x, y0)]]
    for i in range(1, n + 1):
        path.append([(x + (i % 3), y0 + (y1 - y0) * i / n)])
    path.append([None])
    return frames_for(path), {0: 700}


# ---------- gfxinfo ----------
KEYS = {
    "frames": r"Total frames rendered: (\d+)",
    "janky": r"Janky frames: (\d+)",
    "p50": r"^50th percentile: (\d+)ms",
    "p90": r"^90th percentile: (\d+)ms",
    "p95": r"^95th percentile: (\d+)ms",
    "p99": r"^99th percentile: (\d+)ms",
    "slow_ui": r"Number Slow UI thread: (\d+)",
    "deadline": r"Number Frame deadline missed: (\d+)",
    "bitmap": r"Number Slow bitmap uploads: (\d+)",
}


def gfx_reset():
    sh(f"dumpsys gfxinfo {PKG} reset")


def gfx_read():
    out = sh(f"dumpsys gfxinfo {PKG}")
    res = {}
    for k, rx in KEYS.items():
        m = re.search(rx, out, re.M)
        res[k] = int(m.group(1)) if m else None
    hist = re.search(r"^HISTOGRAM: (.*)$", out, re.M)
    if hist:
        pairs = [tuple(int(v) for v in p.split("ms=")) for p in hist.group(1).split()]
        res["over32"] = sum(n for ms, n in pairs if ms > 32)
        res["frozen"] = sum(n for ms, n in pairs if ms >= 700)
    return res


# ---------- app control ----------
def cold_start(wait_s=4.0):
    sh(f"am force-stop {PKG}")
    sh("logcat -c")
    t0 = time.time()
    out = sh(f"am start -W -n {ACT}")
    total = re.search(r"TotalTime: (\d+)", out)
    drawn = None
    while time.time() - t0 < 15:
        log = sh("logcat -d -s ActivityTaskManager:I")
        m = re.search(r"Fully drawn " + re.escape(PKG) + r"/\S*MainActivity: \+(?:(\d+)s)?(\d+)ms", log)
        if m:
            drawn = int(m.group(1) or 0) * 1000 + int(m.group(2))
            break
        time.sleep(0.3)
    time.sleep(wait_s)
    return {"displayed": int(total.group(1)) if total else None, "fully_drawn": drawn}


def swipe(x1, y1, x2, y2, ms):
    return f"input swipe {x1} {y1} {x2} {y2} {ms}"


def tap(x, y):
    return f"input tap {x} {y}"


def seq(*cmds, gap=0.6):
    sh(f"; sleep {gap}; ".join(cmds))


# Positions on the 1080 x 2400 emulator (Classic look, 4 columns, memory strip on top).
NAV_PHOTOS, NAV_LIBRARY, NAV_SEARCH = (424, 2190), (608, 2190), (766, 2190)
GEAR = (1006, 220)
FIRST_TILE = (140, 1125)


def flow_startup():
    return None  # measured by cold_start itself


def flow_fling():
    seq(*([swipe(540, 1900, 540, 500, 60)] * 8 + [swipe(540, 600, 540, 2000, 60)] * 8), gap=0.7)


def flow_slow():
    seq(*([swipe(540, 1900, 540, 700, 900)] * 6 + [swipe(540, 700, 540, 1900, 900)] * 6), gap=0.2)


def flow_scroller():
    # A short scroll shows the thumb at the top of the track; drag it down the edge and back up.
    sh(swipe(540, 1500, 540, 1300, 200))
    sh(swipe(1050, 330, 1050, 2000, 2500) + "; sleep 0.5; " + swipe(1050, 2000, 1050, 700, 2500))
    time.sleep(1.5)


def flow_pinch():
    for d0, d1 in [(900, 300), (900, 300), (300, 900), (300, 900)]:
        play(pinch(540, 1500, d0, d1))
        time.sleep(1.0)


def flow_viewer():
    sh(tap(*FIRST_TILE))
    time.sleep(1.2)
    seq(*([swipe(900, 1200, 150, 1200, 120)] * 6), gap=0.8)
    time.sleep(0.8)
    sh(swipe(540, 1900, 540, 900, 250))  # info sheet up
    time.sleep(1.0)
    sh(swipe(540, 900, 540, 1900, 250))  # sheet down
    time.sleep(1.0)
    sh(swipe(540, 1000, 540, 2000, 300))  # dismiss to the grid
    time.sleep(1.5)


def flow_viewer_open():
    for _ in range(4):
        sh(tap(*FIRST_TILE))
        time.sleep(1.2)
        sh("input keyevent BACK")
        time.sleep(1.2)


def flow_tabs():
    for _ in range(3):
        for p in (NAV_LIBRARY, NAV_SEARCH, NAV_PHOTOS):
            sh(tap(*p))
            time.sleep(1.0)


def flow_library():
    sh(tap(*NAV_LIBRARY))
    time.sleep(1.2)
    seq(*([swipe(540, 1900, 540, 600, 80)] * 4 + [swipe(540, 600, 540, 1900, 80)] * 4), gap=0.7)


def flow_settings():
    for _ in range(3):
        sh(tap(*GEAR))
        time.sleep(1.2)
        sh(swipe(540, 1900, 540, 700, 100))
        time.sleep(0.8)
        sh("input keyevent BACK")
        time.sleep(1.2)


def flow_select():
    steps, holds = long_drag(140, 1125, 1900)
    play(steps, holds=holds)
    time.sleep(0.6)
    seq(tap(400, 1125), tap(670, 1125), tap(140, 1530), gap=0.4)
    time.sleep(0.5)
    sh("input keyevent BACK")
    time.sleep(1.0)


def flow_observer():
    # Scrolling while another app changes the library: a photo is favourited, then unfavourited, so two content
    # observer reloads with a real change land mid-scroll.
    out = sh("content query --uri content://media/external/images/media --projection _id "
             "--where \"relative_path='DCIM/Perf/Camera/'\" --sort \"_id LIMIT 1\"")
    m = re.search(r"_id=(\d+)", out)
    uri = f"content://media/external/images/media/{m.group(1)}" if m else None
    if uri:
        sh(f"(sleep 1; content update --uri {uri} --bind is_favorite:i:1; sleep 3; "
           f"content update --uri {uri} --bind is_favorite:i:0) > /dev/null 2>&1 &")
    seq(*([swipe(540, 1900, 540, 900, 300), swipe(540, 900, 540, 1900, 300)] * 6), gap=0.3)
    time.sleep(1.5)


FLOWS = {
    "startup": flow_startup, "fling": flow_fling, "slow": flow_slow, "scroller": flow_scroller,
    "pinch": flow_pinch, "viewer": flow_viewer, "viewer_open": flow_viewer_open, "tabs": flow_tabs,
    "library": flow_library, "settings": flow_settings, "select": flow_select, "observer": flow_observer,
}


def check_build():
    """Stops the run unless the installed app is a speed-compiled release build: a debuggable or uncompiled app
    (another install over ours) measures something else entirely."""
    out = sh(f"dumpsys package {PKG}")
    if not out.strip():
        sys.exit(f"measure: no answer from {SERIAL}; stopping")
    if "DEBUGGABLE" in out or "status=speed" not in out:
        sys.exit(f"measure: {PKG} is not a speed-compiled release build now (another install?); stopping")


def run_flow(name):
    check_build()
    start = cold_start()
    if name == "startup":
        return start
    gfx_reset()
    FLOWS[name]()
    time.sleep(0.5)
    r = gfx_read()
    r.update(start)
    return r


def summarize(rows):
    keys = [k for k in rows[0] if isinstance(rows[0][k], (int, float)) and rows[0][k] is not None]
    return {k: statistics.median([r[k] for r in rows if r.get(k) is not None]) for k in keys}


def cmd_install(apk):
    print(adb("install", "-r", apk).strip())
    sh(f"am force-stop {PKG}")
    print(sh(f"cmd package compile -m speed -f {PKG}").strip())
    check_build()
    for p in ("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "ACCESS_MEDIA_LOCATION"):
        sh(f"pm grant {PKG} android.permission.{p}")
    sh(f"appops set {PKG} MANAGE_MEDIA allow")


def cmd_run(flows, runs, label, out):
    flows = flows or [f for f in FLOWS if f != "viewer_open"]
    for name in flows:
        run_flow(name)  # warm-up, dropped
        rows = [run_flow(name) for _ in range(runs)]
        s = summarize(rows)
        rec = {"label": label, "flow": name, "median": s, "runs": rows, "t": time.strftime("%H:%M:%S")}
        with open(out, "a") as f:
            f.write(json.dumps(rec) + "\n")
        print(name, json.dumps(s), flush=True)


def cmd_trace(name, seconds, out_dir, tag="", warm=True):
    """One warm-up run, then the traced run from a cold start. `view` holds doFrame and the HWUI sync; `gfx` would
    add the emulator's per-GL-call slices (very large) and is left out."""
    if name != "startup" and warm:
        run_flow(name)
    check_build()
    sh(f"am force-stop {PKG}")
    sh(f"atrace --async_start -b 65536 -a {PKG} view input dalvik sched am")
    cold_start()
    if name != "startup":
        FLOWS[name]()
    time.sleep(0.5)
    txt = sh("atrace --async_stop")
    path = os.path.join(out_dir, f"trace-{name}{tag}.txt")
    with open(path, "w") as f:
        f.write(txt)
    print("trace:", path, len(txt))


def main():
    global SERIAL
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["install", "run", "trace"])
    ap.add_argument("args", nargs="*")
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--label", default="run")
    ap.add_argument("--out", default="tmp/perf/results.jsonl")
    ap.add_argument("--serial", default=SERIAL)
    ap.add_argument("--seconds", type=int, default=12)
    ap.add_argument("--tag", default="")
    ap.add_argument("--no-warm", action="store_true", help="skip the warm-up run (thumbnails already cached)")
    a = ap.parse_args()
    if not a.serial.startswith("emulator-"):
        sys.exit("measure: emulators only")
    SERIAL = a.serial
    os.makedirs(os.path.dirname(a.out) or ".", exist_ok=True)
    if a.cmd == "install":
        cmd_install(a.args[0])
    elif a.cmd == "run":
        cmd_run(a.args, a.runs, a.label, a.out)
    else:
        cmd_trace(a.args[0], a.seconds, os.path.dirname(a.out) or ".", a.tag, not a.no_warm)


if __name__ == "__main__":
    main()
