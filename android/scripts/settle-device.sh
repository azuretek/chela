#!/bin/bash
# settle-device.sh: wait, bounded, until the emulator answers a property read promptly.
#
# Gradle's connected test task reads each device's properties (its API level
# among them) through ddmlib, which gives one getprop a couple of seconds. On the
# runner's two-core emulator, just after boot and the boot proof, the device is
# still busy enough that the read misses that deadline, and the device is then
# skipped as "Unknown API Level" with no test run at all. Measured on the first
# pull request that carried instrumented tests (#211): both runs failed that way,
# while main, whose connected task had no tests, never asked. So the leg waits for
# three prompt answers in a row, and stops the app the boot proof left running,
# before the tests start. Every wait is bounded and an exhausted one fails by name.
set -uo pipefail
PKG=com.azuretek.claw.android
timeout 20 adb shell am force-stop "$PKG" || true
quick=0
for i in $(seq 1 90); do
  start=$(date +%s%N)
  sdk=$(timeout 5 adb shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')
  ms=$(( ($(date +%s%N) - start) / 1000000 ))
  if [[ "$sdk" =~ ^[0-9]+$ ]] && [ "$ms" -lt 1000 ]; then quick=$((quick + 1)); else quick=0; fi
  echo "   getprop ro.build.version.sdk answered '$sdk' in $ms ms"
  if [ "$quick" -ge 3 ]; then
    echo "the device answers property reads promptly (after $i reads)"
    exit 0
  fi
  sleep 2
done
echo "::error::the emulator never answered three property reads in under a second each, so the instrumented tests would find no usable device"
exit 1
