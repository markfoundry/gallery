#!/usr/bin/env python3
"""What a background scan costs the phone, measured on the EMULATOR (docs/EFFICIENCY.md). Release build only.

  python3 tools/perf/scan_profile.py install app/build/outputs/apk/release/app-release.apk
  python3 tools/perf/scan_profile.py smart --label before [--seconds 60] [--minutes 0]
  python3 tools/perf/scan_profile.py people --label before [--seconds 60]
  python3 tools/perf/scan_profile.py fling --label before [--idle]  # a fling flow while a Smart search scan runs (--idle: no scan)
  python3 tools/perf/scan_profile.py gridscan --label before      # memory while the grid is scrolled during a pass
  python3 tools/perf/scan_profile.py pausecheck [--via saver|unplug]  # battery saver on (or unplug at 18%): the pass ends at once ("deferred"), says why, WorkManager retries it
  python3 tools/perf/scan_profile.py roundtrip --label before     # grid > viewer > grid: thumbnails loaded again on the way back
  python3 tools/perf/scan_profile.py cleanup-emulator             # removes what this script pushed and unroots adbd

`smart` resets Smart search's index, starts one pass on the emulator the way a user does (Search tab with Smart search on,
"Keep up automatically" on, "Only while charging" off: an automatic WorkManager pass), puts the app in the background and
measures. Over `--seconds` it reads /proc/<pid>/task/*/stat twice (CPU of every thread), and it reads `dumpsys meminfo`
at the start, the middle and the end (with `--minutes N`, once a minute for N minutes: the steady-state check). Results are
printed and appended to tmp/perf/scan-profile.jsonl.

Needs `adb root` (the emulator is a userdebug image) to put the model files and settings where the app reads them: the
release app is not debuggable, so `run-as` is not available. Never point --serial at a real phone.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

PKG = os.environ.get("PERF_PKG", "com.markfoundry.gallery")
SERIAL = "emulator-5556"
MODELS = os.path.expanduser("~/markLab/gallery/tmp/models")
SMART_FILES = ["vision_model_quantized.onnx", "text_model_quantized.onnx", "vocab.json", "merges.txt", "preprocessor_config.json"]
STAGE = "/data/local/tmp/scan-profile"
OUT = os.path.join(ROOT, "tmp", "perf", "scan-profile.jsonl")
DEVICE_TICK = 100  # Android's USER_HZ


def adb(*args, check=False, timeout=600):
    r = subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check, timeout=timeout)
    return r.stdout


def sh(cmd, timeout=600):
    r = subprocess.run(["adb", "-s", SERIAL, "shell", cmd], capture_output=True, text=True, timeout=timeout)
    return r.stdout


def root():
    if sh("id").startswith("uid=0"):
        return
    subprocess.run(["adb", "-s", SERIAL, "root"], capture_output=True, text=True)
    subprocess.run(["adb", "-s", SERIAL, "wait-for-device"], timeout=120)
    time.sleep(2)
    if not sh("id").startswith("uid=0"):
        sys.exit("scan_profile: adb root did not work on this emulator")


def unroot():
    subprocess.run(["adb", "-s", SERIAL, "unroot"], capture_output=True, text=True)
    subprocess.run(["adb", "-s", SERIAL, "wait-for-device"], timeout=120)


def pid():
    out = sh(f"pidof {PKG}").strip().split()
    return int(out[0]) if out else None


def data_dir():
    return f"/data/data/{PKG}"


def uid():
    out = sh(f"stat -c %u {data_dir()}").strip()
    return out


def check_release():
    out = sh(f"dumpsys package {PKG}")
    if not out.strip():
        sys.exit(f"scan_profile: no answer from {SERIAL}; stopping")
    if "DEBUGGABLE" in out or "status=speed" not in out:
        sys.exit(f"scan_profile: {PKG} is not a speed-compiled release build (run `install` first); stopping")


def cmd_install(apk):
    print(adb("install", "-r", apk).strip())
    sh(f"am force-stop {PKG}")
    print(sh(f"cmd package compile -m speed -f {PKG}").strip())
    for p in ("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO", "ACCESS_MEDIA_LOCATION", "POST_NOTIFICATIONS"):
        sh(f"pm grant {PKG} android.permission.{p}")
    sh(f"appops set {PKG} MANAGE_MEDIA allow")
    check_release()


# ---------- setting the app up ----------
def stage_models():
    """The Smart search files on the device (once; removed by cleanup-emulator)."""
    have = sh(f"ls {STAGE} 2>/dev/null").split()
    if all(f in have for f in SMART_FILES):
        return
    sh(f"mkdir -p {STAGE}")
    for f in SMART_FILES:
        adb("push", "-q", os.path.join(MODELS, f), f"{STAGE}/{f}", check=True)


def reset_smart(enabled=True):
    """Fresh Smart search state: models in place, index and pause state gone, settings with Smart search on."""
    root()
    sh(f"am force-stop {PKG}")
    d = data_dir()
    u = uid()
    stage_models()
    sh(f"mkdir -p {d}/files")  # missing after a `pm clear` until the app first runs
    sh(f"rm -rf {d}/no_backup/smartsearch/index.bin* {d}/no_backup/smartsearch/state.json* {d}/no_backup/perf {d}/no_backup/people")
    sh(f"mkdir -p {d}/no_backup/smartsearch/models")
    sh(f"for f in {' '.join(SMART_FILES)}; do [ -f {d}/no_backup/smartsearch/models/$f ] || cp {STAGE}/$f {d}/no_backup/smartsearch/models/$f; done")
    settings = json.dumps({"schemaVersion": 5, "smartSearchEnabled": enabled, "smartSearchCharging": False, "smartSearchAuto": True})
    sh(f"echo '{settings}' > {d}/files/settings.json")
    sh(f"chown -R {u}:{u} {d}/no_backup {d}/files; restorecon -R {d}/no_backup {d}/files")
    # No leftover work queued by an earlier run.
    sh(f"rm -f {d}/no_backup/androidx.work.workdb*")


def reset_people():
    root()
    sh(f"am force-stop {PKG}")
    d = data_dir()
    u = uid()
    sh(f"rm -rf {d}/no_backup/people {d}/no_backup/perf")
    sh(f"mkdir -p {d}/no_backup/people {d}/files")
    settings = json.dumps({"schemaVersion": 5, "smartSearchEnabled": False})
    sh(f"echo '{settings}' > {d}/files/settings.json; chown {u}:{u} {d}/files/settings.json; restorecon {d}/files/settings.json")
    sh(f"echo '{json.dumps({'version': 1, 'consent': 'ENABLED', 'onlyWhileCharging': False})}' > {d}/no_backup/people/people.json")
    sh(f"chown -R {u}:{u} {d}/no_backup/people; restorecon -R {d}/no_backup/people")
    sh(f"rm -f {d}/no_backup/androidx.work.workdb*")


# ---------- UI helpers ----------
def ui():
    return sh("uiautomator dump /data/local/tmp/sp-ui.xml > /dev/null && cat /data/local/tmp/sp-ui.xml")


def find(rx, xml=None):
    xml = xml or ui()
    m = re.search(r'(?:text|content-desc)="(' + rx + r')"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if not m:
        return None
    x1, y1, x2, y2 = (int(g) for g in m.groups()[1:])
    return ((x1 + x2) // 2, (y1 + y2) // 2)


def tap(x, y):
    sh(f"input tap {x} {y}")


def tap_text(rx, wait=1.2):
    p = find(rx)
    if not p:
        return False
    tap(*p)
    time.sleep(wait)
    return True


def awake():
    """Screen on and kept on for the run (an asleep screen freezes the app and uiautomator sees nothing). The old timeout
    is kept on the device and put back by cleanup-emulator."""
    sh(f"mkdir -p {STAGE}; [ -f {STAGE}/screen_off_timeout ] || settings get system screen_off_timeout > {STAGE}/screen_off_timeout")
    sh("settings put system screen_off_timeout 1800000; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")


def wait_tap(rx, tries=10, wait=1.5):
    """Taps the first element whose text or description is exactly [rx], looking again while the app is still drawing."""
    for _ in range(tries):
        if tap_text(rx, wait):
            return True
        time.sleep(wait)
    return False


def start_app():
    awake()
    sh(f"am start -W -n {PKG}/com.markfoundry.gallery.MainActivity > /dev/null")
    time.sleep(3)


NAV_PHOTOS, NAV_LIBRARY, NAV_SEARCH = (424, 2190), (608, 2190), (766, 2190)


# ---------- sampling ----------
def threads(p):
    """tid -> (name, cpu ticks) for every thread of [p]."""
    out = sh(f"cd /proc/{p}/task 2>/dev/null && for t in *; do echo \"$t $(cat $t/stat 2>/dev/null)\"; done")
    res = {}
    for line in out.splitlines():
        m = re.match(r"(\d+) \d+ \((.*)\) \S+ (?:\S+ ){10}(\d+) (\d+)", line)
        if m:
            res[int(m.group(1))] = (m.group(2), int(m.group(3)) + int(m.group(4)))
    return res


def cpu_over(p, seconds):
    """CPU of each thread over [seconds] as % of one core, and the total."""
    a = threads(p)
    t0 = time.time()
    time.sleep(seconds)
    b = threads(p)
    wall = time.time() - t0
    per = {}
    for tid, (name, ticks) in b.items():
        base = a.get(tid, (name, 0))[1] if tid in a else 0
        d = ticks - base
        if d > 0:
            per.setdefault(name, 0.0)
            per[name] += d / DEVICE_TICK / wall * 100
    return per, wall


def meminfo():
    out = sh(f"dumpsys meminfo {PKG}")
    res = {}
    for key, rx in {
        "java": r"Java Heap:\s+(\d+)", "native": r"Native Heap:\s+(\d+)", "code": r"Code:\s+(\d+)", "graphics": r"Graphics:\s+(\d+)",
        "private_other": r"Private Other:\s+(\d+)", "system": r"System:\s+(\d+)", "total": r"TOTAL PSS:\s+(\d+)", "swap": r"TOTAL SWAP PSS:\s+(\d+)",
    }.items():
        m = re.search(rx, out)
        res[key] = round(int(m.group(1)) / 1024, 1) if m else None
    m = re.search(r"TOTAL RSS:\s+(\d+)", out)
    res["rss"] = round(int(m.group(1)) / 1024, 1) if m else None
    return res


def index_photos():
    n = sh(f"stat -c %s {data_dir()}/no_backup/smartsearch/index.bin 2>/dev/null").strip()
    return max(0, (int(n) - 64) // 564) if n.isdigit() else 0


def wait_busy(label, seconds=300):
    """Waits until the process of the app is using the CPU (a pass is running), then returns its pid."""
    t0 = time.time()
    last = None
    while time.time() - t0 < seconds:
        p = pid()
        if p:
            tot = sum(t for _, t in threads(p).values())
            if last is not None and (tot - last[1]) / DEVICE_TICK / (time.time() - last[0]) > 0.15:
                return p
            last = (time.time(), tot)
        time.sleep(2)
    sys.exit(f"scan_profile: no {label} scan started within {seconds} s")


def top_lines(per, n=8):
    return sorted(per.items(), key=lambda kv: -kv[1])[:n]


def report(rec):
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "a") as f:
        f.write(json.dumps(rec) + "\n")
    print(json.dumps(rec, indent=1))


def workers():
    """Which WorkManager workers started since the log was cleared (so a run says what it measured)."""
    log = sh("logcat -d | grep 'Starting work for com.markfoundry'")
    return sorted(set(re.findall(r"Starting work for com\.markfoundry\.gallery\.(\S+)", log)))


def gc_counts():
    """ART GC lines in the log since it was cleared (only long or pausing GCs are logged, so a floor, not a count)."""
    log = sh(f"logcat -d -s art:I | grep -c ' GC freed'")
    return int(log.strip() or 0)


def cmd_smart(label, seconds, minutes, tail_pause):
    check_release()
    reset_smart()
    sh("logcat -c")
    start_app()
    if not wait_tap("Search", tries=6):
        sys.exit("scan_profile: no Search tab")
    sh("input keyevent HOME")
    p = wait_busy("Smart search")
    time.sleep(25)  # model load and first photos
    p = pid() or p
    mem = [("start", meminfo())]
    n0 = index_photos()
    per, wall = cpu_over(p, seconds / 2)
    mem.append(("mid", meminfo()))
    per2, wall2 = cpu_over(p, seconds / 2)
    n1 = index_photos()
    mem.append(("end", meminfo()))
    total = sum(per.values()) * wall / (wall + wall2) + sum(per2.values()) * wall2 / (wall + wall2)
    merged = {k: (per.get(k, 0) * wall + per2.get(k, 0) * wall2) / (wall + wall2) for k in set(per) | set(per2)}
    rec = {
        "label": label, "kind": "smart", "seconds": round(wall + wall2), "photos_in_window": n1 - n0,
        "photos_per_s": round((n1 - n0) / (wall + wall2), 1), "cpu_percent_of_one_core": round(total), "threads": top_lines(merged),
        "meminfo_mb": mem, "gc_lines_logged": gc_counts(), "workers": workers(), "at": time.strftime("%H:%M:%S"),
    }
    if minutes:
        series = []
        t0 = time.time()
        for m in range(minutes + 1):
            while time.time() - t0 < m * 60:
                time.sleep(1)
            p = pid()
            series.append({"minute": m, "photos": index_photos(), **(meminfo() if p else {})})
        rec["steady"] = series
    report(rec)
    sh(f"am force-stop {PKG}")
    # The index as far as it got, to compare two builds record by record (same photo, same bytes).
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    adb("pull", f"{data_dir()}/no_backup/smartsearch/index.bin", os.path.join(os.path.dirname(OUT), f"index-{label}.bin"))


def cmd_people(label, seconds):
    check_release()
    reset_people()
    sh("logcat -c")
    start_app()
    if not wait_tap("Utilities"):
        sys.exit("scan_profile: no Utilities tab")
    if not wait_tap("People"):
        sys.exit("scan_profile: no People card on the Utilities tab")
    if not wait_tap("Scan now", tries=8):
        print("scan_profile: no Scan now button; the pass may start by itself", file=sys.stderr)
    sh("input keyevent HOME")
    p = wait_busy("People")
    time.sleep(20)
    p = pid() or p
    mem = [("start", meminfo())]
    per, wall = cpu_over(p, seconds / 2)
    mem.append(("mid", meminfo()))
    per2, wall2 = cpu_over(p, seconds / 2)
    mem.append(("end", meminfo()))
    merged = {k: (per.get(k, 0) * wall + per2.get(k, 0) * wall2) / (wall + wall2) for k in set(per) | set(per2)}
    rec = {
        "label": label, "kind": "people", "seconds": round(wall + wall2), "cpu_percent_of_one_core": round(sum(merged.values())),
        "threads": top_lines(merged), "meminfo_mb": mem, "gc_lines_logged": gc_counts(), "workers": workers(),
        "at": time.strftime("%H:%M:%S"),
    }
    report(rec)
    sh(f"am force-stop {PKG}")


def cmd_fling(label, runs, idle):
    """A fling flow on the Photos grid while a Smart search pass runs (started the way `smart` does); [idle]: no scan."""
    import measure

    measure.PKG = PKG
    check_release()
    reset_smart(enabled=not idle)
    sh("logcat -c")
    start_app()
    if not idle:
        if not wait_tap("Search", tries=6):
            sys.exit("scan_profile: no Search tab")
        wait_busy("Smart search")
        time.sleep(15)
    rows = []
    for _ in range(runs):
        if not wait_tap("Photos", tries=6):
            sys.exit("scan_profile: no Photos tab")
        time.sleep(1.5)
        measure.gfx_reset()
        n0 = index_photos()
        t0 = time.time()
        measure.flow_fling()
        time.sleep(0.5)
        r = measure.gfx_read()
        r["photos_per_s_during"] = round((index_photos() - n0) / (time.time() - t0), 1)
        m = meminfo()
        r.update({"pss_mb": m["total"], "graphics_mb": m["graphics"], "native_mb": m["native"], "java_mb": m["java"]})
        rows.append(r)
    keys = [k for k in rows[0] if rows[0][k] is not None]
    med = {k: sorted(r[k] for r in rows if r.get(k) is not None)[len([r for r in rows if r.get(k) is not None]) // 2] for k in keys}
    report({"label": label, "kind": "fling-idle" if idle else "fling-while-scanning", "median": med, "runs": rows,
            "workers": workers(), "at": time.strftime("%H:%M:%S")})
    sh(f"am force-stop {PKG}")


def cmd_gridscan(label):
    """Where the memory goes when the user scrolls the grid during a Smart search pass: a sample on the Search tab, after
    each fling, after a forced garbage collection (SIGUSR1: what survives it is not waiting for the collector) and with the
    app in the background again."""
    import measure

    measure.PKG = PKG
    check_release()
    reset_smart()
    sh("logcat -c")
    start_app()
    if not wait_tap("Search", tries=6):
        sys.exit("scan_profile: no Search tab")
    wait_busy("Smart search")
    time.sleep(30)
    samples = []

    def sample(name):
        m = meminfo()
        samples.append({"at": name, "photos": index_photos(), **{k: m[k] for k in ("total", "native", "java", "graphics", "rss")}})

    sample("search-tab")
    for i in range(3):
        if not wait_tap("Photos", tries=6):
            sys.exit("scan_profile: no Photos tab")
        time.sleep(1.5)
        measure.flow_fling()
        sample(f"after-fling-{i + 1}")
    sh(f"kill -10 {pid()}")
    time.sleep(4)
    sample("after-forced-gc")
    sh("input keyevent HOME")
    time.sleep(20)
    sample("background-20s")
    report({"label": label, "kind": "gridscan", "samples": samples, "workers": workers(), "at": time.strftime("%H:%M:%S")})
    sh(f"am force-stop {PKG}")


def status_lines():
    """The scan status line(s) the Settings > Smart search page shows right now."""
    return re.findall(r'(?:text|content-desc)="([^"]*(?:Paused|Slowed|Waiting)[^"]*)"', ui())


def cmd_pausecheck(via):
    """The pause rules on a real pass. An automatic pass that the budget says to pause ends at once (it does not sleep inside
    the job), Settings says why, and WorkManager runs it again after its short linear back-off (2 minutes) once the phone is fine.
    [via] "saver": battery saver on, unplugged at 100% (the app's own rule, nothing else stops the work). "unplug": unplugged at 18% (above Android's
    own 15% "battery low"; but the emulator broadcasts BATTERY_LOW a few seconds to a quarter of a minute after the change under
    load, and WorkManager's own battery-not-low constraint then stops the work, which hides the app's rule: a first try
    stopped and resumed with no pause state saved, so it was that constraint). The device settings are put back whatever happens."""
    check_release()
    reset_smart()
    sh("logcat -c")
    start_app()
    if not wait_tap("Search", tries=6):
        sys.exit("scan_profile: no Search tab")
    wait_busy("Smart search")
    rec = {"label": "pausecheck", "kind": "pausecheck", "via": via, "at": time.strftime("%H:%M:%S")}
    saver_before = sh("settings get global low_power").strip()

    def pause_on():
        if via == "saver":
            # Unplugged at 100%: Android turns battery saver off again by itself while the charger is connected.
            sh("cmd battery unplug; settings put global low_power 1")
        else:
            sh("cmd battery unplug; cmd battery set level 18")

    def pause_off():
        if via == "saver":
            sh(f"settings put global low_power {saver_before if saver_before in ('0', '1') else 0}")
        sh("cmd battery reset")

    try:
        time.sleep(15)
        n0 = index_photos()
        time.sleep(10)
        rec["photos_while_running_10s"] = index_photos() - n0
        pause_on()
        t0 = time.time()
        time.sleep(15)
        n1 = index_photos()
        per, wall = cpu_over(pid(), 10)
        rec["photos_in_10s_after_15s_paused"] = index_photos() - n1
        rec["cpu_percent_while_paused"] = round(sum(per.values()))
        rec["state_file"] = sh(f"cat {data_dir()}/no_backup/perf/scan-state.json").strip()
        if wait_tap("Settings", tries=4) and wait_tap("Smart search", tries=4):
            time.sleep(2)
            rec["status_line_paused"] = status_lines()
        pause_off()
        t1 = time.time()
        n2 = index_photos()
        resumed = None
        while time.time() - t1 < 330:
            time.sleep(3)
            if index_photos() > n2 + 5:
                resumed = round(time.time() - t1)
                break
        rec["seconds_to_resume_after_phone_is_fine"] = resumed
        rec["seconds_from_pause_to_resume"] = round(time.time() - t0)
        rec["status_line_after"] = status_lines()
        rec["workers"] = workers()
    finally:
        pause_off()
        sh(f"am force-stop {PKG}")
    report(rec)


def reset_plain():
    """Smart search off and nothing queued: only the grid and the viewer."""
    root()
    sh(f"am force-stop {PKG}")
    d = data_dir()
    u = uid()
    sh(f"mkdir -p {d}/files")
    sh(f"rm -rf {d}/no_backup/perf {d}/no_backup/people")
    settings = json.dumps({"schemaVersion": 5, "smartSearchEnabled": False})
    sh(f"echo '{settings}' > {d}/files/settings.json; chown {u}:{u} {d}/files/settings.json; restorecon {d}/files/settings.json")
    sh(f"rm -f {d}/no_backup/androidx.work.workdb*")


def thumb_loads():
    """Sizes (px) of every thumbnail loaded since `logcat -c`. Needs the temporary line `Log.i("ThumbRT", "fetch ${data.sizePx}")`
    at the top of MediaThumbFetcher.fetch in BOTH builds being compared (it is not in the app)."""
    return [int(n) for n in re.findall(r"ThumbRT[^:]*: fetch (\d+)", sh("logcat -d -s ThumbRT:I"))]


def cmd_roundtrip(label, trials):
    """Grid > viewer > grid (docs/EFFICIENCY.md, memory cache). Drag (not fling: a fling skips tiles and the count would depend
    on timing) down two screens and back up so the grid has loaded about three screens of thumbnails, open the first photo, page
    through twenty-four full-size photos, go back, and drag over the same three screens again. Reports how many thumbnails were
    loaded while filling the grid and how many had to be loaded again on the way back: fewer is better, zero is the cache
    having kept them all."""
    import measure

    measure.PKG = PKG
    check_release()
    rows = []
    down, up = measure.swipe(540, 1900, 540, 700, 900), measure.swipe(540, 700, 540, 1900, 900)
    for t in range(trials):
        reset_plain()
        sh("logcat -c")
        start_app()
        time.sleep(3)
        measure.seq(*([down] * 2 + [up] * 2), gap=1.4)
        time.sleep(2)
        n_fill = len(thumb_loads())
        sh(measure.tap(*measure.FIRST_TILE))
        time.sleep(1.5)
        measure.seq(*([measure.swipe(900, 1200, 150, 1200, 120)] * 24), gap=1.0)
        time.sleep(1)
        n_viewer = len(thumb_loads())
        mem_viewer = meminfo()
        sh("input keyevent BACK")
        time.sleep(3)
        n_back = len(thumb_loads())
        measure.seq(*([down] * 2 + [up] * 2), gap=1.4)
        time.sleep(2)
        n_again = len(thumb_loads())
        mem_back = meminfo()
        rows.append({
            "trial": t + 1, "loads_filling_grid": n_fill, "loads_in_viewer": n_viewer - n_fill, "loads_on_return": n_back - n_viewer,
            "loads_dragging_over_the_same_screens_again": n_again - n_back,
            "pss_in_viewer": mem_viewer["total"], "pss_back_in_grid": mem_back["total"], "native_back_in_grid": mem_back["native"],
        })
        sh(f"am force-stop {PKG}")
    report({"label": label, "kind": "roundtrip", "trials": rows, "at": time.strftime("%H:%M:%S")})


def cmd_cleanup():
    root()
    sh(f"t=$(cat {STAGE}/screen_off_timeout 2>/dev/null); [ -n \"$t\" ] && settings put system screen_off_timeout $t")
    sh(f"rm -rf {STAGE} /data/local/tmp/sp-ui.xml")
    unroot()
    print("scan_profile: removed the staged files and unrooted adbd")


def main():
    if not SERIAL.startswith("emulator-"):
        sys.exit("scan_profile: emulators only")
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["install", "smart", "people", "fling", "gridscan", "pausecheck", "roundtrip", "cleanup-emulator"])
    ap.add_argument("apk", nargs="?")
    ap.add_argument("--label", default="run")
    ap.add_argument("--seconds", type=int, default=60)
    ap.add_argument("--minutes", type=int, default=0)
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--idle", action="store_true", help="fling: no scan at all (the reference)")
    ap.add_argument("--via", choices=["saver", "unplug"], default="saver", help="pausecheck: what pauses the pass")
    a = ap.parse_args()
    if a.cmd == "install":
        cmd_install(a.apk)
    elif a.cmd == "smart":
        cmd_smart(a.label, a.seconds, a.minutes, False)
    elif a.cmd == "people":
        cmd_people(a.label, a.seconds)
    elif a.cmd == "fling":
        cmd_fling(a.label, a.runs, a.idle)
    elif a.cmd == "gridscan":
        cmd_gridscan(a.label)
    elif a.cmd == "pausecheck":
        cmd_pausecheck(a.via)
    elif a.cmd == "roundtrip":
        cmd_roundtrip(a.label, a.runs)
    else:
        cmd_cleanup()


if __name__ == "__main__":
    main()
