#!/bin/zsh
# A/B a flow across builds on the emulator, rounds interleaved, one traced run each (tools/perf/trace_frames.py).
#   tools/perf/ab.sh <flow> <rounds> name=path.apk ...         installs + compiles before every run
#   tools/perf/ab.sh <flow> <rounds> name=pkg:com.x.y ...       side-by-side installs (applicationIdSuffix builds)
# Prints the frame and main-thread WORK lines of every trace and keeps each trace's full breakdown in
# tmp/perf/ab-<flow>-<name>-<round>.txt. The raw trace (over 100 MB for a fling) is deleted unless KEEP_TRACES=1.
# Extra measure.py options (--columns 4, --tail 3) go in AB_OPTS. Run from the repo root.
# AB_FRESH_THUMBS=1 empties the media provider's thumbnail cache before every run: with the full synthetic library
# it outgrows the emulator's 6 GB data partition, and a full disk crashes the app (WorkManager cannot open its
# database) and stops the caching. Each run's warm-up play then fills the cache for that flow again.
flow=$1; rounds=$2; shift 2
SKIP="--skip=3500"; [[ $flow == startup ]] && SKIP="--skip=0"
for r in $(seq 1 $rounds); do
  for spec in "$@"; do
    name=${spec%%=*}; target=${spec#*=}
    if [[ $target == pkg:* ]]; then
      export PERF_PKG=${target#pkg:}
    else
      export PERF_PKG=com.markfoundry.gallery
      python3 tools/perf/measure.py install $target > /dev/null
    fi
    [[ $AB_FRESH_THUMBS == 1 ]] && adb -s emulator-5556 shell \
      'find /sdcard/Pictures/.thumbnails /sdcard/Movies/.thumbnails -maxdepth 1 -name "*.jpg" -delete > /dev/null 2>&1'
    python3 tools/perf/measure.py trace $flow --tag="-$name-$r" --out tmp/perf/ab.jsonl ${=AB_OPTS} > /dev/null
    pid=$(adb -s emulator-5556 shell pidof $PERF_PKG)
    trace=tmp/perf/trace-$flow-$name-$r.txt
    summary=tmp/perf/ab-$flow-$name-$r.txt
    free=$(adb -s emulator-5556 shell df -h /data | tail -1 | awk '{print $4}')
    if [[ -z $pid ]]; then
      echo "== $flow $name round $r: the app is not running after the flow (crashed?); no summary. /data free: $free"
    else
      python3 tools/perf/trace_frames.py $trace --pid $pid --top 40 $SKIP > $summary
      echo "== $flow $name round $r (/data free: $free)"
      sed -n '1,2p' $summary
    fi
    [[ $KEEP_TRACES == 1 ]] || rm -f $trace
  done
done
