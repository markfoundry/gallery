#!/usr/bin/env python3
"""What a background scan costs the phone, measured on the EMULATOR (docs/EFFICIENCY.md). Release build only.

  python3 tools/perf/scan_profile.py install app/build/outputs/apk/release/app-release.apk
  python3 tools/perf/scan_profile.py smart --label before [--seconds 60] [--minutes 0]
  python3 tools/perf/scan_profile.py people --label before [--seconds 60]
  python3 tools/perf/scan_profile.py fling --label before          # a fling flow while a Smart search scan runs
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
    for p in ("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "ACCESS_MEDIA_LOCATION", "POST_NOTIFICATIONS"):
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
    sh(f"rm -rf {d}/no_backup/smartsearch/index.bin* {d}/no_backup/smartsearch/state.json* {d}/no_backup/perf")
    sh(f"mkdir -p {d}/no_backup/smartsearch/models")
    sh(f"for f in {' '.join(SMART_FILES)}; do [ -f {d}/no_backup/smartsearch/models/$f ] || cp {STAGE}/$f {d}/no_backup/smartsearch/models/$f; done")
    settings = json.dumps({"schemaVersion": 4, "smartSearchEnabled": enabled, "smartSearchCharging": False, "smartSearchAuto": True})
    sh(f"echo '{settings}' > {d}/files/settings.json")
    sh(f"chown -R {u}:{u} {d}/no_backup {d}/files; restorecon -R {d}/no_backup {d}/files")
    # No leftover work queued by an earlier run.
    sh(f"rm -f {d}/no_backup/androidx.work.workdb*")


def reset_people():
    root()
    sh(f"am force-stop {PKG}")
    d = data_dir()
    u = uid()
    sh(f"rm -rf {d}/no_backup/people")
    sh(f"mkdir -p {d}/no_backup/people")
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


def start_app():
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


def wait_busy(label, seconds=120):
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


def gc_counts():
    """ART GC lines in the log since it was cleared (only long or pausing GCs are logged, so a floor, not a count)."""
    log = sh(f"logcat -d -s art:I | grep -c ' GC freed'")
    return int(log.strip() or 0)


def cmd_smart(label, seconds, minutes, tail_pause):
    check_release()
    reset_smart()
    sh("logcat -c")
    start_app()
    if not tap_text("Search"):
        tap(*NAV_SEARCH)
        time.sleep(2)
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
        "meminfo_mb": mem, "gc_lines_logged": gc_counts(), "at": time.strftime("%H:%M:%S"),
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


def cmd_people(label, seconds):
    check_release()
    reset_people()
    sh("logcat -c")
    start_app()
    if not tap_text("Library"):
        tap(*NAV_LIBRARY)
        time.sleep(2)
    if not tap_text("People.*"):
        sys.exit("scan_profile: no People card on the Library tab")
    time.sleep(2)
    if not tap_text("Scan now"):
        print("scan_profile: no Scan now button yet; the pass may start by itself", file=sys.stderr)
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
        "threads": top_lines(merged), "meminfo_mb": mem, "gc_lines_logged": gc_counts(), "at": time.strftime("%H:%M:%S"),
    }
    report(rec)
    sh(f"am force-stop {PKG}")


def cmd_fling(label, runs):
    """A fling flow on the Photos grid while a Smart search pass runs (started the way `smart` does)."""
    import measure

    measure.PKG = PKG
    check_release()
    reset_smart()
    start_app()
    tap(*NAV_SEARCH)
    time.sleep(2)
    wait_busy("Smart search")
    time.sleep(15)
    rows = []
    for _ in range(runs):
        tap(*NAV_PHOTOS)
        time.sleep(1.5)
        p = pid()
        measure.gfx_reset()
        n0 = index_photos()
        t0 = time.time()
        measure.flow_fling()
        time.sleep(0.5)
        r = measure.gfx_read()
        r["photos_per_s_during"] = round((index_photos() - n0) / (time.time() - t0), 1)
        r["cpu_percent"] = None
        rows.append(r)
    med = {k: sorted(r[k] for r in rows if r.get(k) is not None)[len([r for r in rows if r.get(k) is not None]) // 2] for k in rows[0] if rows[0][k] is not None}
    report({"label": label, "kind": "fling-while-scanning", "median": med, "runs": rows, "at": time.strftime("%H:%M:%S")})
    sh(f"am force-stop {PKG}")


def cmd_cleanup():
    root()
    sh(f"rm -rf {STAGE} /data/local/tmp/sp-ui.xml")
    unroot()
    print("scan_profile: removed the staged files and unrooted adbd")


def main():
    if not SERIAL.startswith("emulator-"):
        sys.exit("scan_profile: emulators only")
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["install", "smart", "people", "fling", "cleanup-emulator"])
    ap.add_argument("apk", nargs="?")
    ap.add_argument("--label", default="run")
    ap.add_argument("--seconds", type=int, default=60)
    ap.add_argument("--minutes", type=int, default=0)
    ap.add_argument("--runs", type=int, default=3)
    a = ap.parse_args()
    if a.cmd == "install":
        cmd_install(a.apk)
    elif a.cmd == "smart":
        cmd_smart(a.label, a.seconds, a.minutes, False)
    elif a.cmd == "people":
        cmd_people(a.label, a.seconds)
    elif a.cmd == "fling":
        cmd_fling(a.label, a.runs)
    else:
        cmd_cleanup()


if __name__ == "__main__":
    main()
