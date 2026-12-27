# Sourced by the scripts that use the installed app on the running emulator. $what names the build in messages.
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
  echo "The $what $1"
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

# Android's own hint about hidden buttons would lie over the page.
adb shell settings put secure immersive_mode_confirmations confirmed
