#!/usr/bin/env python3
"""Cold starts and memory, interleaved: base (main), fix with its saved index, fix with none (pm clear first).
Emulator only; both builds are speed-compiled release installs side by side."""
import json
import re
import statistics
import subprocess
import sys
import time

SERIAL = "emulator-5556"
BASE = "com.markfoundry.gallery.ibase"
FIX = "com.markfoundry.gallery.ifix"
PERMS = ("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "ACCESS_MEDIA_LOCATION")


def sh(cmd):
    return subprocess.run(["adb", "-s", SERIAL, "shell", cmd], capture_output=True, text=True).stdout


def grant(pkg):
    for p in PERMS:
        sh(f"pm grant {pkg} android.permission.{p}")
    sh(f"appops set {pkg} MANAGE_MEDIA allow")


def check(pkg):
    out = sh(f"dumpsys package {pkg}")
    if "DEBUGGABLE" in out or "status=speed" not in out:
        sys.exit(f"index_runs: {pkg} is not a speed-compiled release build")


def cold(pkg, settle):
    sh(f"am force-stop {pkg}")
    sh("logcat -c")
    out = sh(f"am start -W -n {pkg}/com.markfoundry.gallery.MainActivity")
    total = re.search(r"TotalTime: (\d+)", out)
    drawn = None
    t0 = time.time()
    while time.time() - t0 < 15:
        log = sh("logcat -d -s ActivityTaskManager:I")
        m = re.search(r"Fully drawn " + re.escape(pkg) + r"/\S*MainActivity: \+(?:(\d+)s)?(\d+)ms", log)
        if m:
            drawn = int(m.group(1) or 0) * 1000 + int(m.group(2))
            break
        time.sleep(0.2)
    time.sleep(settle)
    return {"displayed": int(total.group(1)) if total else None, "drawn": drawn}


def mem(pkg):
    out = sh(f"dumpsys meminfo {pkg}")
    def kb(label):
        m = re.search(label + r":\s+(\d+)", out)
        return int(m.group(1)) if m else None
    return {"java_kb": kb("Java Heap"), "native_kb": kb("Native Heap"), "pss_kb": kb("TOTAL PSS")}


def main():
    rounds = int(sys.argv[1]) if len(sys.argv) > 1 else 5
    out = sys.argv[2] if len(sys.argv) > 2 else "tmp/perf/index_runs.jsonl"
    rows = []
    for r in range(rounds):
        for name, pkg, clear in (("base", BASE, False), ("fix-cache", FIX, False), ("fix-nocache", FIX, True)):
            if clear:
                sh(f"pm clear {pkg}")
                grant(pkg)
            check(pkg)
            res = cold(pkg, settle=8)
            res.update(mem(pkg))
            res.update(name=name, round=r)
            rows.append(res)
            print(json.dumps(res), flush=True)
            with open(out, "a") as f:
                f.write(json.dumps(res) + "\n")
    for name in ("base", "fix-cache", "fix-nocache"):
        sel = [x for x in rows if x["name"] == name]
        med = {k: statistics.median([x[k] for x in sel if x.get(k) is not None]) for k in ("displayed", "drawn", "java_kb", "pss_kb")}
        print(name, "median", json.dumps(med), "drawn", [x["drawn"] for x in sel])


if __name__ == "__main__":
    main()
