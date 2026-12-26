#!/bin/zsh
# Throwaway spike (branch spike/promptseg): one launch of the prompt-segmenter harness on the shared emulator.
# usage: [SPIKE_SERIAL=<serial>] tools/spike/run.sh <describe|edgetam|slimsam|u2netp> [photos-dir-on-device] [hold-seconds] [extra am args, e.g. --es dir edgetam-fp32 --es encoder vision_encoder.onnx --es decoder prompt_encoder_mask_decoder.onnx]
# Holds the emulator lock only while it runs. Output: <worktree>/tmp/spike-out/<mode>/ (logcat.txt, meminfo.log, pulled masks and tsv).
setopt err_exit pipe_fail
MODE=${1:?mode}
PHOTOS=${2:-/data/local/tmp/spike/photos}
HOLD=${3:-8}
shift $(( $# < 3 ? $# : 3 ))
S=${SPIKE_SERIAL:-emulator-5556}
PKG=com.markfoundry.gallery.spike
WT=${0:A:h:h:h}
OUT=$WT/tmp/spike-out/$MODE
LOCK=$HOME/markLab/gallery/tmp/emu-lock.sh
A() { timeout 25 adb -s $S "$@" }

rm -rf $OUT; mkdir -p $OUT
# The lock is for the shared emulator only; another serial (a real phone the owner points this at) needs none.
if [[ $S == emulator-5556 ]]; then
  zsh $LOCK acquire
  trap 'zsh $LOCK release' EXIT INT TERM
fi

A shell am force-stop $PKG || true
A logcat -c || true
adb -s $S logcat -v threadtime PromptSeg:I onnxruntime:V AndroidRuntime:E '*:S' > $OUT/logcat.txt &
LOGPID=$!
A shell am start -W -n $PKG/com.markfoundry.gallery.spike.PromptSegHarnessActivity --es mode $MODE --es photos $PHOTOS --ei hold $HOLD "$@" > $OUT/am-start.txt

# Sample dumpsys meminfo about once a second until the harness says END (or 25 minutes).
(
  while true; do
    echo "== $(date +%H:%M:%S)"
    timeout 25 adb -s $S shell dumpsys meminfo $PKG | grep -E "^ +(Native Heap|Dalvik Heap|Code|Graphics|TOTAL|Private Other|System)" || true
    sleep 1
  done
) > $OUT/meminfo.log 2>&1 &
MEMPID=$!

for i in {1..500}; do
  if grep -q "END mode=$MODE" $OUT/logcat.txt; then break; fi
  sleep 3
done
sleep 2
kill $MEMPID $LOGPID 2>/dev/null || true
A pull /sdcard/Android/data/$PKG/files/spike-out/$MODE/. $OUT/files > $OUT/pull.txt 2>&1 || true
grep -c . $OUT/logcat.txt
