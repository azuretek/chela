#!/bin/bash
# Experiment only (#241): what the runner looked like every two seconds, for a post-mortem
# of an emulator that vanishes mid-run. Killed with the job.
while :; do
  q=$(pgrep -f qemu-system | head -1)
  rss=""
  [ -n "$q" ] && rss=$(awk '/VmRSS/{print $2}' "/proc/$q/status" 2>/dev/null)
  mem=$(free -m | awk '/Mem:/{print "used=" $3 " avail=" $7} /Swap:/{print "swap=" $3}' | tr '\n' ' ')
  echo "$(date -u +%H:%M:%S) load=$(cut -d' ' -f1-3 /proc/loadavg) $mem qemu=${q:-none} rssKB=${rss:-0} diskMB=$(df -m / | awk 'NR==2{print $4}')"
  sleep 2
done
