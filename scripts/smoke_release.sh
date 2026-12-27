#!/usr/bin/env bash
# Installs each minified release APK (the open-source and the Google Play build) on the running
# emulator and uses what missing R8 keep rules could break: the first start, a handwritten note
# and the pens on a PDF. Fails if the app crashes or does not get there.
set -u
. "$(dirname "$0")/on_screen.sh"

./gradlew -q :app:assembleFossRelease :app:assemblePlayRelease || exit 1
adb push core/src/test/resources/fixtures/form.pdf /data/local/tmp/form.pdf >/dev/null
for flavor in foss play; do
  what="$flavor release build"
  adb install -r app/build/outputs/apk/$flavor/release/app-$flavor-release.apk || exit 1
  adb shell pm clear $app >/dev/null
  adb logcat -c
  adb shell am start -W -n $main >/dev/null
  tap "Skip"

  tap "Notes"
  tap "New note"
  tap "Create"
  wait_for "Eraser"
  write
  # Once may be the hand on the button.
  adb shell "input keyevent KEYCODE_BACK; input keyevent KEYCODE_BACK"
  wait_for "New note"
  tap "Untitled"
  wait_for "Eraser"

  # A PDF through the system "view" path, using a file the shell can read.
  adb shell am start -W -a android.intent.action.VIEW -t application/pdf -d file:///data/local/tmp/form.pdf -n $main >/dev/null
  tap "Write"
  wait_for "Done"
  write
  tap "Done"
  wait_for "Annotate"
  wait_for "Save"
  check
  echo "Release smoke test passed ($flavor)"
done
