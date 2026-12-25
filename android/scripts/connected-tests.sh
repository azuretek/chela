#!/bin/bash
# connected-tests.sh: run the instrumented tests with the device's log kept for a post-mortem.
#
# The emulator died twice in the middle of a run on this leg (the connected task then
# reports "Expected 34 tests, received N" and adb finds no device), and the job log
# could not say why: it carries the test results and nothing the device wrote. So the
# device's log is streamed to a file for the whole run, from before the first test,
# because once the emulator is gone nothing can be read from it any more. A crash or
# an ANR in the app reads there as FATAL EXCEPTION or "ANR in"; a log that simply
# stops, with the app healthy up to its last line, is the emulator dying under it.
#
# Every buffer is kept (main, system, crash, events and the kernel's, where the image
# lets the shell read it), and the stream's own end is stamped. After the tests the
# buffers are dumped once more if the device still answers. The diagnostics step in
# android.yml uploads this directory, with the runner's own kernel log, on a failure.
# The exit status is the connected task's, whatever the capture did.
set -uo pipefail
out=diagnostics
mkdir -p "$out"
log="$out/logcat.txt"

timeout 20 adb logcat -c || true
# Every buffer where the image allows it, and the default ones where it does not.
( adb logcat -b all -v threadtime 2>/dev/null || adb logcat -v threadtime ) > "$log" 2>&1 &
stream=$!
echo "streaming the device log to android/$log (pid $stream)"

./gradlew :app:connectedDebugAndroidTest
status=$?

echo "--- the stream ended or was stopped at $(date -u +%H:%M:%S.%N) UTC ---" >> "$log"
if timeout 10 adb get-state >/dev/null 2>&1; then
  timeout 60 adb logcat -d -b all -v threadtime > "$out/logcat-after.txt" 2>&1 || true
  timeout 20 adb shell dumpsys meminfo > "$out/meminfo-after.txt" 2>&1 || true
else
  echo "the device no longer answered after the tests, so the streamed log is all there is" | tee "$out/device-gone.txt"
fi
kill "$stream" 2>/dev/null || true
wait "$stream" 2>/dev/null || true
echo "device log: $(wc -l < "$log") lines"
exit "$status"
