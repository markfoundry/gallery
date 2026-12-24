#!/usr/bin/env python3
"""Start and duration (ms from bindApplication) of named sections in an atrace text dump (measure.py trace), for one
process: python3 tools/perf/sections.py tmp/perf/trace-startup.txt <pid> Index,MediaSource,Library.publish"""
import re
import sys
LINE = re.compile(r"^\s*(.+?)-(\d+)\s+(?:\(\s*([\d-]+)\)\s+)?\[\d+\]\s+\S+\s+([\d.]+): tracing_mark_write: (.*)$")
path, pid = sys.argv[1], sys.argv[2]
want = sys.argv[3].split(",") if len(sys.argv) > 3 else None
stacks, t0, out = {}, None, []
for line in open(path, errors="replace"):
    m = LINE.match(line)
    if not m: continue
    tid, tgid, ts, msg = int(m.group(2)), m.group(3), float(m.group(4)) * 1000, m.group(5)
    if (tgid or "").strip() != pid and str(tid) != pid: continue
    if msg.startswith("B|"):
        name = msg.split("|", 2)[2]
        stacks.setdefault(tid, []).append((name, ts))
        if t0 is None and name == "bindApplication":
            t0 = ts
    elif msg.startswith("E"):
        if stacks.get(tid):
            name, start = stacks[tid].pop()
            out.append((start, ts - start, tid, name))
t0 = t0 or min(o[0] for o in out)
first_frame = None
for start, dur, tid, name in sorted(out):
    if name.startswith("Choreographer#doFrame") and first_frame is None and str(tid) == pid: first_frame = start
    if want and not any(name.startswith(w) for w in want): continue
    print(f"{start - t0:8.1f} {dur:8.1f}  {'main' if str(tid) == pid else tid}  {name}")
if first_frame: print(f"first doFrame at {first_frame - t0:.1f}")
