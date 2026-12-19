package com.hiweny.dswebapi;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.Animation;
import android.view.animation.ScaleAnimation;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * AIChat 壳的主界面：底部三页（消息 / 控制面板 / 网页对话页）。
 *  - 消息页：内置的 AIChat 前端（assets/web），承担对话列表与聊天；
 *  - 控制面板：内置的 DeepSeek Web API 控制台（原 DSWebApi 控制台，一比一移植）；
 *  - 网页对话页：DeepSeek 官网 WebView（WebHost 全局唯一实例，同时供本地 API 驱动）。
 */
public class ShellActivity extends Activity {
    private static final int TAB_MSG = 0, TAB_CTRL = 1, TAB_WEB = 2;
    private static final int REQ_FILE = 1001;
    private static final int REQ_NOTIF = 1002;

    private Theme theme;
    private FrameLayout rootView;
    private FrameLayout pageHost, msgPanel;
    private View bottomNav;
    private WebView msgWeb;
    private ScrollView controlScroll;
    /** 控制面板的内容列（宽度按屏幕重算，旋转/分屏后要更新）。 */
    private LinearLayout controlCol;
    private LinearLayout webPanel;
    private int lastTop = -1, lastBottom = -1, lastIme = -1;
    private FrameLayout webContainer;
    private TextView webTip;
    private FrameLayout webLockOverlay;
    private View controlPanel;
    private int currentTab = TAB_MSG;

    private TextView tvService, tvWeb, tvLogin, tvCalls, tvCtx, tvLast, tvBase, tvKey, tvLog, tvLan;
    private Switch swStateless;
    private TextView hintStateless;
    /** 对话页是否正显示在前台（预切换据此避让，避免用户看着页面被刷新）。 */
    public static volatile boolean sWebVisible = false;
    public static boolean isWebVisible() { return sWebVisible; }
    private final NavItem[] navs = new NavItem[3];

    private int safeTop = 0, safeBottom = 0, navBarH = 0, navHStable = 0;
    private boolean assetsFallback = false;
    public static volatile boolean sForeground = false;
    private volatile boolean navHidden = false;
    /** 网页最后一次表达的「底部导航该不该显示」意图（切页/回前台先用它对齐，避免先闪一下再收回）。 */
    private volatile boolean webWantsNav = true;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long lastBack = 0;

    private ValueCallback<Uri[]> filePathCallback;

    private final Runnable statsTask = new Runnable() {
        @Override public void run() {
            if (currentTab == TAB_CTRL) refreshStats();
            handler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        theme = Theme.of(this);
        enableEdgeToEdge();
        buildUi();
        WebHost.setActivity(this);
        WebHost.setDark(theme.dark);
        WebHost.setFileChooser(this::onShowFileChooser);
        // 只有当前用的是「本机网页 API」才需要服务常驻；否则不启动（前端页面走 assets 虚拟域名，不依赖服务）
        if (Util.prefs(this).getBoolean("api_active", false)) ApiService.start(this);
        requestNotifPermission();
        if (Util.prefs(this).getBoolean("keep_screen", true)) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        handler.post(attachWebRunnable);
        handler.postDelayed(statsTask, 1500L);
        // DeepSeek 页面改为进入「网页」页时才创建（省流量与内存，也不会一启动就黑屏等待）
        // 等服务把 HTTP 起起来再加载前端（同源），避免一上来就连不上
        handler.postDelayed(() -> {
            ChatHost.setActivity(this);
            ChatHost.setDark(Theme.systemDark(this));   // 网页只吃「系统深浅」，自己再按 跟随系统/浅/深 解析
            ChatHost.ensure(this);
            handler.post(attachWebRunnable);
        }, 500);
        handleIntentExtras();
    }

    private final Runnable attachWebRunnable = new Runnable() {
        int tries = 0;
        @Override public void run() {
            if (ChatHost.get() != null && msgPanel != null && ChatHost.get().getParent() != msgPanel) {
                ChatHost.attachTo(msgPanel);
            }
            if (WebHost.get() != null) {
                if (currentTab == TAB_WEB) { WebHost.attachTo(webContainer); keepWebLockOnTop(); }
            } else if (tries++ < 20) {
                handler.postDelayed(this, 300L);
            }
        }
    };

    /* ================= 窗口 / 主题 ================= */

    @SuppressWarnings("deprecation")
    private void enableEdgeToEdge() {
        Window w = getWindow();
        View decor = w.getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        applyBarIcons();
    }

    @SuppressWarnings("deprecation")
    private void applyBarIcons() {
        View decor = getWindow().getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (!theme.dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        decor.setSystemUiVisibility(flags);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateControlColWidth();
        Theme t2 = Theme.of(this);
        if (t2.dark != theme.dark) {
            theme = t2;
            WebHost.setDark(theme.dark);
            ChatHost.setDark(Theme.systemDark(this));
            applyBarIcons();
            buildUi();
            handler.post(attachWebRunnable);
            applyDeepSeekInsets();
            handler.postDelayed(this::syncNavFromWeb, 180);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntentExtras();
    }

    /** 调试/自动化 extra（jsb64 / js / conv_id / send_text）只接受 adb shell 发起的调用，第三方 App 调不了。
     *  来源信息拿不到（部分 ROM / am start 路径下 uid 为 -1）时按来源未知处理、放行的是调试通道，别把 adb 测试挡死；
     *  只要能确认调用方是别的 App（uid>0 且不是 shell）就拒绝。 */
    private boolean fromShell() {
        String pkg = null;
        try { pkg = getLaunchedFromPackage(); } catch (Throwable ignored) { }
        boolean shellPkg = "com.android.shell".equals(pkg);
        try {
            int uid = getLaunchedFromUid();
            if (uid == 2000) return true;
            if (uid > 0) return shellPkg;
        } catch (Throwable ignored) { }
        return pkg == null || pkg.isEmpty() || shellPkg;
    }

    /** 支持从桌面快捷方式/intent 直接新建对话。 */
    private void handleIntentExtras() {
        Intent i = getIntent();
        if (i == null) return;
        if (i.getBooleanExtra("new_chat", false)) {
            i.removeExtra("new_chat");
            ChatHost.runJsWhenReady("(function(){try{window.__aichatNewChat&&window.__aichatNewChat()}catch(e){}})()");
        }
        if (i.getBooleanExtra("open_settings", false)) {
            i.removeExtra("open_settings");
            ChatHost.runJsWhenReady("(function(){try{window.__aichatOpenSettings&&window.__aichatOpenSettings()}catch(e){}})()");
        }
        final boolean dbg = fromShell();
        if (i.hasExtra("jsb64") || i.hasExtra("js") || i.hasExtra("conv_id") || i.hasExtra("send_text")) {
            try { Util.log("intent extra fromShell=" + dbg + " uid=" + getLaunchedFromUid() + " pkg=" + getLaunchedFromPackage()); } catch (Throwable ignored) { }
        }
        final String jsB64 = i.getStringExtra("jsb64");
        if (jsB64 != null) {
            i.removeExtra("jsb64");
            if (dbg && !jsB64.isEmpty()) {
                try {
                    byte[] raw = android.util.Base64.decode(jsB64, android.util.Base64.NO_WRAP);
                    ChatHost.runJsWhenReady(new String(raw, "UTF-8"));
                } catch (Throwable t) { Util.log("e2e js 解码失败: " + t.getMessage()); }
            } else if (!dbg) { Util.log("忽略非 shell 来源的 jsb64"); }
        }
        final String e2eJs = i.getStringExtra("js");
        if (e2eJs != null) {
            i.removeExtra("js");
            if (dbg && !e2eJs.isEmpty()) ChatHost.runJsWhenReady(e2eJs);
            else if (!dbg) Util.log("忽略非 shell 来源的 js");
        }
        final String convId = i.getStringExtra("conv_id");
        if (convId != null) {
            i.removeExtra("conv_id");
            if (dbg && !convId.isEmpty()) {
                switchTab(TAB_MSG);
                ChatHost.runJsWhenReady("(function(){try{window.__aichatOpenConv&&window.__aichatOpenConv(" + org.json.JSONObject.quote(convId) + ")}catch(e){}})()");
            }
        }
        final String sendText = i.getStringExtra("send_text");
        if (sendText != null) {
            i.removeExtra("send_text");
            if (dbg && !sendText.isEmpty()) {
                handler.postDelayed(() -> {
                    WebView w = ChatHost.get();
                    if (w != null) w.evaluateJavascript("(function(){try{window.__aichatSend&&window.__aichatSend(" + org.json.JSONObject.quote(sendText) + ")}catch(e){}})()", null);
                }, 1800);
            }
        }
        if (i.getBooleanExtra("focus_input", false)) {
            i.removeExtra("focus_input");
            handler.postDelayed(() -> {
                WebView w = ChatHost.get();
                if (w != null) {
                    w.requestFocus();
                    w.evaluateJavascript("(function(){try{var e=document.getElementById('chat-input');if(e){e.focus();e.click();}}catch(x){}})()", null);
                }
            }, 2200);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        sForeground = true;
        if (currentTab == TAB_WEB) { WebHost.attachTo(webContainer); keepWebLockOnTop(); }
        sWebVisible = (currentTab == TAB_WEB);
        refreshStats();
        pushMetricsToWeb();
        // 回到前台：前端把后台期间新增的消息补渲染出来（通知点进来才不会看到"空对话"）
        ChatHost.evalJs("(function(){try{window.__aichatResume&&window.__aichatResume()}catch(e){}})()");
        // 从网页/面板回来时导航可能被残留的隐藏状态盖住，这里兜底恢复
        if (currentTab != TAB_MSG) setNavHidden(false);
        else { setNavHidden(!webWantsNav); syncNavFromWeb(); }
    }

    @Override
    protected void onPause() {
        super.onPause();
        sWebVisible = false;
        sForeground = false;
        try { WebHost.persistCookies(true); } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        WebHost.setActivity(null);
        WebHost.setFileChooser(null);
        WebHost.detachFromParent();
        ChatHost.setActivity(null);
        ChatHost.detachFromParent();
    }

    @Override
    public void onBackPressed() {
        if (currentTab == TAB_WEB) { switchTab(TAB_MSG); return; }
        if (currentTab == TAB_CTRL) { switchTab(TAB_MSG); return; }
        // 消息页：先让网页处理（对话页 → 列表页）
        WebView w0 = msgWeb != null ? msgWeb : ChatHost.get();
        if (w0 != null) {
            w0.evaluateJavascript("(function(){try{return window.__aichatBack?window.__aichatBack():false}catch(e){return false}})()",
                    value -> {
                        boolean handled = value != null && value.contains("true");
                        if (!handled) exitOrToast();
                    });
            return;
        }
        exitOrToast();
    }

    private void exitOrToast() {
        long now = System.currentTimeMillis();
        if (now - lastBack < 2000) { moveTaskToBack(true); }
        else { lastBack = now; toast("再按一次返回键退到后台（服务继续运行）"); }
    }

    /* ================= UI 构建 ================= */

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private float dpf(float v) { return v * getResources().getDisplayMetrics().density; }

    private GradientDrawable roundedBg(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }
    private GradientDrawable strokeBg(int color, int stroke, int radiusDp) {
        GradientDrawable g = roundedBg(color, radiusDp);
        g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    private void buildUi() {
        // 根布局改成 FrameLayout：底部导航做成「浮层」叠在页面之上，
        // 显隐时不再改变 WebView 的宽高（以前是 LinearLayout 里的兄弟，导航隐藏会让 WebView 变高 → 整页/背景被缩放）
        rootView = new FrameLayout(this);
        rootView.setBackgroundColor(theme.bg());

        pageHost = new FrameLayout(this);

        // 0 · 消息（AIChat 前端）
        msgPanel = new FrameLayout(this);
        msgPanel.setBackgroundColor(theme.bg());
        ChatHost.setActivity(this);
        msgWeb = ChatHost.get();
        if (msgWeb != null) ChatHost.attachTo(msgPanel);
        else handler.post(attachWebRunnable);
        pageHost.addView(msgPanel, new FrameLayout.LayoutParams(-1, -1));

        // 1 · 控制面板（原 DSWebApi 控制台）
        controlPanel = buildControlPanel();
        controlPanel.setVisibility(View.GONE);
        pageHost.addView(controlPanel, new FrameLayout.LayoutParams(-1, -1));

        // 2 · 网页对话页（DeepSeek 官网）
        webPanel = new LinearLayout(this);
        webPanel.setOrientation(LinearLayout.VERTICAL);
        webPanel.setBackgroundColor(theme.bg());
        webPanel.setVisibility(View.GONE);
        webContainer = new FrameLayout(this);
        webTip = new TextView(this);
        webTip.setText("正在打开网页…");
        webTip.setTextSize(13f);
        webTip.setTextColor(theme.textSub());
        webTip.setGravity(Gravity.CENTER);
        webContainer.addView(webTip, new FrameLayout.LayoutParams(-1, -1));
        // 系统驱动网页时的锁定遮罩：页面变暗 + 线性锁图标，拦截用户点击/滑动
        webLockOverlay = new FrameLayout(this);
        webLockOverlay.setBackgroundColor(0x99000000);
        webLockOverlay.setClickable(true);
        webLockOverlay.setFocusable(true);
        webLockOverlay.setOnClickListener(v -> { });
        android.widget.ImageView lockIcon = new android.widget.ImageView(this);
        int lockRes = getResources().getIdentifier("ic_lock_line", "drawable", getPackageName());
        lockIcon.setImageResource(lockRes);
        int lockSz = Math.round(44 * getResources().getDisplayMetrics().density);
        FrameLayout.LayoutParams lpIcon = new FrameLayout.LayoutParams(lockSz, lockSz);
        lpIcon.gravity = Gravity.CENTER;
        webLockOverlay.addView(lockIcon, lpIcon);
        webLockOverlay.setVisibility(View.GONE);
        webContainer.addView(webLockOverlay, new FrameLayout.LayoutParams(-1, -1));
        webPanel.addView(webContainer, new LinearLayout.LayoutParams(-1, -1));
        pageHost.addView(webPanel, new FrameLayout.LayoutParams(-1, -1));

        rootView.addView(pageHost, new FrameLayout.LayoutParams(-1, -1));

        bottomNav = buildBottomNav();
        FrameLayout.LayoutParams navLp = new FrameLayout.LayoutParams(-1, -2);
        navLp.gravity = Gravity.BOTTOM;
        rootView.addView(bottomNav, navLp);
        // 重建 UI（主题切换等）时保持原来的隐藏状态，否则对话页里底部导航会「漏」出来
        if (navHidden) bottomNav.setVisibility(View.GONE);

        setContentView(rootView);
        applyWindowInsets();
        updateNavStyle();
        applyTabVisibility();
        applyPanelInsets();
        handler.post(() -> { measureNav(); applyPanelInsets(); pushMetricsToWeb(); });
    }

    /** 量一下底部导航的稳定高度（GONE 时量不到，保留上次量到的值）。 */
    private void measureNav() {
        if (bottomNav == null) return;
        int h = bottomNav.getHeight();
        if (h > 0) { navBarH = h; navHStable = h; }
    }

    /** 浮层导航当前占掉的底部高度（px）：隐藏或不可见时为 0。 */
    private int navOverlayPx() {
        if (navHidden || bottomNav == null || bottomNav.getVisibility() != View.VISIBLE) return 0;
        int h = bottomNav.getHeight();
        if (h <= 0) h = navHStable;
        return h;
    }

    /** 浮层导航会盖住页面底部：控制面板 / DeepSeek 网页页在这里补上底部内边距（消息页由网页的 --app-nav-h 处理）。 */
    private void applyPanelInsets() {
        int nb = navOverlayPx();
        if (webPanel != null && (webPanel.getPaddingTop() != safeTop || webPanel.getPaddingBottom() != nb)) {
            webPanel.setPadding(0, safeTop, 0, nb);
        }
        if (controlScroll != null) {
            controlScroll.setPadding(dp(14), safeTop + dp(12), dp(14), dp(16) + nb);
            controlScroll.setClipToPadding(false);
        }
    }

    /** 键盘抬升：只在消息页把根布局底边垫起来。切页时也要重算（insets 回调不会因为切页再触发）。 */
    private void applyImePadding() {
        if (rootView == null) return;
        int imePad = (currentTab == TAB_MSG) ? Math.max(0, lastIme) : 0;
        if (rootView.getPaddingBottom() != imePad) rootView.setPadding(0, 0, 0, imePad);
    }

    private void applyWindowInsets() {
        if (rootView == null) return;
        final int[] last = new int[2];
        // 上一次的 inset 值，重复分发时直接跳过，减少 WebView 重排
        lastTop = -1; lastBottom = -1; lastIme = -1;
        rootView.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom, ime = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                top = i.top; bottom = i.bottom;
                ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            if (top == lastTop && bottom == lastBottom && ime == lastIme) return insets;
            lastTop = top; lastBottom = bottom; lastIme = ime;
            safeTop = top; safeBottom = bottom;
            // 键盘：只在消息页让窗口上抬（DeepSeek 页 resize 会闪，交给页面自己滚）
            applyImePadding();
            applyPanelInsets();
            // 底部导航是浮层：它自己承担系统栏安全区；键盘弹起时不要再叠加（ime 已经含了系统栏）
            if (bottomNav != null) {
                int navBottom = ((currentTab == TAB_MSG) && ime > 0) ? 0 : bottom;
                bottomNav.setPadding(dp(8), 0, dp(8), navBottom);
            }
            if (msgPanel != null) msgPanel.setPadding(0, 0, 0, 0);
            handler.post(() -> {
                measureNav();
                applyPanelInsets();
                pushMetricsToWeb();
            });
            return insets;
        });
        rootView.requestApplyInsets();
    }

    /* ================= 底部导航 ================= */

    private static final class NavItem {
        LinearLayout col, pill;
        NavGlyph glyph;
        TextView label;
    }

    private View buildBottomNav() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(theme.headerBg());
        View divider = new View(this);
        divider.setBackgroundColor(theme.divider());
        wrap.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(8));

        String[] labels = new String[]{"消息", "面板", "网页"};
        for (int i = 0; i < 3; i++) {
            final int tab = i;
            NavItem it = new NavItem();
            it.col = new LinearLayout(this);
            it.col.setOrientation(LinearLayout.VERTICAL);
            it.col.setGravity(Gravity.CENTER_HORIZONTAL);
            it.pill = new LinearLayout(this);
            it.pill.setOrientation(LinearLayout.HORIZONTAL);
            it.pill.setGravity(Gravity.CENTER);
            it.pill.setPadding(dp(20), dp(3), dp(20), dp(3));
            GradientDrawable pg = roundedBg(theme.accent(), 14);
            pg.setAlpha(0);
            it.pill.setBackground(pg);
            it.glyph = new NavGlyph(this, i);
            it.pill.addView(it.glyph, new LinearLayout.LayoutParams(dp(22), dp(22)));
            it.label = new TextView(this);
            it.label.setText(labels[i]);
            it.label.setTextSize(10.5f);
            it.label.setGravity(Gravity.CENTER);
            it.label.setPadding(0, dp(2), 0, 0);
            it.col.addView(it.pill, new LinearLayout.LayoutParams(-2, -2));
            it.col.addView(it.label, new LinearLayout.LayoutParams(-2, -2));
            it.col.setOnClickListener(v -> {
                animateNavPill(it.pill);
                if (tab != currentTab) switchTab(tab);
                else if (tab == TAB_MSG) {
                    WebView w = ChatHost.get();
                    if (w != null) w.evaluateJavascript("(function(){try{window.__aichatHome&&window.__aichatHome()}catch(e){}})()", null);
                }
            });
            navs[i] = it;
            bar.addView(it.col, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        wrap.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        return wrap;
    }

    private void animateNavPill(LinearLayout pill) {
        ScaleAnimation a = new ScaleAnimation(0.7f, 1f, 0.7f, 1f, 1, 0.5f, 1, 0.5f);
        a.setDuration(200);
        pill.startAnimation(a);
    }

    private void applyTabVisibility() {
        if (msgPanel == null) return;
        msgPanel.setVisibility(currentTab == TAB_MSG ? View.VISIBLE : View.GONE);
        controlPanel.setVisibility(currentTab == TAB_CTRL ? View.VISIBLE : View.GONE);
        webPanel.setVisibility(currentTab == TAB_WEB ? View.VISIBLE : View.GONE);
    }

    private void switchTab(int tab) {
        currentTab = tab;
        applyTabVisibility();
        sWebVisible = (tab == TAB_WEB);
        if (tab == TAB_WEB) {
            WebHost.setActivity(this);
            WebHost.setFileChooser(this::onShowFileChooser);
            if (WebHost.get() == null) {
                WebHost.ensure(this, WebHost.loadBridgeJs(this));
                if (webTip != null) webTip.setVisibility(View.VISIBLE);
            }
            WebHost.attachTo(webContainer);
            keepWebLockOnTop();
            pollWebReady();
        }
        if (tab == TAB_CTRL) refreshStats();
        applyImePadding();
        applyDeepSeekInsets();
        updateNavStyle();
        // 离开消息页时把导航恢复显示，避免回来看到"没有导航"；回到消息页先用网页上次的意图对齐，再向网页确认
        if (tab != TAB_MSG) setNavHidden(false);
        else { setNavHidden(!webWantsNav); syncNavFromWeb(); }
        applyPanelInsets();
        pushMetricsToWeb();
    }

    /** 系统占用网页时上锁：变暗 + 线性锁图标并拦截触摸；解锁后恢复用户可操作。 */
    public void applyWebLock(final boolean locked) {
        if (webLockOverlay == null) return;
        runOnUiThread(() -> {
            try {
                if (locked) {
                    if (webContainer != null) webContainer.bringChildToFront(webLockOverlay);
                    webLockOverlay.setVisibility(View.VISIBLE);
                } else {
                    webLockOverlay.setVisibility(View.GONE);
                }
            } catch (Throwable ignored) {}
        });
    }

    /** WebView 重新挂进容器后，把锁定遮罩重新提到最上面并按当前锁状态显示。 */
    private void keepWebLockOnTop() {
        if (webContainer == null || webLockOverlay == null) return;
        webContainer.post(() -> {
            try {
                webContainer.bringChildToFront(webLockOverlay);
                applyWebLock(WebHost.isWebLocked());
            } catch (Throwable ignored) {}
        });
    }

    private int pollReadyTries = 0;
    private final Runnable pollWebReadyTask = new Runnable() {
        @Override public void run() {
            if (webTip == null) return;
            if (WebHost.isReady()) { webTip.setVisibility(View.GONE); return; }
            if (pollReadyTries++ >= 20) return;      // 最多轮询 20 次（12 秒），不要留永不停止的链
            handler.postDelayed(this, 600L);
        }
    };

    private void pollWebReady() {
        handler.removeCallbacks(pollWebReadyTask);
        pollReadyTries = 0;
        handler.post(pollWebReadyTask);
    }

    private void applyDeepSeekInsets() {
        if (webPanel == null) return;
        int nb = navOverlayPx();
        if (webPanel.getPaddingTop() != safeTop || webPanel.getPaddingBottom() != nb) {
            webPanel.setPadding(0, safeTop, 0, nb);
        }
    }

    private void updateNavStyle() {
        for (int i = 0; i < 3; i++) styleNav(navs[i], i == currentTab);
    }

    private void styleNav(NavItem it, boolean active) {
        if (it == null) return;
        if (it.pill.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) it.pill.getBackground()).setAlpha(active ? 40 : 0);
        }
        it.label.setTextColor(active ? theme.accent() : theme.textSub());
        it.label.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        it.glyph.setActive(active);
    }

    /* ================= 线性图标（自绘） ================= */

    private final class NavGlyph extends View {
        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean active;

        NavGlyph(android.content.Context c, int kind) {
            super(c);
            this.kind = kind;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(theme.textSub());
        }

        void setActive(boolean a) {
            if (active == a) return;
            active = a;
            p.setColor(a ? theme.accent() : theme.textSub());
            p.setStrokeWidth(dpf(a ? 1.9f : 1.6f));
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h);
            float cx = w / 2f, cy = h / 2f;
            p.setStrokeWidth(dpf(active ? 1.9f : 1.6f));
            p.setColor(active ? theme.accent() : theme.textSub());
            if (kind == 0) {
                // 对话气泡
                RectF r = new RectF(cx - s * 0.38f, cy - s * 0.33f, cx + s * 0.38f, cy + s * 0.22f);
                c.drawRoundRect(r, s * 0.16f, s * 0.16f, p);
                Path t = new Path();
                t.moveTo(cx - s * 0.12f, cy + s * 0.22f);
                t.lineTo(cx - s * 0.16f, cy + s * 0.38f);
                t.lineTo(cx + s * 0.04f, cy + s * 0.22f);
                c.drawPath(t, p);
                if (active) {
                    Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
                    f.setColor(theme.accent());
                    c.drawCircle(cx - s * 0.16f, cy - s * 0.055f, s * 0.045f, f);
                    c.drawCircle(cx, cy - s * 0.055f, s * 0.045f, f);
                    c.drawCircle(cx + s * 0.16f, cy - s * 0.055f, s * 0.045f, f);
                }
            } else if (kind == 1) {
                // 滑块（控制面板）
                c.drawLine(cx - s * 0.38f, cy - s * 0.20f, cx + s * 0.38f, cy - s * 0.20f, p);
                c.drawLine(cx - s * 0.38f, cy + s * 0.20f, cx + s * 0.38f, cy + s * 0.20f, p);
                Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
                f.setStyle(active ? Paint.Style.FILL : Paint.Style.FILL_AND_STROKE);
                f.setColor(theme.headerBg());
                f.setStrokeWidth(dpf(1.7f));
                f.setStrokeCap(Paint.Cap.ROUND);
                c.drawCircle(cx + s * 0.14f, cy - s * 0.20f, s * 0.11f, f);
                c.drawCircle(cx - s * 0.14f, cy + s * 0.20f, s * 0.11f, f);
                if (active) {
                    f.setColor(theme.accent());
                    c.drawCircle(cx + s * 0.14f, cy - s * 0.20f, s * 0.055f, f);
                    c.drawCircle(cx - s * 0.14f, cy + s * 0.20f, s * 0.055f, f);
                }
            } else {
                // 地球（网页）
                c.drawCircle(cx, cy, s * 0.36f, p);
                RectF clip = new RectF(cx - s * 0.36f, cy - s * 0.36f, cx + s * 0.36f, cy + s * 0.36f);
                c.save();
                c.clipRect(clip);
                c.drawLine(cx - s * 0.4f, cy, cx + s * 0.4f, cy, p);
                c.restore();
                RectF oval = new RectF(cx - s * 0.16f, cy - s * 0.36f, cx + s * 0.16f, cy + s * 0.36f);
                c.drawOval(oval, p);
            }
        }
    }

    /* ================= 与网页的桥（实现搬到 ChatHost，这里只保留壳侧接口） ================= */

    /** 网页里切换主题后，原生一起换色（auto=跟随系统，交给 forceDark 置空）。 */
    public void setThemeFromWeb(final String scheme) {
        Boolean fd = "dark".equals(scheme) ? Boolean.TRUE : ("light".equals(scheme) ? Boolean.FALSE : null);
        boolean same = (Theme.forceDark == null && fd == null) || (fd != null && fd.equals(Theme.forceDark));
        if (same) return;
        Theme.forceDark = fd;
        applyThemeToUi();
    }

    public void setDarkFromWeb(final boolean dark) {
        if (Theme.forceDark != null && Theme.forceDark == dark) return;
        Theme.forceDark = dark;
        applyThemeToUi();
    }

    private void applyThemeToUi() {
        runOnUiThread(() -> {
            final int scrollY = controlScroll != null ? controlScroll.getScrollY() : 0;
            theme = Theme.of(this);
            applyBarIcons();
            buildUi();
            if (controlScroll != null && scrollY > 0) {
                final ScrollView cs = controlScroll;
                cs.post(() -> { try { cs.scrollTo(0, scrollY); } catch (Throwable ignored) {} });
            }
            handler.post(attachWebRunnable);
            if (currentTab == TAB_WEB) WebHost.setDark(theme.dark);
            ChatHost.setDark(Theme.systemDark(this));   // 网页只吃「系统深浅」，自己再按 跟随系统/浅/深 解析
            handler.postDelayed(this::syncNavFromWeb, 180);
        });
    }

    private static final android.view.animation.Interpolator NAV_EASE =
            new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f);

    /**
     * 网页请求显示/隐藏底部导航（列表页=显示，对话页/HTML 预览/设置面板=隐藏）。
     * 只做 translationY 位移，不改 WebView 尺寸；状态一致时直接返回，不重复动画、不反复推 metrics（防止卡顿）。
     */
    public void setNavHidden(final boolean hide) {
        runOnUiThread(() -> {
            final View nav = bottomNav;
            if (navHidden == hide) {
                // 状态一致：把可能被动画打断/重建残留的视图状态修正回来（不播动画）
                if (!hide && nav != null && nav.getVisibility() != View.VISIBLE) {
                    nav.setVisibility(View.VISIBLE);
                    nav.setAlpha(1f);
                    nav.setTranslationY(0f);
                    applyPanelInsets();
                    handler.post(() -> { measureNav(); applyPanelInsets(); ChatHost.pushMetrics(); });
                } else if (hide && nav != null && nav.getVisibility() == View.VISIBLE) {
                    nav.animate().cancel();
                    nav.setTranslationY(0f);
                    nav.setVisibility(View.GONE);
                    applyPanelInsets();
                }
                return;
            }
            navHidden = hide;
            if (nav != null) {
                nav.animate().cancel();
                final int hgt = Math.max(nav.getHeight(), navHStable > 0 ? navHStable : dp(56));
                if (hide) {
                    if (nav.getVisibility() != View.VISIBLE) {
                        nav.setTranslationY(0f);
                        nav.setVisibility(View.GONE);
                    } else {
                        nav.animate()
                                .translationY(hgt)
                                .setDuration(220)
                                .setInterpolator(NAV_EASE)
                                .withEndAction(() -> {
                                    if (!navHidden) return;      // 期间又要求显示了
                                    nav.setVisibility(View.GONE);
                                    nav.setTranslationY(0f);
                                })
                                .start();
                    }
                } else {
                    final boolean wasGone = nav.getVisibility() != View.VISIBLE;
                    if (wasGone) {
                        nav.setTranslationY(hgt);        // 从屏幕外开始滑入
                        nav.setVisibility(View.VISIBLE);
                    }
                    if (wasGone || nav.getTranslationY() != 0f) {
                        nav.animate()
                                .translationY(0f)
                                .setDuration(240)
                                .setInterpolator(NAV_EASE)
                                .start();
                    }
                }
            }
            applyPanelInsets();
            handler.post(() -> { measureNav(); applyPanelInsets(); ChatHost.pushMetrics(); });
            ChatHost.pushMetrics();
        });
    }

    /** 网页通过 AIChatNative.setNavVisible 请求显隐：同时记下网页意图，切页/回前台时先用它对齐。 */
    public void setNavFromWeb(final boolean visible) {
        webWantsNav = visible;
        setNavHidden(!visible);
    }

    /** 让网页按当前页面状态（列表页/对话页/预览/设置面板）同步一次底部导航可见性。 */
    private void syncNavFromWeb() {
        try { ChatHost.evalJs("(function(){try{window.__aichatSyncNav&&window.__aichatSyncNav()}catch(e){}})()"); } catch (Throwable ignored) {}
    }

    /** 给网页用的安全区数值：必须换算成 CSS px（dp），否则在 2x/3x 屏上会被放大好几倍。 */
    public int[] webMetrics() {
        float dens = getResources().getDisplayMetrics().density;
        if (dens <= 0) dens = 1f;
        // 底部导航是浮层（不再占 WebView 的布局高度）：
        //   导航可见（列表页）→ --app-nav-h 给导航高度、--app-safe-bottom=0（#list-page 的 padding-bottom = nav-h）
        //   导航隐藏（对话页）→ --app-nav-h=0、--app-safe-bottom = 系统手势条高度（输入区下内边距）
        int sbDp = navHidden ? Math.round(safeBottom / dens) : 0;
        int navHdp = 0;
        if (!navHidden) {
            int h = Math.max(navBarH, navHStable);
            navHdp = Math.round(h / dens);
        }
        return new int[]{Math.round(safeTop / dens), sbDp, navHdp};
    }

    public void toastPublic(String s) { toast(s); }

    public boolean showFileChooser(ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params) {
        return onShowFileChooser(cb, params);
    }

    public void askNotifPermission() { requestNotifPermission(); }

    public void setKeepScreen(boolean on) {
        try {
            if (on) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Throwable ignored) {}
    }

    private void pushMetricsToWeb() { ChatHost.pushMetrics(); }

    /* ================= 控制面板（DSWebApi 原实现，来自下方拼接） ================= */

    /** 控制面板内容列宽：屏幕宽 - 两侧留白，最宽 760dp。 */
    private int controlColWidth() {
        int scrW = getResources().getDisplayMetrics().widthPixels - dp(28);
        return Math.min(scrW, dp(760));
    }

    /** 旋转 / 分屏后重算控制面板列宽（原来只在建面板时算一次，转屏后列宽停在旧屏的宽度）。 */
    private void updateControlColWidth() {
        try {
            if (controlCol == null) return;
            android.view.ViewGroup.LayoutParams lp = controlCol.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams) {
                int w = controlColWidth();
                if (lp.width != w) { lp.width = w; controlCol.setLayoutParams(lp); }
            }
        } catch (Throwable ignored) { }
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(strokeBg(theme.cardBg(), theme.divider(), 18));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(6));
        c.setLayoutParams(lp);
        return c;
    }

    private TextView cardTitle(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(13.5f);
        t.setTextColor(theme.accent());
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, 0, 0, dp(8));
        return t;
    }

    private TextView line(String label, String value) {
        TextView t = new TextView(this);
        t.setText(label + "：" + value);
        t.setTextSize(13.5f);
        t.setTextColor(theme.text());
        t.setPadding(0, dp(3), 0, dp(3));
        return t;
    }

    private View buildControlPanel() {
        controlScroll = new ScrollView(this);
        controlScroll.setBackgroundColor(theme.bg());
        controlScroll.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        controlCol = col;
        // 平板适配：内容最宽 760dp 并居中，避免一行拉得过长（旋转后由 updateControlColWidth 重算）
        FrameLayout wrap = new FrameLayout(this);
        controlScroll.addView(wrap, new LinearLayout.LayoutParams(-1, -2));
        wrap.addView(col, new FrameLayout.LayoutParams(controlColWidth(), -2, Gravity.CENTER_HORIZONTAL));

        // 标题
        TextView h = new TextView(this);
        h.setText("DeepSeek Web API");
        h.setTextSize(20f);
        h.setTextColor(theme.text());
        h.setTypeface(null, Typeface.BOLD);
        col.addView(h);
        TextView sub = new TextView(this);
        sub.setText("把 chat.deepseek.com 官网封装成本机 OpenAI 兼容接口");
        sub.setTextSize(12f);
        sub.setTextColor(theme.textSub());
        sub.setPadding(0, dp(2), 0, dp(6));
        col.addView(sub);

        // 状态
        LinearLayout st = card();
        st.addView(cardTitle("运行状态"));
        tvService = line("服务", "—"); st.addView(tvService);
        tvWeb = line("网页", "—"); st.addView(tvWeb);
        tvLogin = line("登录", "—"); st.addView(tvLogin);
        tvCalls = line("调用", "—"); st.addView(tvCalls);
        tvCtx = line("会话上下文", "—"); st.addView(tvCtx);
        tvLast = line("最近", "—"); st.addView(tvLast);
        col.addView(st);

        // 接口
        LinearLayout api = card();
        api.addView(cardTitle("接口信息"));
        tvBase = line("Base URL", "—"); api.addView(tvBase);
        tvKey = line("API Key", "—"); api.addView(tvKey);
        tvLan = line("局域网", "未开启"); api.addView(tvLan);
        api.addView(rowButtons(new String[][]{
                {"复制 Base URL", "copy_base"}, {"复制 API Key", "copy_key"}
        }));
        api.addView(rowButtons(new String[][]{{"复制局域网地址", "copy_lan"}}));
        col.addView(api);

        // 设置
        LinearLayout set = card();
        set.addView(cardTitle("设置"));
        set.addView(makeRow("端口", "port"));
        set.addView(makeRow("API Key", "apikey"));
        set.addView(makeRow("超时（秒）", "timeout"));
        set.addView(makeRowCycle("思考策略", "thinking_mode", new String[]{"auto", "on", "off"}, "跟随/强制开/强制关"));
        set.addView(makeRowCycle("搜索策略", "search_mode", new String[]{"auto", "on", "off"}, "DeepSeek 自带的联网搜索：默认开（服务端完成，优先于 AIChat 的联网）"));
        set.addView(makeSwitch("无状态模式（全量模式）", "开 = 全量模式：每轮在绑定的官网会话里发送完整历史＋摘要（单次约 4 万字上限，不依赖服务端记忆，不需要回填）；关 = 增量模式：同一条绑定官网会话只发新增量（依赖服务端上下文，带智能回填）。跟随当前 AI Chat 本机会话自动同步", "stateless"));
        set.addView(makeSwitch("自动新开对话", "上下文达阈值时自动新建对话，并尽力删除旧会话", "auto_newchat"));
        set.addView(makeRow("上下文上限（tokens）", "context_tokens"));
        set.addView(makeRow("单次输入上限（字符）", "max_prompt_chars"));
        TextView limitHint = new TextView(this);
        limitHint.setText("这是每次发给官网的整段提示词的上限：系统指令 + 工具定义 + 历史对话 + 本次问题 + 工具返回，全都算在内。"
                + "2026-11 起官网单次约 4 万字，默认 40000；超出部分会在本机按行抽样压缩后再发。"
                + "调大不会突破官网限额，只会更容易被拒；填 0 = 不限制（不推荐）。");
        limitHint.setTextSize(11f);
        limitHint.setTextColor(theme.textSub());
        limitHint.setPadding(0, 0, 0, dp(4));
        set.addView(limitHint);
        set.addView(makeRow("新对话阈值（%）", "newchat_threshold"));
        set.addView(makeSwitch("保持屏幕常亮", "提高后台存活率（可关）", "keep_screen"));
        set.addView(makeSwitch("悬浮球（快捷入口 / 助保活）", "屏幕上常驻小圆球，AI 回复时有动效；点击回到 App", "floating_ball"));
        set.addView(makeSwitch("允许局域网访问", "同 WiFi 下其它设备可调用本机接口；仅建议在可信网络开启", "lan_enabled"));
        set.addView(makeSwitch("空闲预切换账号", "请求结束后提前切到下一个账号，下次调用零等待（不看对话页时生效）", "pre_switch"));
        col.addView(set);

        // 操作
        LinearLayout act = card();
        act.addView(cardTitle("操作"));
        act.addView(rowButtons(new String[][]{
                {"启动服务", "start_svc"}, {"停止服务", "stop_svc"}
        }));
        act.addView(rowButtons(new String[][]{
                {"新建对话", "new_chat"}, {"重载网页", "reload"}
        }));
        act.addView(rowButtons(new String[][]{
                {"无障碍保活设置", "access"}, {"电池优化白名单", "battery"}
        }));
        act.addView(rowButtons(new String[][]{
                {"通知权限", "notif"}, {"清空调试日志", "clearlog"}
        }));
        col.addView(act);

        // 日志
        LinearLayout logCard = card();
        logCard.addView(cardTitle("运行日志"));
        tvLog = new TextView(this);
        tvLog.setTextSize(11.5f);
        tvLog.setTextColor(theme.textSub());
        tvLog.setLineSpacing(0, 1.15f);
        logCard.addView(tvLog);
        col.addView(logCard);

        return controlScroll;
    }

    private LinearLayout makeRow(final String name, final String key) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(13.5f);
        t.setTextColor(theme.text());
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(t);
        TextView v = new TextView(this);
        v.setText(String.valueOf(currentSetting(key)));
        v.setTextSize(13.5f);
        v.setTextColor(theme.accent());
        v.setTag(key);
        row.addView(v);
        row.setOnClickListener(x -> editSetting(name, key, (TextView) v));
        return row;
    }

    private LinearLayout makeRowCycle(final String name, final String key, final String[] values, final String hint) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        TextView t = new TextView(this);
        t.setText(name); t.setTextSize(13.5f); t.setTextColor(theme.text());
        col.addView(t);
        TextView h = new TextView(this);
        h.setText(hint); h.setTextSize(11f); h.setTextColor(theme.textSub());
        col.addView(h);
        row.addView(col);
        final TextView v = new TextView(this);
        v.setText(String.valueOf(currentSetting(key)));
        v.setTextSize(13.5f);
        v.setTextColor(theme.accent());
        row.addView(v);
        row.setOnClickListener(x -> {
            String cur = String.valueOf(currentSetting(key));
            int idx = 0;
            for (int i = 0; i < values.length; i++) if (values[i].equals(cur)) idx = i;
            String next = values[(idx + 1) % values.length];
            putSetting(key, next);
            v.setText(next);
            DeepSeekController.get().configure(
                    String.valueOf(currentSetting("thinking_mode")), String.valueOf(currentSetting("search_mode")));
            toast(name + " → " + next);
        });
        return row;
    }

    private View makeSwitch(final String name, String desc, final String key) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        TextView t = new TextView(this);
        t.setText(name); t.setTextSize(13.5f); t.setTextColor(theme.text());
        col.addView(t);
        TextView h = new TextView(this);
        h.setText(desc); h.setTextSize(11f); h.setTextColor(theme.textSub());
        col.addView(h);
        row.addView(col);
        Switch sw = new Switch(this);
        boolean defOn = "keep_screen".equals(key)
                || "auto_newchat".equals(key) || "pre_switch".equals(key);
        sw.setChecked(Util.prefs(this).getBoolean(key, defOn));
        sw.setOnCheckedChangeListener((b, checked) -> {
            Util.prefs(this).edit().putBoolean(key, checked).apply();
            if ("keep_screen".equals(key)) {
                if (checked) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            if ("start_svc".equals(key)) Util.prefs(this).edit().putBoolean("api_active", true).apply();
            if ("stop_svc".equals(key)) Util.prefs(this).edit().putBoolean("api_active", false).apply();
            if ("lan_enabled".equals(key)) {
                ApiService.restartHttp();
                toast(checked ? "局域网访问已开启，正在重启服务…" : "局域网访问已关闭，正在重启服务…");
                handler.postDelayed(() -> refreshStats(), 1200);
            }
            if ("floating_ball".equals(key)) {
                if (checked) {
                    if (!ApiService.canOverlay(ShellActivity.this)) {
                        Toast.makeText(ShellActivity.this, "请先授予「悬浮窗」权限，授权后重新打开本开关", Toast.LENGTH_LONG).show();
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception ignored) {}
                        sw.setChecked(false);   // 待授权后再开
                        return;
                    }
                    ApiService.start(ShellActivity.this);
                    ApiService svc = ApiService.instance();
                    if (svc != null) svc.showFloatingBall();
                } else {
                    ApiService svc = ApiService.instance();
                    if (svc != null) svc.hideFloatingBall();
                }
            }
        });
        if ("stateless".equals(key)) { swStateless = sw; hintStateless = h; }
        row.addView(sw);
        return row;
    }

    private LinearLayout rowButtons(String[][] items) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, 0);
        for (String[] it : items) {
            TextView b = new TextView(this);
            b.setText(it[0]);
            b.setTextSize(13f);
            b.setTextColor(theme.text());
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(10), dp(10), dp(10), dp(10));
            b.setBackground(strokeBg(theme.btnBg(), theme.btnStroke(), 12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            b.setLayoutParams(lp);
            final String action = it[1];
            b.setOnClickListener(v -> onAction(action));
            row.addView(b);
        }
        return row;
    }

    /* ================= 设置读写 ================= */

    private Object currentSetting(String key) {
        android.content.SharedPreferences sp = Util.prefs(this);
        switch (key) {
            case "port": return sp.getInt("port", 8787);
            case "apikey": return sp.getString("api_key", "sk-deepseek");
            case "timeout": return sp.getInt("timeout", 300);
            case "thinking_mode": return sp.getString("thinking_mode", "on");
            case "search_mode": return sp.getString("search_mode", "on");
            case "context_tokens": return sp.getInt("context_tokens", 1000000);
            case "newchat_threshold": return sp.getInt("newchat_threshold", 70);
            case "max_prompt_chars": return sp.getInt("max_prompt_chars", 38000);
        }
        return "";
    }

    private void putSetting(String key, String value) {
        android.content.SharedPreferences.Editor e = Util.prefs(this).edit();
        if ("port".equals(key)) { try { e.putInt("port", Integer.parseInt(value)); e.remove("port_active"); } catch (Exception ignored) {} }
        else if ("timeout".equals(key)) { try { e.putInt("timeout", Integer.parseInt(value)); } catch (Exception ignored) {} }
        else if ("context_tokens".equals(key)) { try { e.putInt("context_tokens", Integer.parseInt(value)); } catch (Exception ignored) {} }
        else if ("newchat_threshold".equals(key)) { try { e.putInt("newchat_threshold", Integer.parseInt(value)); } catch (Exception ignored) {} }
        else if ("max_prompt_chars".equals(key)) { try { e.putInt("max_prompt_chars", Math.max(0, Integer.parseInt(value))); } catch (Exception ignored) {} }
        else e.putString(key, value);
        e.apply();
    }

    private void editSetting(final String name, final String key, final TextView view) {
        final EditText et = new EditText(this);
        et.setText(String.valueOf(currentSetting(key)));
        et.setTextColor(theme.text());
        et.setInputType(("port".equals(key) || "timeout".equals(key) || "context_tokens".equals(key)
                || "newchat_threshold".equals(key) || "max_prompt_chars".equals(key))
                ? InputType.TYPE_CLASS_NUMBER : InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this).setTitle("修改 " + name).setView(et)
                .setPositiveButton("保存", (d, w) -> {
                    String v = et.getText().toString().trim();
                    putSetting(key, v);
                    view.setText(v);
                    if ("max_prompt_chars".equals(key)) {
                        toast("单次输入上限已设为 " + Util.prefs(this).getInt("max_prompt_chars", 38000) + " 字符，下次请求生效");
                    }
                    else if ("port".equals(key)) { toast("端口已修改，重启服务后生效"); }
                    else if ("apikey".equals(key)) { toast("API Key 已修改"); }
                    refreshStats();
                })
                .setNegativeButton("取消", null).show();
    }

    /* ================= 操作 ================= */

    private void onAction(String action) {
        switch (action) {
            case "copy_base": copy("http://127.0.0.1:" + currentSetting("port") + "/v1"); break;
            case "copy_key": copy(String.valueOf(currentSetting("apikey"))); break;
            case "start_svc":
                Util.prefs(this).edit().putBoolean("api_active", true).apply();
                try { WebHost.ensure(this, WebHost.loadBridgeJs(this)); } catch (Throwable ignored) {}
                ApiService.start(this);
                toast("正在启动服务…");
                handler.postDelayed(this::refreshStats, 800);
                break;
            case "stop_svc":
                Util.prefs(this).edit().putBoolean("api_active", false).apply();
                try { WebHost.persistCookies(true); } catch (Throwable ignored) {}
                ApiService.stop(this);
                toast("服务已停止");
                handler.postDelayed(this::refreshStats, 800);
                break;
            case "new_chat": doNewChat(); break;
            case "reload": WebHost.reload(); toast("正在重载网页…"); break;
            case "access": openAccessibility(); break;
            case "battery": requestBatteryWhitelist(); break;
            case "notif": requestNotifPermission(); break;
            case "clearlog": Util.clearLog(); refreshStats(); toast("日志已清空"); break;
            case "copy_lan": {
                String ip = Util.lanIp();
                if (ip.isEmpty()) toast("未获取到局域网 IP，请先连接 WiFi");
                else copy("http://" + ip + ":" + currentSetting("port") + "/v1");
                break;
            }
        }
    }

    private void doNewChat() {
        ApiService.resetContext();
        new Thread(() -> {
            ApiService.lockWeb();
            JSONObject r;
            try { r = DeepSeekController.get().newChat(); }
            finally { ApiService.unlockWeb(); }
            handler.post(() -> toast(r.optBoolean("ok") ? "已新建对话（上下文计数已重置）" : "新建对话失败（请在对话页手动操作）"));
        }).start();
    }

    private void copy(String s) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("ds", s));
        toast("已复制: " + s);
    }

    private void openAccessibility() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            toast("请开启「API 桥保活服务」以获得更强后台存活");
        } catch (Exception e) { toast("无法打开无障碍设置"); }
    }

    private void requestBatteryWhitelist() {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                }
            }
        } catch (Exception ignored) {}
    }

    private void requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        }
    }

    /* ================= 状态刷新 ================= */

    private void refreshStats() {
        if (tvService == null) return;
        tvService.setText(ApiService.serviceRunning ? ApiService.state() : "未运行（点击启动服务）");
        tvWeb.setText(WebHost.isReady() ? "已加载 chat.deepseek.com" : (WebHost.get() != null ? "加载中…" : "未初始化"));
        tvLogin.setText(ApiService.isLoggedInText());
        tvCalls.setText("总 " + ApiService.totalCallsText());
        tvCtx.setText(ApiService.contextInfoText());
        tvLast.setText(ApiService.lastCallText());
        tvBase.setText("http://127.0.0.1:" + currentSetting("port") + "/v1");
        tvKey.setText(String.valueOf(currentSetting("apikey")));
        if (tvLan != null) {
            boolean lan = Util.prefs(this).getBoolean("lan_enabled", false);
            String ip = Util.lanIp();
            tvLan.setText(lan ? (ip.isEmpty() ? "已开启（未获取到 IP）" : "http://" + ip + ":" + currentSetting("port") + "/v1")
                              : "未开启（仅本机可访问）");
        }
        if (tvLog != null) tvLog.setText(Util.logText());
        if (swStateless != null) {
            boolean statelessVal = Util.prefs(this).getBoolean("stateless", false);
            if (swStateless.isChecked() != statelessVal) swStateless.setChecked(statelessVal);
            swStateless.setEnabled(true);
            if (hintStateless != null) hintStateless.setText(statelessVal
                    ? "全量模式：每轮在绑定官网会话里发送完整历史＋摘要（单次约 4 万字上限，不依赖服务端记忆）"
                    : "增量模式：同一条绑定官网会话只发新增量（依赖服务端上下文，带智能回填）");
        }
    }

    /* ================= 文件选择 ================= */

    private boolean onShowFileChooser(ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params) {
        if (filePathCallback != null) { filePathCallback.onReceiveValue(null); }
        filePathCallback = cb;
        try {
            Intent intent = params.createIntent();
            startActivityForResult(intent, REQ_FILE);
            return true;
        } catch (Exception e) {
            filePathCallback = null;
            return false;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    List<Uri> list = new ArrayList<>();
                    for (int i = 0; i < n; i++) list.add(data.getClipData().getItemAt(i).getUri());
                    results = list.toArray(new Uri[0]);
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }


    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /** 小工具：让设置读写也能走 Util.prefs 的包装。 */
    private static class SharedPreferencesHelper {
        private final android.content.Context ctx;
        SharedPreferencesHelper(android.content.Context c) { this.ctx = c; }
    }
}
