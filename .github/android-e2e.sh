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
  sleep 3
done
adb shell input keyevent 4
sleep 2
adb shell screencap -p /sdcard/s10.png && adb pull /sdcard/s10.png out/s10.png
# ===== 针对性实测：主题三态 / 红点 / 删除确认 =====
adb logcat -c || true
runjs() {
  local b64
  b64=$(printf '%s' "$1" | base64 -w0)
  adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity --es jsb64 "$b64" >/dev/null
  sleep 3
}
# —— 尺寸探测：列表页 ↔ 对话页切换时视口/页面尺寸/导航高度（应保持不变；--app-nav-h 在列表页 > 0）——
runjs 'var d=window.__AICHAT_DEBUG__;d.home();setTimeout(function(){var r=getComputedStyle(document.documentElement);d.log("size-list",{iw:innerWidth,ih:innerHeight,vvh:Math.round(visualViewport.height),sw:document.documentElement.scrollWidth,scale:visualViewport.scale,ah:r.getPropertyValue("--app-height").trim(),bgh:r.getPropertyValue("--bg-height").trim(),navh:r.getPropertyValue("--app-nav-h").trim()})},600)'
sleep 1
runjs 'var d=window.__AICHAT_DEBUG__;d.open(d.getActive());setTimeout(function(){var r=getComputedStyle(document.documentElement);d.log("size-chat",{iw:innerWidth,ih:innerHeight,vvh:Math.round(visualViewport.height),sw:document.documentElement.scrollWidth,scale:visualViewport.scale,ah:r.getPropertyValue("--app-height").trim(),bgh:r.getPropertyValue("--bg-height").trim(),navh:r.getPropertyValue("--app-nav-h").trim()})},900)'
sleep 1
adb shell cmd uimode night no || true
sleep 2
runjs 'window.__AICHAT_DEBUG__.setTheme("light");window.__AICHAT_DEBUG__.log("theme-light",window.__AICHAT_DEBUG__.themeInfo())'
runjs 'window.__AICHAT_DEBUG__.setTheme("dark");window.__AICHAT_DEBUG__.log("theme-dark",window.__AICHAT_DEBUG__.themeInfo())'
runjs 'window.__AICHAT_DEBUG__.setTheme("auto");window.__AICHAT_DEBUG__.log("theme-auto-light",window.__AICHAT_DEBUG__.themeInfo())'
adb shell screencap -p /sdcard/e1.png && adb pull /sdcard/e1.png out/e1.png
adb shell cmd uimode night yes || true
sleep 4
runjs 'window.__AICHAT_DEBUG__.log("theme-auto-dark",window.__AICHAT_DEBUG__.themeInfo())'
adb shell screencap -p /sdcard/e2.png && adb pull /sdcard/e2.png out/e2.png
adb shell cmd uimode night no || true
sleep 4
# 红点：标记未读 → 列表页 → 点进去 → 是否清除
runjs 'window.__AICHAT_DEBUG__.markUnread();window.__AICHAT_DEBUG__.home();window.__AICHAT_DEBUG__.log("unread-marked",{id:window.__AICHAT_DEBUG__.getActive(),unread:window.__AICHAT_DEBUG__.isUnread()})'
adb shell screencap -p /sdcard/e3.png && adb pull /sdcard/e3.png out/e3.png
runjs 'var d=window.__AICHAT_DEBUG__;d.open(d.getActive());setTimeout(function(){d.log("unread-after-open",{unread:d.isUnread()})},1500)'
sleep 2
adb shell screencap -p /sdcard/e4.png && adb pull /sdcard/e4.png out/e4.png
# 删除确认：弹原生 confirm → 找按钮 → 点确定 → 数量应减少
runjs 'var d=window.__AICHAT_DEBUG__;d.log("before-del",{n:d.convCount()});d.del(d.getActive())'
sleep 2
adb shell screencap -p /sdcard/e5.png && adb pull /sdcard/e5.png out/e5.png
adb shell uiautomator dump /sdcard/d1.xml >/dev/null 2>&1 && adb pull /sdcard/d1.xml out/d1.xml || true
python3 - <<'PY' > out/tap.txt || true
import re,sys
try:
    x=open('out/d1.xml',encoding='utf-8',errors='replace').read()
except Exception:
    print('NOXML'); sys.exit()
print('HASMSG' if '确定删除这个对话吗' in x else 'NOMSG')
m=re.findall(r'text="(OK|确定)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
if m:
    t,x1,y1,x2,y2=m[0]
    print('TAP %d %d'%((int(x1)+int(x2))//2,(int(y1)+int(y2))//2))
else:
    print('NOBTN')
PY
TAPX=$(grep '^TAP' out/tap.txt | awk '{print $2}')
TAPY=$(grep '^TAP' out/tap.txt | awk '{print $3}')
if [ -n "$TAPX" ]; then adb shell input tap $TAPX $TAPY; fi
sleep 4
runjs 'var d=window.__AICHAT_DEBUG__;d.log("after-del",{n:d.convCount()})'
adb shell screencap -p /sdcard/e6.png && adb pull /sdcard/e6.png out/e6.png
# Markdown 渲染验收：代码块头部 / 公式 / mermaid / 图片
runjs 'window.__AICHAT_DEBUG__.demoMarkdown()'
sleep 25
runjs 'window.__AICHAT_DEBUG__.log("md-diag",window.__AICHAT_DEBUG__.mdDiag())'
sleep 2
adb shell screencap -p /sdcard/e8.png && adb pull /sdcard/e8.png out/e8.png
adb shell uiautomator dump /sdcard/u8.xml >/dev/null 2>&1 && adb pull /sdcard/u8.xml out/u8.xml || true
# 滚到底部：验证图片（圆角、气泡内、多图横排）
adb shell input swipe 540 1700 540 500 260
sleep 1
adb shell input swipe 540 1700 540 500 260
sleep 2
adb shell screencap -p /sdcard/e9.png && adb pull /sdcard/e9.png out/e9.png
# 启动页：杀掉进程重进，应该落在消息列表（不是上次打开的对话）
adb shell am force-stop com.hiweny.aichat
sleep 2
adb shell am start -n com.hiweny.aichat/com.hiweny.dswebapi.ShellActivity
sleep 14
runjs 'window.__AICHAT_DEBUG__.log("start-page",{listMode:document.body.classList.contains("list-mode"),active:window.__AICHAT_DEBUG__.getActive()})'
adb shell screencap -p /sdcard/e7.png && adb pull /sdcard/e7.png out/e7.png
adb logcat -d -s DSWebAPI:V | grep "E2E " > out/e2e.txt || true
echo "===== E2E ====="; cat out/e2e.txt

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
echo "===== logcat tail ====="; tail -30 out/log.txt || true
adb shell am force-stop com.hiweny.aichat || true
