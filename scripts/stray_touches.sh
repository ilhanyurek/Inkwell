#!/usr/bin/env bash
# Puts a hand on the navigation buttons of the running emulator while the installed release build shows a
# note, with buttons and with gestures. Fails if one touch leaves the app or the note, or if two do not.
set -u
. "$(dirname "$0")/on_screen.sh"
what="release build"
failed=0

read -r width height < <(adb shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+' | tr x ' ')
middle=$((width / 2)); button=$((height - 60)); edge=$((height - 5))
home="input tap $middle $button"
recents="input tap $((width * 5 / 6)) $button"
swipe="input swipe $middle $edge $middle $((height * 6 / 10)) 120"
side="input swipe 3 $((height / 2)) $((width / 2)) $((height / 2)) 120"

# Goes on after it, so that one run tells everything.
miss() { echo "FAILED, $mode: $1"; failed=1; }
on_screen() { adb shell "uiautomator dump $screen >/dev/null 2>&1 && cat $screen" | python3 -c "$find" "$1" >/dev/null; }
in_front() { adb shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|ResumedActivity' | grep -q "$app/"; }
stays() {
  adb shell "$2"; sleep 2
  if ! in_front; then miss "$1 left the app"; open
  elif ! on_screen "Eraser" && ! on_screen "Eraser"; then miss "$1 left the page"; tap "Untitled"; wait_for "Eraser"
  else echo "$mode: $1 stays on the page"; fi
  # Until the buttons that were shown are hidden again, and Back is forgotten.
  sleep 4
}
leaves() {
  for _ in 1 2 3 4 5; do
    adb shell "$2"; sleep 2
    in_front || { echo "$mode: $1 leaves the app"; return; }
    sleep 3
  done
  miss "$1 does not leave the app"
}
open() { adb shell am start -W -n $main >/dev/null; sleep 1; }

adb logcat -c
for mode in threebutton gestural; do
  adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.$mode
  sleep 6
  adb shell pm clear $app >/dev/null
  open
  tap "Skip"
  tap "Notes"
  wait_for "New note"
  # Without the page, the first touch does it: the places are right.
  if [ $mode = threebutton ]; then leaves "Home on the list" "$home"; else leaves "a swipe up on the list" "$swipe"; fi
  open
  tap "New note"
  tap "Create"
  wait_for "Eraser"
  tap "OK"
  write
  if [ $mode = threebutton ]; then
    stays "a hand on Home" "$home"
    stays "a hand on Recents" "$recents"
    stays "a swipe up" "$swipe"
    stays "Back once" "input keyevent KEYCODE_BACK"
    leaves "a swipe up and then Home" "$swipe; sleep 0.5; $home"
    open
    stays "a hand on Home after coming back" "$home"
  else
    stays "a swipe up" "$swipe"
    stays "two swipes from the side" "$side; sleep 0.5; $side"
    leaves "two swipes up" "$swipe; sleep 0.5; $swipe"
  fi
  open
  wait_for "Eraser"
  adb shell "input keyevent KEYCODE_BACK; input keyevent KEYCODE_BACK"
  wait_for "New note"
  check
done
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton
test $failed = 0 && echo "The navigation buttons need two touches while writing"
exit $failed
