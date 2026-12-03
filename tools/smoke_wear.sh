#!/bin/bash
# Wear OS emulator smoke test: install, launch, visit each screen, screenshot, collect crashes.
set -x
PKG=com.skirf26.nightreader
O=shots-wear
mkdir -p $O
for i in $(seq 1 60); do adb shell dumpsys activity activities 2>/dev/null | grep -q "mResumedActivity\|topResumedActivity" && break; sleep 3; done
sleep 45
adb install -r -g wear/build/outputs/apk/debug/wear-debug.apk
adb shell am start -W -n $PKG/app.nightowl.wear.WearActivity
sleep 8
adb exec-out screencap -p > $O/00-home.png
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  b=$(python3 - "$1" <<'PY'
import re,sys
x=open('/tmp/ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    if f'text="{sys.argv[1]}"' in n or f'content-desc="{sys.argv[1]}"' in n:
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]+)"',n).group(1))))
        print((a[0]+a[2])//2,(a[1]+a[3])//2); break
PY
)
  [ -n "$b" ] && adb shell input tap $b && return 0
  echo "no element $1"; return 1
}
back() { adb shell input keyevent KEYCODE_BACK; sleep 2; }
tap_text "Phone remote"; sleep 4; adb exec-out screencap -p > $O/01-remote.png
adb shell input swipe 200 300 200 80 300; sleep 2; adb exec-out screencap -p > $O/02-remote-scrolled.png
back
tap_text "On this watch"; sleep 3; adb exec-out screencap -p > $O/03-watch-books.png
back
adb shell input swipe 200 300 200 80 300; sleep 1
tap_text "Sleep timer"; sleep 3; adb exec-out screencap -p > $O/04-sleep.png
tap_text "15 minutes"; sleep 2; adb exec-out screencap -p > $O/05-after-sleep.png
adb logcat -d > $O/logcat.txt
echo "===== CRASHES ====="
grep -B2 -A30 "Process: $PKG" $O/logcat.txt | head -150
exit 0
