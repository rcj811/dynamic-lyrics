#!/usr/bin/env bash
# 線上更新實測：裝舊版（版本號 1）→ App 自己下載 GitHub 最新版並安裝
set -x
PKG=com.rcj.dynamiclyrics
OUT=smoke/update
mkdir -p $OUT
note() { echo "### $*" | tee -a $OUT/steps.txt; }
ver() { adb shell dumpsys package $PKG | grep -m1 -oE "versionCode=[0-9]+" | cut -d= -f2; }
installer() { adb shell dumpsys package $PKG | grep -m1 -oE "installerPackageName=[^ ]+"; }
shot() { adb exec-out screencap -p > $OUT/$1.png; }
EXPECT=$(cat expected-build.txt)

prep() {
  adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow
  adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow
  adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
}

wait_version() {  # 等版本變成最新，最多 $1 秒；期間遇到系統確認畫面就按「更新」
  for i in $(seq 1 $1); do
    v=$(ver)
    [ "$v" = "$EXPECT" ] && return 0
    if [ "$2" = "tap" ]; then
      adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
      xml=$(adb shell cat /sdcard/ui.xml 2>/dev/null)
      b=$(echo "$xml" | grep -oE 'text="(Update|更新|UPDATE)"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]' | head -1)
      if [ -n "$b" ]; then
        set -- $(echo "$b" | tr '[],' '   ') "$2"
        shot confirm-dialog
        adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
        echo "按下系統的更新按鈕" | tee -a $OUT/steps.txt
        set -- 999 tap
      fi
    fi
    sleep 1
  done
  return 1
}

note "A 模擬「點 APK 檔安裝」的舊版 → 第一次線上更新（系統會要求按一次更新）"
adb uninstall $PKG
adb push dynamic-lyrics-old.apk /data/local/tmp/old.apk
adb shell pm install -i com.google.android.packageinstaller /data/local/tmp/old.apk || adb install dynamic-lyrics-old.apk
prep
echo "安裝舊版：versionCode=$(ver) $(installer)" | tee -a $OUT/steps.txt
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 8; shot A1-dialog
if wait_version 150 tap; then [ -f $OUT/confirm-dialog.png ] && echo "（有跳出確認畫面並已按更新）" | tee -a $OUT/steps.txt; echo "A 成功：已更新到 $(ver) $(installer)" | tee -a $OUT/steps.txt; else echo "A 失敗：版本仍是 $(ver)" | tee -a $OUT/steps.txt; fi
adb logcat -d | grep -E "DL-Update|PackageInstaller" | head -60 > $OUT/A-log.txt

note "B 再更新一次（記錄是否還要按確認）"
adb shell pm install -r -d -i $PKG /data/local/tmp/old.apk
echo "降回舊版：versionCode=$(ver) $(installer)" | tee -a $OUT/steps.txt
prep
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity
sleep 5
rm -f $OUT/confirm-dialog.png
if wait_version 150 tap; then
  if [ -f $OUT/confirm-dialog.png ]; then echo "B 成功：更新到 $(ver)（這次有跳確認，已按）" | tee -a $OUT/steps.txt; else echo "B 成功：自動更新到 $(ver)，沒有跳確認" | tee -a $OUT/steps.txt; fi
else echo "B 失敗：版本仍是 $(ver)" | tee -a $OUT/steps.txt; shot B-stuck; fi
adb logcat -d | grep -E "DL-Update|PackageInstaller" | head -60 > $OUT/B-log.txt
sleep 6
adb shell dumpsys notification --noredact | grep -E "android.title=.*更新" | head -3 | tee -a $OUT/steps.txt
exit 0
