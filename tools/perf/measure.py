#!/usr/bin/env python3
"""Scripted jank measurements on the EMULATOR (docs/PERFORMANCE.md). Release build only.

  python3 tools/perf/measure.py install app/build/outputs/apk/release/app-release.apk
  python3 tools/perf/measure.py run [flow ...] [--runs 3] [--label before] [--out tmp/perf/results.jsonl]
  python3 tools/perf/measure.py trace <flow> [--seconds 12]      # atrace text + main-thread frame breakdown
  python3 tools/perf/measure.py look Dot                         # apply a Look before measuring in it

Every run starts the app cold (force-stop), waits for `Fully drawn`, resets `dumpsys gfxinfo`, plays the flow's
gestures and reads the frame histogram back. One warm-up run per flow is played first and dropped (it fills the
system thumbnail cache). Touches are adb `input` for simple swipes and tools/perf/Touch.java (injected MotionEvents, run
under app_process) for pinch and long-press drags. Never point --serial at a real phone.
"""
import argparse
import json
import os
import re
import statistics
import subprocess
import sys
import threading
import time

# PERF_PKG measures a side-by-side install (an applicationIdSuffix build) without reinstalling between runs.
PKG = os.environ.get("PERF_PKG", "com.markfoundry.gallery")
ACT = f"{PKG}/com.markfoundry.gallery.MainActivity"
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


# ---------- multi-touch (pinch, long press + drag) ----------
# tools/perf/Touch.java under app_process, as the shell: SELinux keeps the shell from writing /dev/input, and `input`
# has no second finger. Built on first use with a JDK javac and the SDK d8 into tmp/perf/touch/.
TOUCH_DEX = "/data/local/tmp/perf-touch.dex"
TOUCH_DIR = os.path.join("tmp", "perf", "touch")
_touch_ready = False


def touch_dex():
    global _touch_ready
    if _touch_ready:
        return
    dex = os.path.join(TOUCH_DIR, "classes.dex")
    if not os.path.exists(dex):
        sdk = os.environ.get("ANDROID_HOME") or re.search(r"^sdk.dir=(.*)$", open("local.properties").read(), re.M).group(1)
        jdk = os.environ.get("JAVA_HOME") or "/Applications/Android Studio.app/Contents/jbr/Contents/Home"
        platform = os.path.join(sdk, "platforms", "android-35", "android.jar")
        d8 = os.path.join(sdk, "build-tools", sorted(os.listdir(os.path.join(sdk, "build-tools")))[-1], "d8")
        env = dict(os.environ, JAVA_HOME=jdk, PATH=os.path.join(jdk, "bin") + os.pathsep + os.environ["PATH"])
        os.makedirs(TOUCH_DIR, exist_ok=True)
        subprocess.run(["javac", "-nowarn", "-source", "8", "-target", "8", "-bootclasspath", platform, "-d", TOUCH_DIR,
                        "tools/perf/Touch.java"], check=True, capture_output=True, env=env)
        subprocess.run([d8, "--output", TOUCH_DIR, "--lib", platform, os.path.join(TOUCH_DIR, "Touch.class")], check=True, env=env)
    adb("push", "-q", dex, TOUCH_DEX)
    _touch_ready = True


def prepare(path, step_ms=16, holds=None):
    """Pushes a touch path for [run_touch]: steps, each a list of (x, y) per finger (None = finger up), [step_ms]
    apart ([holds]: step -> extra ms)."""
    touch_dex()
    holds = holds or {}
    steps = os.path.join(TOUCH_DIR, "steps.txt")
    with open(steps, "w") as f:
        for i, step in enumerate(path):
            pts = " ".join("- -" if p is None else f"{p[0]:.0f} {p[1]:.0f}" for p in step)
            f.write(f"{step_ms + holds.get(i, 0)} {pts}\n")
    adb("push", "-q", steps, "/data/local/tmp/perf-touch.txt")


def run_touch():
    out = sh(f"CLASSPATH={TOUCH_DEX} app_process / Touch /data/local/tmp/perf-touch.txt 2>&1")
    if "Exception" in out or "Error" in out:
        sys.exit("measure: touch failed: " + out.strip()[:300])


def play(path, step_ms=16, holds=None):
    prepare(path, step_ms, holds)
    run_touch()


def pinch(cx, cy, d0, d1, n=24):
    path = []
    for i in range(n + 1):
        d = d0 + (d1 - d0) * i / n
        path.append([(cx, cy - d / 2), (cx, cy + d / 2)])
    path.append([None, None])
    return path


def long_drag(x, y0, y1, n=60):
    path = [[(x, y0)]]
    for i in range(1, n + 1):
        path.append([(x + (i % 3), y0 + (y1 - y0) * i / n)])
    path.append([None])
    return path, {0: 700}


def columns():
    """Columns of the Photos grid: the width of the first photo tile in a UI hierarchy dump (tiles carry a
    "Photo, <date>" description). None when no tile shows."""
    xml = sh("uiautomator dump /data/local/tmp/perf-ui.xml > /dev/null && cat /data/local/tmp/perf-ui.xml")
    m = re.search(r'content-desc="(?:Photo|Video),[^"]*"[^>]*bounds="\[(\d+),\d+\]\[(\d+),\d+\]"', xml)
    return round(1080 / (int(m.group(2)) - int(m.group(1)) + 8)) if m else None


def set_columns(n):
    """Pinches until the grid shows [n] columns. Pinches persist in the settings and one pinch can move more than one
    column, so a flow that pinches leaves the next run at another count. A cold start before each look puts the
    grid back at the top (a pinch scrolls it around the focal point)."""
    for _ in range(8):
        cold_start(2)
        c = columns()
        print(f"set_columns: {PKG} shows {c}", flush=True)
        if c == n:
            return
        play(pinch(540, 1500, 600, 460) if c is not None and c < n else pinch(540, 1500, 460, 600))  # about one column
        time.sleep(1.5)
    sys.exit(f"measure: could not set {n} columns")


def centre_of(desc_rx):
    """Centre of the first node in a UI hierarchy dump whose content description matches [desc_rx], or None."""
    xml = sh("uiautomator dump /data/local/tmp/perf-ui.xml > /dev/null && cat /data/local/tmp/perf-ui.xml")
    m = re.search(r'content-desc="' + desc_rx + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    return ((int(m.group(1)) + int(m.group(3))) // 2, (int(m.group(2)) + int(m.group(4))) // 2) if m else None


def cmd_look(name):
    """Applies a Look (Classic, Dot, ...) with the App look card on the Settings home, whose previews read
    "<Look>, i of n". The gear and the card are found in UI dumps, so this works from any look."""
    check_build()
    cold_start(2)
    gear = centre_of("Settings")
    if not gear:
        sys.exit("measure: no Settings button on screen")
    sh(tap(*gear))
    time.sleep(1.5)
    card = centre_of(re.escape(name) + r", \d+ of \d+")
    if not card:
        sys.exit(f"measure: no {name} preview on the Settings home")
    sh(tap(*card))
    time.sleep(1.5)
    sh("input keyevent BACK")
    time.sleep(1.0)
    print(f"look: {PKG} now {name}")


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


def flow_scroller_stops():
    # The thumb dragged down in four legs with a 400 ms rest after each (the page under it loads, then the drag goes
    # on), as someone hunting for a month does.
    # The path is pushed first: the thumb hides 1.5 s after the scroll that shows it.
    path, holds, n = [[(1050, 330)]], {}, 80
    for i in range(1, n + 1):
        path.append([(1050, 330 + (2000 - 330) * i / n)])
        if i % 20 == 0:
            holds[len(path) - 1] = 400
    path.append([None])
    prepare(path, step_ms=16, holds=holds)
    sh(swipe(540, 1500, 540, 1300, 200))
    run_touch()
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


def flow_viewer_swipes():
    # Pager swipes only (round 5): open, six swipes in the middle of the photo, back. No sheet swipe, which would start
    # on the preview strip in one build and on the photo in another.
    sh(tap(*FIRST_TILE))
    time.sleep(1.2)
    seq(*([swipe(900, 1200, 150, 1200, 120)] * 6), gap=0.8)
    time.sleep(0.8)
    sh("input keyevent BACK")
    time.sleep(1.5)


def flow_strip_drag():
    # The preview strip (round 5): open, two slow drags (rests land the pager), two flings, back. The strip is found in
    # a UI dump ("Preview strip"); it shows once the open transition is over.
    sh(tap(*FIRST_TILE))
    time.sleep(1.5)
    at = centre_of("Preview strip")
    if not at:
        sys.exit("measure: no preview strip on screen (setting off, or a one-item list?)")
    y = at[1]
    seq(swipe(900, y, 300, y, 1500), swipe(300, y, 900, y, 1500), swipe(950, y, 150, y, 120), swipe(150, y, 950, y, 120), gap=1.0)
    time.sleep(1.0)
    sh("input keyevent BACK")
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
             "--where \"relative_path='DCIM/Perf/Camera/'\"")  # MediaProvider rejects LIMIT in a sort order
    m = re.search(r"_id=(\d+)", out)
    if not m:
        sys.exit("measure: no DCIM/Perf/Camera photo to edit (run make_library.py first)")
    uri = f"content://media/external/images/media/{m.group(1)}"
    # From host threads: a background job inside `adb shell` dies with the shell session.
    timers = [threading.Timer(t, sh, [f"content update --uri {uri} --bind is_favorite:i:{v}"]) for t, v in ((1, 1), (4, 0))]
    for t in timers:
        t.start()
    seq(*([swipe(540, 1900, 540, 900, 300), swipe(540, 900, 540, 1900, 300)] * 6), gap=0.3)
    for t in timers:
        t.join()
    time.sleep(1.5)


FLOWS = {
    "startup": flow_startup, "fling": flow_fling, "slow": flow_slow, "scroller": flow_scroller, "scroller_stops": flow_scroller_stops,
    "pinch": flow_pinch, "viewer": flow_viewer, "viewer_open": flow_viewer_open, "tabs": flow_tabs,
    "library": flow_library, "settings": flow_settings, "select": flow_select, "observer": flow_observer,
    "viewer_swipes": flow_viewer_swipes, "strip_drag": flow_strip_drag,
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


def cmd_trace(name, seconds, out_dir, tag="", warm=True, tail=0.5, cols=0):
    """One warm-up run, then the traced run from a cold start. `view` holds doFrame and the HWUI sync; `gfx` would
    add the emulator's per-GL-call slices (very large) and is left out. [tail] seconds of trace after the flow let
    late thumbnail loads finish, so their landing time is measured instead of cut off."""
    if name != "startup" and warm:
        run_flow(name)
    check_build()
    if cols:
        set_columns(cols)
    sh(f"am force-stop {PKG}")
    sh(f"atrace --async_start -b 65536 -a {PKG} view input dalvik sched am")
    cold_start()
    if name != "startup":
        FLOWS[name]()
    time.sleep(tail)
    txt = sh("atrace --async_stop")
    path = os.path.join(out_dir, f"trace-{name}{tag}.txt")
    with open(path, "w") as f:
        f.write(txt)
    print("trace:", path, len(txt))


def main():
    global SERIAL
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["install", "run", "trace", "look"])
    ap.add_argument("args", nargs="*")
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--label", default="run")
    ap.add_argument("--out", default="tmp/perf/results.jsonl")
    ap.add_argument("--serial", default=SERIAL)
    ap.add_argument("--seconds", type=int, default=12)
    ap.add_argument("--tag", default="")
    ap.add_argument("--tail", type=float, default=0.5, help="seconds to keep tracing after the flow")
    ap.add_argument("--columns", type=int, default=0, help="pinch the grid to this many columns before the run")
    ap.add_argument("--no-warm", action="store_true", help="skip the warm-up run (thumbnails already cached)")
    a = ap.parse_args()
    if not a.serial.startswith("emulator-"):
        sys.exit("measure: emulators only")
    SERIAL = a.serial
    os.makedirs(os.path.dirname(a.out) or ".", exist_ok=True)
    if a.cmd == "install":
        cmd_install(a.args[0])
    elif a.cmd == "look":
        cmd_look(a.args[0])
    elif a.cmd == "run":
        cmd_run(a.args, a.runs, a.label, a.out)
    else:
        cmd_trace(a.args[0], a.seconds, os.path.dirname(a.out) or ".", a.tag, not a.no_warm, a.tail, a.columns)


if __name__ == "__main__":
    main()
