#!/bin/bash
# host-samples.sh: what the runner looks like every two seconds, for as long as it runs.
#
# An emulator that leaves mid-run takes its own log with it, and the device's log cannot
# say what the host was doing. One line per sample: the time (UTC, the clock the job log
# and the device log both keep), the load, memory used and available, swap, the
# emulator's process and resident size, and free disk. android.yml starts it in the
# background and the job's end stops it; the diagnostics upload keeps the file.
set -u
while :; do
  q=$(pgrep -f qemu-system | head -1)
  rss=""
  [ -n "$q" ] && rss=$(awk '/VmRSS/{print $2}' "/proc/$q/status" 2>/dev/null)
  mem=$(free -m | awk '/Mem:/{printf "usedMB=%s availMB=%s ", $3, $7} /Swap:/{printf "swapMB=%s", $3}')
  echo "$(date -u +%H:%M:%S) load=$(cut -d' ' -f1-3 /proc/loadavg | tr ' ' ,) $mem emulator=${q:-none} rssKB=${rss:-0} diskFreeMB=$(df -m / | awk 'NR==2{print $4}')"
  sleep 2
done
