#!/usr/bin/env bash
# AIChat APK 真机（模拟器）冒烟：启动 → 截图 → 控件树 → 日志
set -x
mkdir -p out
adb wait-for-device
sleep 8
APK=$(ls AIChat-*.apk 2>/dev/null | head -1)
echo "APK=$APK"
adb install -r "$APK" || adb install -r --user 0 "$APK"
adb shell pm grant com.hiweny.aichat android.permission.POST_NOTIFICATIONS || true
adb shell settings put secure show_ime_with_hard_keyboard 1 || true
adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity
sleep 30
adb shell screencap -p /sdcard/s1.png && adb pull /sdcard/s1.png out/s1.png
adb shell dumpsys activity activities | grep -E "ResumedActivity|topResumedActivity" > out/activity.txt || true
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml out/ui.xml || true
adb logcat -d -s DSWebAPI:V AndroidRuntime:E chromium:E > out/log.txt || true
adb shell am force-stop com.hiweny.aichat || true
