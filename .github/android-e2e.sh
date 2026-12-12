#!/usr/bin/env bash
# AIChat APK 真机（模拟器）冒烟：启动 → 三页截图 → 控件树 → 日志
set -x
mkdir -p out
adb wait-for-device
sleep 8
APK=$(ls AIChat-*.apk 2>/dev/null | head -1)
echo "APK=$APK"
adb install -r "$APK" || adb install -r --user 0 "$APK"
adb shell pm grant com.hiweny.aichat android.permission.POST_NOTIFICATIONS || true
adb shell dumpsys window displays | grep -E "init=|cur=" > out/screen.txt || true
adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity
sleep 35
adb shell screencap -p /sdcard/s1.png && adb pull /sdcard/s1.png out/s1.png
adb shell uiautomator dump /sdcard/u1.xml >/dev/null 2>&1 && adb pull /sdcard/u1.xml out/u1.xml || true
adb shell dumpsys activity activities | grep -E "ResumedActivity" > out/activity.txt || true
# 底部导航：面板（中）
W=$(adb shell wm size | sed -E 's/.* ([0-9]+)x([0-9]+).*/\1/')
H=$(adb shell wm size | sed -E 's/.* ([0-9]+)x([0-9]+).*/\2/')
echo "SIZE=$W x $H" >> out/screen.txt
Y=$((H-210)); X1=$((W/6)); X2=$((W/2)); X3=$((W*5/6))
adb shell input tap $X2 $Y
sleep 4
adb shell screencap -p /sdcard/s2.png && adb pull /sdcard/s2.png out/s2.png
adb shell uiautomator dump /sdcard/u2.xml >/dev/null 2>&1 && adb pull /sdcard/u2.xml out/u2.xml || true
# 网页对话页（右）
adb shell input tap $X3 $Y
sleep 12
adb shell screencap -p /sdcard/s3.png && adb pull /sdcard/s3.png out/s3.png
# 回到消息页（左）
adb shell input tap $X1 $Y
sleep 3
adb shell screencap -p /sdcard/s4.png && adb pull /sdcard/s4.png out/s4.png
# 新建对话（列表页右上角 +）→ 验证进入全屏对话页时导航隐藏
adb shell input tap $X1 $Y
sleep 2
adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity --ez new_chat true
sleep 7
adb shell screencap -p /sdcard/s5.png && adb pull /sdcard/s5.png out/s5.png
# 聚焦输入框：看键盘弹起时输入区是否顺畅上浮
adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity --ez focus_input true
sleep 3
for YY in $((H-250)) $((H-300)) $((H-350)) $((H-400)) $((H-450)); do
  adb shell input tap 540 $YY
  sleep 2
  SHOWN=$(adb shell dumpsys input_method | grep -o 'mInputShown=[a-z]*' | head -1)
  echo "tap $YY -> $SHOWN" >> out/ime.txt
  case "$SHOWN" in *true*) break;; esac
done
adb shell dumpsys input_method | grep -E "mInputShown|mIsInputViewShown" >> out/ime.txt || true
adb shell screencap -p /sdcard/s6.png && adb pull /sdcard/s6.png out/s6.png
adb shell input keyevent 4
sleep 2
# 打开设置面板（验证全屏布局）
adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity --ez open_settings true
sleep 5
adb shell screencap -p /sdcard/s7.png && adb pull /sdcard/s7.png out/s7.png
# 先关掉设置面板，再连开 6 个对话，验证列表在多条时的布局与滚动
adb shell input keyevent 4
sleep 2
for i in 1 2 3 4 5 6; do
  adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity --ez new_chat true
  sleep 1
  adb shell input keyevent 4
  sleep 1
done
sleep 2
adb shell screencap -p /sdcard/s10.png && adb pull /sdcard/s10.png out/s10.png
# 深色模式：切换系统深色后重启，验证 AIChat 页面/导航/控制面板
adb shell cmd uimode night yes || true
adb shell am force-stop com.hiweny.aichat
sleep 2
adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity
sleep 14
adb shell screencap -p /sdcard/s8.png && adb pull /sdcard/s8.png out/s8.png
adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity --ez open_settings true
sleep 5
adb shell screencap -p /sdcard/s9.png && adb pull /sdcard/s9.png out/s9.png
adb shell cmd uimode night no || true
adb logcat -d -s DSWebAPI:V AndroidRuntime:E chromium:E > out/log.txt || true
adb shell am force-stop com.hiweny.aichat || true
