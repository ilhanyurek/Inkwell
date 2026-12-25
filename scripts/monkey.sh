#!/usr/bin/env bash
# Opens a file of each kind in the installed release build on the running emulator and taps, swipes and
# types at random in it. The seeds are fixed, so that a crash can be repeated. Fails if the app crashes.
set -u
app=com.inkwell.app
main=$app/com.office.app.MainActivity
events=${1:-1000}
seed=1
failed=0

run() {
  adb logcat -c
  # Other apps cannot be opened, and a slow emulator is not an error of the app.
  out=$(adb shell monkey -p $app -s $seed --throttle 20 --pct-syskeys 0 --pct-appswitch 1 --pct-anyevent 0 \
    --ignore-timeouts --ignore-security-exceptions "$events" 2>&1)
  done=$(echo "$out" | sed -n 's/.*Events injected: \([0-9]*\).*/\1/p' | tail -1)
  echo "$1: ${done:-0} of $events events, last in $(adb shell dumpsys activity activities | grep -m1 -oE 'mResumedActivity.*|ResumedActivity:.*' | grep -oE '[a-z.]+/[A-Za-z.]+' | head -1)"
  if adb logcat -d | grep -qE "Process: $app|>>> $app <<<"; then
    echo "Crashed: $1, seed $seed"
    adb logcat -d | grep -E -A40 "FATAL EXCEPTION|>>> $app <<<" | head -80
    failed=1
  elif [ "${done:-0}" -lt "$events" ]; then
    # Without a crash this says that the check itself did not work.
    echo "$out" | tail -5
    failed=1
  fi
  adb shell am force-stop $app
  seed=$((seed + 1))
}

for file in report.docx rich.doc report.odt report.rtf complex.xlsx complex.xls complex.ods deck.pptx legacy.ppt deck.odp book.epub form.pdf; do
  adb push core/src/test/resources/fixtures/$file /data/local/tmp/$file >/dev/null
  adb shell am start -W -a android.intent.action.VIEW -d file:///data/local/tmp/$file -n $main >/dev/null
  run "$file"
done
for _ in 1 2 3 4; do
  adb shell am start -W -n $main >/dev/null
  run "Home"
done
test $failed = 0 && echo "No crash"
exit $failed
