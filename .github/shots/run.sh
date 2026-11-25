#!/bin/bash
# Chụp màn hình giao diện trên máy ảo: mở ảnh mẫu qua bộ chọn ảnh, chụp Đơn giản, Chuyên sâu, sau khi làm nét, 3 nút.
set -x
OUT=shots; mkdir -p $OUT
adb shell settings put global hide_error_dialogs 1; sleep 60
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
adb push .github/shots/sample.jpg /sdcard/Pictures/sample.jpg
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/sample.jpg
sleep 3
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null; adb shell cat /sdcard/ui.xml; }
# máy ảo chậm hay bật hộp "System UI isn't responding": bấm Wait cho tắt
calm() { for k in 1 2 3; do x=$(dump | tr '>' '\n' | grep -m1 'text="Wait"' | grep -o '[0-9]*' | tail -4 | tr '\n' ' '); [ -z "$x" ] && return; set -- $x; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); sleep 2; done; }
shot() { calm; adb exec-out screencap -p > $OUT/$1.png; }
tap_match() { # $1 = mẫu grep trong thuộc tính
  calm
  b=$(dump | tr '>' '\n' | grep -m1 "$1" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | grep -o '[0-9]*' | tr '\n' ' ')
  set -- $b; [ -z "$1" ] && { echo "không thấy"; return 1; }
  adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))
}
adb shell am start -n vn.netanh.app/.MainActivity; sleep 10; shot 00_empty
tap_match 'text="Chọn ảnh"'; sleep 5; shot 01_picker
tap_match 'text="sample.jpg"' || tap_match 'content-desc="Photo' || { tap_match 'content-desc="Show roots"' && sleep 2 && tap_match 'text="Images"' && sleep 3 && tap_match 'text="Pictures"' && sleep 3 && tap_match 'text="sample.jpg"'; }
sleep 2; shot 01b_after_pick
sleep 15; shot 02_simple
tap_match 'text="Làm nét"'; sleep 3; shot 03_busy
for i in $(seq 1 30); do sleep 5; dump | grep -q 'Lưu vào Thư viện' && break; done; sleep 2; shot 04_done
tap_match 'text="Chuyên sâu"'; sleep 2; shot 05_pro
H=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${H%x*}; HH=${H#*x}
tap_match 'text="Chuyên sâu"'; sleep 1
adb shell input swipe $((W/2)) $((HH*44/100)) $((W/2)) $((HH*12/100)) 400; sleep 2; shot 06_pro_full
adb shell input swipe $((W/2)) $((HH*60/100)) $((W/2)) $((HH*20/100)) 300; sleep 2; shot 07_pro_scroll
tap_match 'text="Đơn giản"'; sleep 2; shot 08_simple_full
tap_match 'text="Ảnh thẻ"'; sleep 2; shot 09_id
adb shell cmd overlay enable com.android.internal.systemui.navbar.threebutton; sleep 4; shot 10_threebutton
adb shell input swipe $((W/2)) $((HH*30/100)) $((W/2)) $((HH*95/100)) 400; sleep 2; shot 11_peek
dump > $OUT/last_ui.xml
ls -la $OUT
