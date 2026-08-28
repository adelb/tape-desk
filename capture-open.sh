#!/bin/bash
ADB=/c/Users/adelb/AppData/Local/Android/Sdk/platform-tools/adb.exe
S="$ADB -s emulator-5554"
OUT=/c/Users/adelb/ClaudeProject/Tape/shots
now=$(date +%s); target=1787924160; w=$((target-now)); [ $w -gt 0 ] && sleep $w
$S shell am start -n com.tape.desk/.MainActivity >/dev/null 2>&1; sleep 2; $S shell input tap 168 2850; sleep 2
$S shell input swipe 672 800 672 2000 300; sleep 3
$S exec-out screencap -p > $OUT/20-open-desk.png
$S shell input tap 672 1450; sleep 8
$S exec-out screencap -p > $OUT/21-open-symbol.png
$S shell input swipe 672 2300 672 900 400; sleep 2
$S exec-out screencap -p > $OUT/22-open-symbol-2.png
$S shell am start -n com.tape.desk/.MainActivity >/dev/null 2>&1; sleep 1
$S shell dumpsys notification --noredact 2>/dev/null | grep -E "tickerText|android.title=|android.text=" | head -12 > $OUT/notifications-936.txt
now=$(date +%s); target2=1787925120; w=$((target2-now)); [ $w -gt 0 ] && sleep $w
$S shell input tap 168 2850; sleep 2; $S shell input swipe 672 800 672 2000 300; sleep 3
$S exec-out screencap -p > $OUT/23-open-desk-952.png
$S shell input tap 672 1450; sleep 8
$S exec-out screencap -p > $OUT/24-open-symbol-952.png
$S shell input swipe 672 2300 672 900 400; sleep 2
$S exec-out screencap -p > $OUT/25-open-symbol-952-2.png
$S shell dumpsys notification --noredact 2>/dev/null | grep -E "android.title=|android.text=" | head -20 > $OUT/notifications-952.txt
$S logcat -d -s AndroidRuntime:E 2>/dev/null | grep -m1 -A10 FATAL > $OUT/crash-952.txt
echo done
