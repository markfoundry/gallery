#!/usr/bin/env python3
"""Reads an atrace text dump (measure.py trace) and prints the app's main-thread frame breakdown.

  python3 tools/perf/trace_frames.py tmp/perf/trace-fling.txt [--pid N] [--top 25]

For every Choreographer#doFrame on the main thread: count and percentiles; for frames over 16.7 ms, the slices
inside them that took the most time (total, by name). Also lists the slowest named slices on any app thread, so the
app's own sections (Trace.beginSection) show up with their durations.
"""
import argparse
import collections
import re
import statistics

LINE = re.compile(r"^\s*(.+?)-(\d+)\s+(?:\(\s*([\d-]+)\)\s+)?\[\d+\]\s+\S+\s+([\d.]+): tracing_mark_write: (.*)$")
SCHED = re.compile(r"^\s*.+?-(\d+)\s+(?:\(\s*([\d-]+)\)\s+)?\[\d+\]\s+\S+\s+([\d.]+): sched_switch: prev_comm=(.*?) prev_pid=(\d+) .*?next_pid=(\d+)")


def parse(path, pid=None):
    stacks = collections.defaultdict(list)
    slices = []  # (tid, name, start, dur, depth)
    names = {}
    global RUNS, THREAD_CPU, OPEN
    RUNS = []  # on-CPU intervals of the main thread (tid == pid)
    THREAD_CPU = collections.Counter()  # on-CPU ms per thread name of the app
    on_cpu = {}
    for line in open(path, errors="replace"):
        if "sched_switch" in line and pid:
            m = SCHED.match(line)
            if m:
                tgid = m.group(2)
                ts = float(m.group(3)) * 1000
                comm, prev, nxt = m.group(4), int(m.group(5)), int(m.group(6))
                if prev in on_cpu:
                    start = on_cpu.pop(prev)
                    if prev == pid:
                        RUNS.append((start, ts))
                    if tgid and tgid.strip().isdigit() and int(tgid) == pid:
                        THREAD_CPU[re.sub(r"-?\d+$", "", comm)] += ts - start
                on_cpu[nxt] = ts
            continue
        m = LINE.match(line)
        if not m:
            continue
        tname, tid, tgid, ts, body = m.groups()
        tid = int(tid)
        names[tid] = tname
        ts = float(ts) * 1000
        if body.startswith("B|"):
            parts = body.split("|", 2)
            p = int(parts[1])
            if pid and p != pid:
                continue
            stacks[tid].append((parts[2] if len(parts) > 2 else "?", ts, p))
        elif body.startswith("E"):
            if stacks[tid]:
                name, start, p = stacks[tid].pop()
                slices.append((tid, p, re.sub(r"\s+\d+$", "", name), start, ts - start, len(stacks[tid])))
    OPEN = collections.Counter(re.sub(r"\s+\d+$", "", e[0]) for st in stacks.values() for e in st)  # never ended
    return slices, names


def pct(v, q):
    v = sorted(v)
    return v[min(len(v) - 1, int(q * len(v)))] if v else 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("trace")
    ap.add_argument("--pid", type=int)
    ap.add_argument("--top", type=int, default=25)
    ap.add_argument("--skip", type=float, default=0, help="ms after the first frame to leave out (the cold start)")
    a = ap.parse_args()
    slices, names = parse(a.trace, a.pid)
    frames = [s for s in slices if s[2] == "Choreographer#doFrame" and s[0] == s[1]]
    if frames and a.skip:
        first = min(f[3] for f in frames)
        frames = [f for f in frames if f[3] >= first + a.skip]
    if not frames:
        print("no doFrame slices found")
        return
    main_tid = frames[0][0]
    durs = [f[4] for f in frames]
    print(f"main thread {main_tid}: {len(frames)} doFrame, p50 {pct(durs, .5):.1f} p90 {pct(durs, .9):.1f} "
          f"p95 {pct(durs, .95):.1f} p99 {pct(durs, .99):.1f} max {max(durs):.1f} ms, "
          f"over 16.7: {sum(d > 16.7 for d in durs)}, over 33: {sum(d > 33 for d in durs)}")
    # The emulator renders with SwiftShader, so the main thread mostly waits for the render thread (postAndWait).
    # What a fast GPU phone pays is the rest: input, animation, composition, measure, layout and recording.
    waits = collections.defaultdict(float)
    by_main = [s for s in slices if s[0] == main_tid]
    fi = 0
    frames_sorted = sorted(frames, key=lambda f: f[3])
    for s in sorted(by_main, key=lambda s: s[3]):
        if s[2] not in ("postAndWait", "dequeueBuffer"):
            continue
        for f in frames_sorted:
            if f[3] <= s[3] <= f[3] + f[4]:
                waits[f[3]] += s[4]
                break
    work = [f[4] - waits[f[3]] for f in frames]
    print(f"main-thread WORK per frame (doFrame minus render-thread waits): p50 {pct(work, .5):.1f} "
          f"p90 {pct(work, .9):.1f} p95 {pct(work, .95):.1f} p99 {pct(work, .99):.1f} max {max(work):.1f} ms, "
          f"over 8.3: {sum(w > 8.3 for w in work)}, over 16.7: {sum(w > 16.7 for w in work)}, total {sum(work):.0f} ms")
    if RUNS:
        t0 = min(f[3] for f in frames)
        t1 = max(f[3] + f[4] for f in frames)
        busy = sum(min(e, t1) - max(b, t0) for b, e in RUNS if e > t0 and b < t1)
        inside = 0.0
        for b, e in RUNS:
            for f in frames_sorted:
                lo, hi = max(b, f[3]), min(e, f[3] + f[4])
                if hi > lo:
                    inside += hi - lo
        print(f"main thread on CPU {busy:.0f} ms over {t1 - t0:.0f} ms; outside doFrame {busy - inside:.0f} ms")
        # Long stretches on CPU outside frames block input and the next frame.
        longs = []
        for b, e in RUNS:
            if e - b > 8:
                longs.append((e - b, b))
        longs.sort(reverse=True)
        print("  longest uninterrupted main-thread runs (ms):", [round(d, 1) for d, _ in longs[:10]])
    worst = sorted(zip(work, frames), key=lambda x: -x[0])[:8]
    print("\nworst frames by WORK (ms): inner slices over 1 ms")
    for w, f in worst:
        inner = [s for s in by_main if s[3] >= f[3] and s[3] + s[4] <= f[3] + f[4] + 0.001 and s is not f and s[4] > 1
                 and s[2] not in ("postAndWait",)]
        desc = ", ".join(f"{s[2][:40]} {s[4]:.1f}" for s in sorted(inner, key=lambda s: s[3])[:12])
        print(f"  {w:6.1f}  {desc}")
    slow = [f for f in frames if f[4] > 16.7]
    agg = collections.Counter()
    for f in slow:
        for s in slices:
            if s[0] == main_tid and s[3] >= f[3] and s[3] + s[4] <= f[3] + f[4] + 0.001 and s is not f:
                agg[s[2]] += s[4]
    print(f"\nslices inside the {len(slow)} slow frames (total ms):")
    for name, t in agg.most_common(a.top):
        print(f"  {t:8.1f}  {name[:110]}")
    out_frame = collections.Counter()
    for s in slices:
        if s[0] == main_tid and s[5] == 0 and s[2] != "Choreographer#doFrame" and s[4] > 4:
            out_frame[s[2]] += s[4]
    print("\nmain-thread top-level slices outside doFrame over 4 ms (total ms):")
    for name, t in out_frame.most_common(15):
        print(f"  {t:8.1f}  {name[:110]}")
    if THREAD_CPU:
        print("\napp threads on CPU over the whole trace (ms):", ", ".join(f"{n} {t:.0f}" for n, t in THREAD_CPU.most_common(8)))
    # Garbage collection: how many collections ran, and how long the main thread waited for one inside frames
    # (a suspend check or the thread list lock while a collector pauses threads).
    t0 = min(f[3] for f in frames)
    gcs = collections.Counter(s[2] for s in slices if s[3] >= t0 and s[2].endswith(" GC") and s[5] == 0)
    spans = sorted((s[3], s[3] + s[4]) for s in by_main if s[3] >= t0 and (
        s[2] == "FullSuspendCheck" or s[2].startswith("Lock contention on thread list lock") or s[2].startswith("WaitForGcToComplete")))
    waits_gc, end = 0.0, float("-inf")
    for b, e in spans:  # nested waits count once
        if e > end:
            waits_gc += e - max(b, end)
            end = e
    print(f"\ngc: {sum(gcs.values())} collections ({', '.join(f'{n} {c}' for n, c in gcs.most_common(4))}); "
          f"main thread waited {waits_gc:.0f} ms on GC suspends")
    # Thumbnail landing: the last touch, then how long until the last thumbnail load after it ended.
    inputs = [s for s in slices if s[0] == main_tid and s[2].startswith("deliverInputEvent")]
    loads = [s for s in slices if s[2] == "MediaThumb.load"]
    if loads:
        print(f"\nthumbnail loads: {len(loads)}, total {sum(s[4] for s in loads):.0f} ms, p50 {pct([s[4] for s in loads], .5):.1f} "
              f"p95 {pct([s[4] for s in loads], .95):.1f} ms, still running when the trace stopped: {OPEN['MediaThumb.load']}")
        if inputs:
            last = max(s[3] + s[4] for s in inputs)
            after = [s for s in loads if s[3] + s[4] > last]
            if after:
                print(f"  landing: last load ends {max(s[3] + s[4] for s in after) - last:.0f} ms after the last touch "
                      f"({len(after)} loads end after it)")
    longest = collections.defaultdict(list)
    for s in slices:
        longest[s[2]].append(s[4])
    print("\nslowest slices on any app thread (max / total ms, count):")
    for name, v in sorted(longest.items(), key=lambda kv: -max(kv[1]))[: a.top]:
        print(f"  {max(v):8.1f} {sum(v):9.1f} {len(v):6d}  {name[:100]}")


if __name__ == "__main__":
    main()
