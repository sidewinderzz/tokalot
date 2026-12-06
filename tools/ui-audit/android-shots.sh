#!/usr/bin/env bash
# UI audit helper: installs the debug APK on the emulator and screenshots the main screens,
# Settings pages, the welcome steps and the keyboard, in light, dark, small screen and large text.
set -u
OUT=${OUT:-shots}; mkdir -p "$OUT"
PKG=com.tokalot.app; ACT=$PKG/.MainActivity
HERE=$(cd "$(dirname "$0")" && pwd)
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0

shot() { sleep 1.5; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
tap() { # tap the element showing this text
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1
  local xy; xy=$(python3 "$HERE/find.py" /tmp/u.xml "$1") || { echo "no '$1' on screen"; return 1; }
  adb shell input tap $xy; sleep 1
}
down() { adb shell input swipe 540 1800 540 500 400; sleep 1; }
start() { adb shell am start -W -S -n $ACT "$@" >/dev/null; sleep 2; }

seed() { # a few sample dictations on Home
  NOW=$(date +%s)000
  J="[{\"id\":1,\"time\":$((NOW/1000-300))000,\"text\":\"Running about 10 minutes late, save me a seat\",\"raw\":\"running about ten minutes late save me a seat\",\"dur\":4000,\"ai\":true,\"label\":\"WhatsApp\"},{\"id\":2,\"time\":$((NOW/1000-3600))000,\"text\":\"Hi Sam,\\n\\nThanks for sending the quote. Could we move the delivery to Thursday? Friday is booked.\\n\\nThanks,\\nAlex\",\"raw\":\"hi sam thanks for sending the quote\",\"dur\":11000,\"ai\":true,\"label\":\"Gmail\"},{\"id\":3,\"time\":$((NOW/1000-90000))000,\"text\":\"Pick up milk, bread and batteries on the way home.\",\"raw\":\"pick up milk bread and batteries on the way home\",\"dur\":5000,\"ai\":true,\"label\":\"Messages\"}]"
  adb shell am force-stop $PKG
  echo "$J" | adb shell "run-as $PKG sh -c 'cat > files/history.json'"
}

run() { # $1 = suffix. A short pass over the screens the UI fixes changed.
  local s=$1
  adb shell pm clear $PKG >/dev/null; adb shell pm grant $PKG android.permission.RECORD_AUDIO 2>/dev/null
  start
  shot "welcome-1$s"
  tap "Next" || true; shot "welcome-2$s"; down; shot "welcome-2b$s"
  adb shell pm clear $PKG >/dev/null; start
  tap "Skip setup" || true; shot "empty-home$s"
  seed; start
  start --es com.tokalot.app.TAB HOME; shot "home$s"
  tap "Menu" && shot "menu$s"; adb shell input keyevent KEYCODE_BACK
  start --es com.tokalot.app.TAB STYLE; down; down; down; down; shot "style-bottom$s"
  tap "Advanced" && { sleep 1; down; down; shot "style-advanced$s"; }
  for p in "Keyboard" "Privacy"; do
    start --ez com.tokalot.app.SETTINGS true
    tap "$p" || { down; tap "$p"; } || continue
    shot "set-${p,,}$s"; down; shot "set-${p,,}-b$s"
  done
  start --ez com.tokalot.app.SETTINGS true; tap "Keyboard" && { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1
    XY=$(python3 - <<'PY'
import re, xml.etree.ElementTree as ET
for n in ET.parse('/tmp/u.xml').iter('node'):
    if (n.get('content-desc') or '').startswith('More about '):
        a,b,c,d = map(int, re.findall(r'\d+', n.get('bounds'))); print((a+c)//2, (b+d)//2); break
PY
)
    [ -n "$XY" ] && adb shell input tap $XY && shot "set-keyboard-open$s"; }
}

run ""
adb shell "cmd uimode night yes"; sleep 2; run "-dark"; adb shell "cmd uimode night no"
ls "$OUT" | wc -l
exit 0

# The keyboard, on the Home search box.
adb shell ime enable $PKG/.TokalotKeyboard; adb shell ime set $PKG/.TokalotKeyboard
start --es com.tokalot.app.TAB DICTIONARY
adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null
XY=$(python3 - <<'PY'
import re, xml.etree.ElementTree as ET
for n in ET.parse('/tmp/u.xml').iter('node'):
    if n.get('class') == 'android.widget.EditText':
        a,b,c,d = map(int, re.findall(r'\d+', n.get('bounds'))); print((a+c)//2, (b+d)//2); break
PY
)
[ -n "$XY" ] && adb shell input tap $XY; sleep 2; shot keyboard
adb shell input text "hello"; shot keyboard-typing
adb shell "cmd uimode night yes"; sleep 2; start --es com.tokalot.app.TAB DICTIONARY; [ -n "$XY" ] && adb shell input tap $XY; sleep 2; shot keyboard-dark
ls "$OUT" | wc -l
