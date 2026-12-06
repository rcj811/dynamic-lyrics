#!/usr/bin/env bash
# 模擬器實測：分享 YouTube 網址播放 → 找歌詞 → 回桌面看懸浮窗 → 通知 / 鎖定畫面歌詞
set -x
PKG=com.rcj.dynamiclyrics
OUT=smoke
mkdir -p $OUT
note() { echo "### $*" | tee -a $OUT/steps.txt; }
alive() { echo "pid=$(adb shell pidof $PKG)" | tee -a $OUT/steps.txt; }
playing() { echo "播放狀態: $(adb shell dumpsys media_session | grep -A40 'dynamiclyrics' | grep -m1 -oE 'state=[A-Z_]+\([0-9]+\)')" | tee -a $OUT/steps.txt; }
shot() { adb exec-out screencap -p > $OUT/$1.png; }

adb install -r dynamic-lyrics.apk
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow || true
adb shell cmd notification allow_listener $PKG/$PKG.MediaListener || true
adb shell dumpsys deviceidle whitelist +$PKG || true
adb logcat -c

note "1 啟動"
adb shell am start -W -n $PKG/.MainActivity; sleep 6; shot 1-launch; alive
adb shell input keyevent KEYCODE_BACK; sleep 1   # 關掉歡迎視窗
shot 1b-empty

note "2 分享 YouTube 網址（Rick Astley）播放"
adb shell am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://youtu.be/dQw4w9WgXcQ" -n $PKG/.MainActivity
sleep 30; shot 2-lyrics; playing; alive
sleep 10; shot 2b-lyrics-later

note "3 回桌面：懸浮窗"
adb shell input keyevent KEYCODE_HOME
sleep 6; shot 3-overlay; alive
adb shell dumpsys window windows | grep -iE "dynamiclyrics|TYPE_APPLICATION_OVERLAY" | head -20 > $OUT/windows.txt

note "4 通知列歌詞"
adb shell dumpsys notification --noredact | grep -A25 "pkg=$PKG" > $OUT/notification.txt
grep -m5 -E "android.title=|android.text=" $OUT/notification.txt | tee -a $OUT/steps.txt
adb shell cmd statusbar expand-notifications; sleep 3; shot 4-shade
adb shell cmd statusbar collapse

note "5 鎖定畫面"
adb shell input keyevent KEYCODE_SLEEP; sleep 2
adb shell input keyevent KEYCODE_WAKEUP; sleep 4; shot 5-lockscreen
adb shell wm dismiss-keyguard; sleep 2

note "6 中文歌（周杰倫 晴天）"
adb shell am start -W -n $PKG/.MainActivity
adb shell am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://www.youtube.com/watch?v=DYptgVvkVLQ" -n $PKG/.MainActivity
sleep 30; shot 6-chinese; playing; alive

note "7 搜尋頁 / 設定頁"
adb shell input tap 540 2280; sleep 2; shot 7a-tab2
adb shell input tap 900 2280; sleep 2; shot 7b-settings

adb logcat -d > $OUT/logcat.txt
grep -E " DL  *:| DL:" $OUT/logcat.txt | head -100 > $OUT/lyrics-log.txt
grep -E "I DL|W DL" $OUT/logcat.txt | head -100 >> $OUT/lyrics-log.txt
{ grep -nE "FATAL EXCEPTION|AndroidRuntime|$PKG" $OUT/logcat.txt | grep -vE " D " | head -300; } > $OUT/important.txt
echo "閃退次數: $(grep -c 'FATAL EXCEPTION' $OUT/logcat.txt)" | tee -a $OUT/steps.txt
grep -E "Caused by|dynamiclyrics\.[A-Za-z]+\." $OUT/logcat.txt | head -40 > $OUT/causes.txt
exit 0
