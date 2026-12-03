#!/bin/bash
# Emulator smoke test: install, import every sample format, open, start read-aloud, screenshot.
set -x
PKG=com.skirf26.nightreader
APK=app/build/outputs/apk/debug/app-debug.apk
S=/tmp/samples
O=shots
mkdir -p $O
adb install -r -g $APK
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell am start -W -n $PKG/app.nightowl.MainActivity
sleep 6
adb exec-out screencap -p > $O/00-launch.png

tap_desc() {  # tap the first UI element whose content-desc matches $1
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  b=$(python3 - "$1" <<'PY'
import re,sys
x=open('/tmp/ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    if f'content-desc="{sys.argv[1]}"' in n:
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]+)"',n).group(1))))
        print((a[0]+a[2])//2,(a[1]+a[3])//2); break
PY
)
  [ -n "$b" ] && adb shell input tap $b && return 0
  echo "no element $1"; return 1
}

n=1
for f in sample.epub sample.pdf sample.mobi sample.fb2 sample.docx sample.html sample.md sample.rtf sample.txt sample.cbz audiobook.zip; do
  [ -f $S/$f ] || continue
  adb push $S/$f /data/local/tmp/$f >/dev/null
  adb shell "run-as $PKG sh -c 'mkdir -p files/incoming && cat /data/local/tmp/$f > files/incoming/$f'"
  adb shell am start -n $PKG/app.nightowl.MainActivity -a android.intent.action.VIEW -d "file:///data/data/$PKG/files/incoming/$f"
  sleep 9
  printf -v num "%02d" $n
  adb exec-out screencap -p > "$O/$num-open-$f.png"
  case $f in
    sample.epub|sample.txt)
      tap_desc "Read aloud" ; sleep 8
      adb exec-out screencap -p > "$O/$num-reading-$f.png" ;;
    audiobook.zip)
      tap_desc "Play" ; sleep 6
      adb exec-out screencap -p > "$O/$num-playing-$f.png"
      tap_desc "Chapters" ; sleep 2
      adb exec-out screencap -p > "$O/$num-parts-$f.png"
      adb shell input keyevent KEYCODE_BACK; sleep 1 ;;
  esac
  adb shell input keyevent KEYCODE_BACK; sleep 2
  n=$((n+1))
done
adb shell am start -W -n $PKG/app.nightowl.MainActivity
sleep 3
adb exec-out screencap -p > $O/90-library.png
tap_desc "Voices" ; sleep 8
adb exec-out screencap -p > $O/91-voices.png
adb shell input keyevent KEYCODE_BACK; sleep 2
tap_desc "Settings" ; sleep 3
adb exec-out screencap -p > $O/92-settings.png
adb shell cmd notification list > $O/notifications.txt 2>&1 || true
adb shell dumpsys media_session > $O/media_session.txt 2>&1 || true
adb logcat -d > $O/logcat.txt
grep -E "FATAL EXCEPTION|AndroidRuntime" -A 25 $O/logcat.txt > $O/crashes.txt || true
echo "crash lines: $(wc -l < $O/crashes.txt)"
echo "===== CRASHES ====="
grep -B2 -A30 "Process: com.skirf26" $O/crashes.txt | head -200
echo "===== APP LOG ====="
grep -iE "nightreader|nightowl|TextToSpeech|TtsPlayer|MediaSession" $O/logcat.txt | grep -iE " E |W/|E/| W " | head -80
exit 0
