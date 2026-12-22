#!/usr/bin/env bash
# Installs each minified release APK (the open-source and the Google Play build) on the running
# emulator and uses what missing R8 keep rules could break: the first start, a handwritten note
# and the pens on a PDF. Fails if the app crashes or does not get there.
set -u
app=com.inkwell.app
main=$app/com.office.app.MainActivity
screen=/data/local/tmp/screen.xml

# Prints the middle of the first thing on the screen with the text or description $1 that can be used.
find='
import re, sys, xml.etree.ElementTree as tree
def places(node):
    if node.get("enabled") == "false": return
    if sys.argv[1] in (node.get("text"), node.get("content-desc")): yield node.get("bounds")
    for child in node: yield from places(child)
try: root = tree.fromstring(sys.stdin.read())
except tree.ParseError: sys.exit(1)
for bounds in places(root):
    left, top, right, bottom = map(int, re.findall(r"-?\d+", bounds))
    print((left + right) // 2, (top + bottom) // 2)
    sys.exit()
sys.exit(1)
'

fail() {
  echo "The $flavor release build $1"
  adb logcat -d | grep -A30 "FATAL EXCEPTION" | head -60
  exit 1
}

check() {
  if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime: Process: $app"; then fail "crashed"; fi
  adb shell pidof $app >/dev/null || fail "is not running"
}

# Waits until $1 can be used; its place is then in $at.
wait_for() {
  for _ in $(seq 20); do
    at=$(adb shell "uiautomator dump $screen >/dev/null 2>&1 && cat $screen" | python3 -c "$find" "$1") && return
    check
    sleep 1
  done
  echo "On the screen:"; adb shell cat $screen | grep -oE '(text|content-desc)="[^"]+"' | sort -u
  fail "does not show \"$1\""
}

tap() { wait_for "$1"; adb shell input tap $at; }

# A line across the page, which can then be undone.
write() { adb shell input stylus swipe 300 1100 800 1250 500; wait_for "Undo"; }

./gradlew -q :app:assembleFossRelease :app:assemblePlayRelease || exit 1
adb push core/src/test/resources/fixtures/form.pdf /data/local/tmp/form.pdf >/dev/null
for flavor in foss play; do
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
  adb shell input keyevent KEYCODE_BACK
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
