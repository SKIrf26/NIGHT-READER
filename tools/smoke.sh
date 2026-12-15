#!/bin/bash
# Emulator smoke test: install, import every sample format, open, start read-aloud, screenshot.
set -x
PKG=com.skirf26.nightreader
APK=app/build/outputs/apk/debug/app-debug.apk
S=/tmp/samples
O=shots
mkdir -p $O
adb install -r -g $APK
adb shell settings put global hide_error_dialogs 1 >/dev/null 2>&1 || true
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell am start -W -n $PKG/app.nightowl.MainActivity
sleep 6
adb exec-out screencap -p > $O/00-launch.png

tap_desc() {  # tap the first UI element whose content-desc or text matches $1 (exact), or contains it with $2=partial
  rm -f /tmp/ui.xml
  for t in 1 2 3; do
    adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 && [ -s /tmp/ui.xml ] && break; sleep 2
  done
  [ -s /tmp/ui.xml ] || { echo "ui dump failed for $1"; return 1; }
  if grep -q "isn&apos;t responding\|isn't responding" /tmp/ui.xml; then   # emulator system popup: choose Wait, then look again
    adb shell input keyevent KEYCODE_BACK; adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1; sleep 2
    adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  fi
  b=$(python3 - "$1" "${2:-exact}" "${3:-tap}" <<'PY'
import re,sys,html
x=open('/tmp/ui.xml',encoding='utf-8').read()
want, mode = sys.argv[1], sys.argv[2]
for m in re.finditer(r'<node [^>]*>', x):
    n=m.group(0)
    vals=[html.unescape(v) for v in re.findall(r'(?:content-desc|text)="([^"]*)"', n)]
    if any((v==want) if mode=='exact' else (want in v) for v in vals):
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]+)"',n).group(1))))
        print((a[0]+a[2])//2,(a[1]+a[3])//2); break
PY
)
  if [ -z "$b" ]; then echo "no element $1"; cp /tmp/ui.xml "$O/ui-fail-$(echo "$1" | tr -cd "A-Za-z0-9").xml"; grep -o "text=\"[^\"]*\"\|content-desc=\"[^\"]*\"" /tmp/ui.xml | grep -v "=\"\"" | head -15; return 1; fi
  if [ "${3:-tap}" = "long" ]; then adb shell input swipe $b $b 900; else adb shell input tap $b; fi
}
shot() { sleep ${2:-2}; adb exec-out screencap -p > "$O/$1.png"; }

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
shot 90-library 3
# --- extra screens for the user guide ---
relaunch() { adb shell am force-stop $PKG; sleep 1; adb shell am start -W -n $PKG/app.nightowl.MainActivity >/dev/null; sleep 4; }
H=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${H%x*}; HH=${H#*x}
relaunch; shot 90-library 1
relaunch; tap_desc "Add books" && shot g01-add-menu && tap_desc "From Dropbox…" && shot g02-dropbox 3
relaunch; tap_desc "More" && shot g03-more-menu && tap_desc "Voices" && shot g04-voices 8
relaunch; tap_desc "More" && sleep 1 && tap_desc "Settings" && shot g05-settings 3 && \
  for i in 1 2 3 4 5 6; do adb shell input swipe $((W/2)) $((HH*3/4)) $((W/2)) $((HH/4)) 500; shot g05-settings-$i 1; done
relaunch; tap_desc "More" && sleep 1 && tap_desc "Show as list" && shot g06-list && tap_desc "More" && sleep 1 && tap_desc "Show as grid"
relaunch; tap_desc "Search" && sleep 1 && adb shell input text "EPUB" && sleep 2 && adb shell input keyevent KEYCODE_BACK && sleep 1; tap_desc "The Quiet Night (EPUB)" partial && shot g07-reader 4 && {
  tap_desc "Appearance" && shot g08-appearance; adb shell input keyevent KEYCODE_BACK; sleep 1
  tap_desc "Contents" && shot g09-contents; adb shell input keyevent KEYCODE_BACK; sleep 1
  tap_desc "Sleep" && shot g10-sleep; adb shell input keyevent KEYCODE_BACK; sleep 1
  tap_desc "Every page smelled" partial long && shot g11-paragraph-menu; adb shell input keyevent KEYCODE_BACK; sleep 1
  tap_desc "Read aloud" && shot g12-reading-aloud 6; tap_desc "Read aloud"; sleep 1
  tap_desc "More" && shot g13-reader-more; }
relaunch; tap_desc "Sample Audiobook" && shot g14-player 4 && {
  tap_desc "Sleep" partial && shot g15-player-sleep; adb shell input keyevent KEYCODE_BACK; sleep 1
  tap_desc "1.00×" partial && shot g16-speed; adb shell input keyevent KEYCODE_BACK; sleep 1
  tap_desc "Chapters" && shot g18-parts; }
relaunch; tap_desc "CBZ" partial && shot g17-comic 3
relaunch; tap_desc "More" && sleep 1 && tap_desc "Settings" && sleep 2 && for i in 1 2 3 4 5 6 7 8; do adb shell input swipe $((W/2)) $((HH*3/4)) $((W/2)) $((HH/4)) 500; sleep 0.5; done && shot g19-settings-end 1
# --- page-turning stress test on a long book ---
if [ -f $S/long.epub ]; then
  relaunch
  adb push $S/long.epub /data/local/tmp/long.epub >/dev/null
  adb shell "run-as $PKG sh -c 'mkdir -p files/incoming && cat /data/local/tmp/long.epub > files/incoming/long.epub'"
  adb shell am start -n $PKG/app.nightowl.MainActivity -a android.intent.action.VIEW -d "file:///data/data/$PKG/files/incoming/long.epub"
  sleep 9; shot s0-long-open 1
  for i in $(seq 1 30); do adb shell input tap $((W*9/10)) $((HH/2)); sleep 0.35; done; shot s1-tapped-forward 1
  for i in $(seq 1 12); do adb shell input swipe $((W*8/10)) $((HH/2)) $((W/10)) $((HH/2)) 120; sleep 0.4; done
  for i in $(seq 1 8); do adb shell input swipe $((W/10)) $((HH/2)) $((W*8/10)) $((HH/2)) 120; sleep 0.4; done; shot s2-swiped 1
  for i in 1 2 3 4 5; do adb shell input tap $((W/2)) $((HH/2)); sleep 0.8; done; shot s3-menus 1
  tap_desc "Read aloud"; sleep 3
  for i in $(seq 1 10); do adb shell input tap $((W*9/10)) $((HH/2)); sleep 0.8; done
  for i in 1 2 3; do adb shell input tap $((W/10)) $((HH/2)); sleep 0.8; done; shot s4-reading-turning 1
  adb shell input swipe $((W/2)) $((HH/3)) $((W/2)) $((HH/3)) 900; shot s5-longpress 1; adb shell input keyevent KEYCODE_BACK; sleep 1
  adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 4; shot s6-landscape 1
  for i in $(seq 1 6); do adb shell input tap $((HH*9/10)) $((W/2)); sleep 0.5; done
  adb shell settings put system user_rotation 0; sleep 3
  for i in $(seq 1 40); do adb shell input tap $((W*9/10)) $((HH/2)); sleep 0.25; done; shot s7-end 1
  echo "app alive after stress: $(adb shell pidof $PKG)"
fi
# --- make an audiobook from the short sample ebook ---
relaunch; tap_desc "Search" && sleep 1 && adb shell input text "EPUB" && sleep 2 && adb shell input keyevent KEYCODE_BACK && sleep 1
tap_desc "The Quiet Night (EPUB)" partial && sleep 4 && {
  adb shell input tap $((W/2)) $((HH/2)); sleep 1
  tap_desc "More" && sleep 1 && tap_desc "Make audiobook…" && shot m1-make-dialog 2 && tap_desc "Start" && sleep 3 && shot m2-making 2
  sleep 50; shot m3-after 1
  echo "app alive after making audiobook: $(adb shell pidof $PKG)"
  adb shell cmd notification list > $O/notifications-make.txt 2>&1 || true
  ls_out=$(adb shell "run-as $PKG sh -c 'ls -R files/books 2>/dev/null | grep -E \"m4a|gen.json\" | head'"); echo "generated files: $ls_out"
}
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
