package com.hiweny.dswebapi;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 全局唯一的 WebView 宿主（由前台服务持有），保证：
 *  - 与 Activity 生命周期解耦：Activity 关闭/进程后台化后仍持续运行，开机后自动恢复；
 *  - 会话唯一：Activity 打开时把这个同一个 WebView 挂进界面，登录态与 API 驱动共用一份。
 */
public final class WebHost {
    public static final String DS_URL = "https://chat.deepseek.com/";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    private static volatile WebView sWebView;
    private static volatile String sBridgeJs = "";
    private static volatile boolean sDark = false;
    private static volatile boolean sPageLoaded = false;
    /** 当前页面地址（onPageFinished / SPA pushState 都会更新），用于判断页面停在哪个官网会话上。 */
    private static volatile String sCurrentUrl = "";
    /** 每次 onPageFinished 自增，切换账号时用它确认「确实重新加载过」，而不是复用了旧页面。 */
    private static volatile long sLoadSeq = 0L;
    private static volatile Activity sActivity;
    private static volatile FileChooserHandler sFileChooser;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** 每 45 秒轻量探活一次，用于及时发现「被登出」并触发自愈（只读 DOM，不发网络请求）。 */
    private static final Runnable PROBE_TICK = new Runnable() {
        @Override public void run() {
            try {
                if (sWebView != null && sPageLoaded) DeepSeekController.get().probe();
                try { CookieManager.getInstance().flush(); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
            MAIN.postDelayed(this, 45000L);
        }
    };

    private WebHost() {}

    public interface FileChooserHandler {
        boolean onShow(ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params);
    }

    public static WebView get() { return sWebView; }
    public static boolean isReady() { return sWebView != null && sPageLoaded; }
    public static long loadSeq() { return sLoadSeq; }
    /** 当前页面地址（含 SPA 路由变化）。 */
    public static String currentUrl() { return sCurrentUrl; }
    /** 从当前页面 URL 解析官网会话 id（/a/chat/s/<sid>）；不在会话页时返回空串。 */
    public static String currentSessionId() {
        String u = sCurrentUrl;
        if (u == null || u.isEmpty()) return "";
        int i = u.indexOf("/a/chat/s/");
        if (i < 0) return "";
        String rest = u.substring(i + "/a/chat/s/".length());
        int e = rest.length();
        for (int k = 0; k < rest.length(); k++) {
            char c = rest.charAt(k);
            if (c == '/' || c == '?' || c == '#') { e = k; break; }
        }
        return rest.substring(0, e);
    }
    /** 兜底：整页重载到空白新对话首页。 */
    public static void gotoNewChatHome() { loadUrl(DS_URL); }
    public static void setActivity(Activity a) { sActivity = a; }

    /** DeepSeek 网页是否被系统占用锁定（系统调用网页自动化时锁住，避免和用户手动点击冲突）。 */
    private static volatile boolean sWebLocked = false;
    public static boolean isWebLocked() { return sWebLocked; }
    public static void setWebLocked(final boolean locked) {
        if (sWebLocked == locked) return;
        sWebLocked = locked;
        Util.log(locked ? "DeepSeek 网页已锁定（系统调用中）" : "DeepSeek 网页已解锁");
        runOnMain(() -> {
            try {
                Activity a = sActivity;
                if (a instanceof ShellActivity) ((ShellActivity) a).applyWebLock(locked);
            } catch (Throwable ignored) {}
        });
    }
    public static void setFileChooser(FileChooserHandler h) { sFileChooser = h; }

    public static void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else MAIN.post(r);
    }

    /** 确保 WebView 已创建并加载官网（幂等）。 */
    public static void ensure(final Context appCtx, final String bridgeJs) {
        if (bridgeJs != null && !bridgeJs.isEmpty()) sBridgeJs = bridgeJs;
        if (sWebView != null) return;
        runOnMain(() -> {
            if (sWebView != null) return;
            try {
                WebView wv = new WebView(appCtx.getApplicationContext());
                configure(wv);
                sWebView = wv;
                restoreCookies(appCtx);
                DeepSeekController.get().attach(wv, sBridgeJs, ApiService::onBridgeStatus);
                wv.loadUrl(DS_URL);
                MAIN.postDelayed(PROBE_TICK, 45000L);
                Util.log("WebView 已创建并加载 " + DS_URL);
            } catch (Throwable t) {
                Util.log("WebView 创建失败: " + t.getMessage());
            }
        });
    }

    /**
     * 把 CookieManager 里的登录态「落盘 + 补有效期」。
     * 官网下发的多是会话 Cookie（没有 Max-Age），WebView 进程一被回收就整份丢掉，
     * 表现为「杀掉后台再进来又要重新登录」。这里逐条重写为一年有效期并 flush。
     */
    private static volatile String sLastCookieWritten = "";
    private static volatile long sLastPersistAt = 0;

    public static void persistCookies() { persistCookies(false); }

    /**
     * 只负责「把 Cookie 落盘 + 备份」，绝不重写 Cookie。
     *
     * 旧实现会把 getCookie 拿到的每条 cookie 用 setCookie 再写回去加长有效期，这是掉登录的元凶：
     * getCookie 只返回 name=value、不带 Domain，写回去就变成 chat.deepseek.com 的 host-only cookie，
     * 会把服务端新下发的 .deepseek.com 域 token 遮蔽掉 —— 表现就是"上一秒还能用，下一秒就掉登录"。
     */
    public static void persistCookies(boolean force) {
        final WebView wv = sWebView;
        if (wv == null) return;
        long now = System.currentTimeMillis();
        if (!force && now - sLastPersistAt < 60000L) return;
        sLastPersistAt = now;
        try {
            final CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.flush();                       // 只落盘
            String all = cm.getCookie(DS_URL);
            if (all != null && !all.isEmpty() && !all.equals(sLastCookieWritten)) {
                sLastCookieWritten = all;
                try { Util.prefs(wv.getContext()).edit().putString("ds_cookie_backup", all).apply(); }
                catch (Throwable ignored) {}
                Util.log("Cookie 已备份（" + all.length() + " 字符）");
            }
        } catch (Throwable t) {
            Util.log("Cookie 持久化失败: " + t.getMessage());
        }
    }

    /** 仅当 Cookie 库完全是空的时候才从备份恢复（带上父域，避免变成 host-only）。 */
    private static void restoreCookies(android.content.Context ctx) {
        try {
            final CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            String cur = cm.getCookie(DS_URL);
            if (cur != null && !cur.isEmpty()) return;        // 已有登录态，绝不插手
            String all = Util.prefs(ctx).getString("ds_cookie_backup", "");
            if (all == null || all.isEmpty()) return;
            int n = 0;
            for (String part : all.split(";")) {
                String p = part.trim();
                if (p.isEmpty() || p.indexOf('=') <= 0) continue;
                cm.setCookie(DS_URL, p + "; Domain=.deepseek.com; Path=/; Secure; Max-Age=31536000");
                n++;
            }
            cm.flush();
            if (n > 0) Util.log("已从备份恢复登录 Cookie " + n + " 条");
        } catch (Throwable t) {
            Util.log("恢复 Cookie 失败: " + t.getMessage());
        }
    }

    private static volatile boolean sLoginChecked = false;

    /** 把 localStorage（DeepSeek 的 userToken 在这里）备份一份，用于极端情况下的登录态兜底。 */
    private static void backupLoginStorage() {
        final WebView wv = sWebView;
        if (wv == null) return;
        runOnMain(() -> {
            try {
                String js = "(function(){try{var o={};for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);"
                        + "if(!k)continue;var v=localStorage.getItem(k);if(v!=null&&v.length<=20000)o[k]=v;}"
                        + "return JSON.stringify(o)}catch(e){return ''}})()";
                wv.evaluateJavascript(js, value -> {
                    try {
                        String s2 = new org.json.JSONTokener(value == null ? "''" : value).nextValue().toString();
                        if (s2 != null && s2.length() > 20) {
                            Util.prefs(wv.getContext()).edit().putString("ds_login_storage", s2).apply();
                            if (s2.contains("userToken")) Util.log("登录态已备份（含 userToken）");
                        }
                    } catch (Throwable ignored) {}
                });
            } catch (Throwable ignored) {}
        });
    }

    /** 页面没有 userToken（登录态丢了）时，把备份里缺的键补回去，然后重载一次。 */
    private static void tryRestoreLogin() {
        final WebView wv = sWebView;
        if (wv == null) return;
        final String backup = Util.prefs(wv.getContext()).getString("ds_login_storage", "");
        if (backup == null || backup.isEmpty() || !backup.contains("userToken")) return;
        runOnMain(() -> {
            try {
                String check = "(function(){try{return !!(localStorage.getItem('userToken')||localStorage.getItem('user_token'))}catch(e){return true}})()";
                wv.evaluateJavascript(check, v -> {
                    boolean has = v != null && v.contains("true");
                    if (has) return;
                    try {
                        String js = "(function(){try{var o=JSON.parse(" + org.json.JSONObject.quote(backup) + ");var n=0;"
                                + "for(var k in o){if(!o.hasOwnProperty(k))continue;if(localStorage.getItem(k)==null){localStorage.setItem(k,o[k]);n++;}}"
                                + "return n}catch(e){return -1}})()";
                        wv.evaluateJavascript(js, n -> {
                            Util.log("回填登录态 localStorage: " + n);
                            boolean changed = n != null && !n.equals("-1") && !n.equals("0") && !n.equals("\"0\"");
                            if (changed) wv.postDelayed(() -> { try { wv.reload(); } catch (Throwable ignored) {} }, 400);
                        });
                    } catch (Throwable ignored) {}
                });
            } catch (Throwable ignored) {}
        });
    }

    /** 把官网主题切成跟随系统（DeepSeek 用 localStorage + body.dark / body.light 表达主题）。 */
    public static void applyTheme() {
        final WebView wv = sWebView;
        if (wv == null) return;
        final boolean d = sDark;
        final String js = "(function(){try{var d=" + (d ? "true" : "false") + ";"
                + "try{localStorage.setItem('__appKit_@deepseek/chat_themePreference',"
                + "JSON.stringify({value:d?'dark':'light',__version:'0'}))}catch(e){}"
                + "try{document.documentElement.setAttribute('data-theme',d?'dark':'light');"
                + "document.documentElement.style.colorScheme=d?'dark':'light';}catch(e){}"
                + "try{if(document.body){var c=(document.body.className||'').replace(/\\b(dark|light)\\b/g,'').trim();"
                + "document.body.className=(c?c+' ':'')+(d?'dark':'light');}}catch(e){}"
                + "try{var rt=document.getElementById('root');if(rt)rt.setAttribute('data-theme',d?'dark':'light');}catch(e){}"
                + "}catch(e){}})();";
        runOnMain(() -> { try { wv.evaluateJavascript(js, null); } catch (Throwable ignored) {} });
    }

    public static void setDark(boolean dark) {
        sDark = dark;
        final WebView wv = sWebView;
        if (wv == null) return;
        runOnMain(() -> {
            try {
                WebSettings s = wv.getSettings();
                if (Build.VERSION.SDK_INT >= 33) s.setAlgorithmicDarkeningAllowed(dark);
                else if (Build.VERSION.SDK_INT >= 29) s.setForceDark(dark ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
            } catch (Throwable ignored) {}
            DeepSeekController.get().setTheme(dark);
            applyTheme();
        });
    }

    /** 把 WebView 挂进某个容器（Activity 打开时）。 */
    public static void attachTo(ViewGroup parent) {
        final WebView wv = sWebView;
        if (wv == null || parent == null) return;
        runOnMain(() -> {
            try {
                ViewGroup old = (ViewGroup) wv.getParent();
                if (old != null && old != parent) old.removeView(wv);
                if (wv.getParent() == null) parent.addView(wv, new ViewGroup.LayoutParams(-1, -1));
            } catch (Throwable t) { Util.log("挂载 WebView 失败: " + t.getMessage()); }
        });
    }

    /** 从容器摘下（Activity 关闭时），但保留实例继续后台运行。 */
    public static void detachFromParent() {
        final WebView wv = sWebView;
        if (wv == null) return;
        runOnMain(() -> {
            try {
                ViewGroup p = (ViewGroup) wv.getParent();
                if (p != null) p.removeView(wv);
            } catch (Throwable ignored) {}
        });
    }

    public static void reload() {
        final WebView wv = sWebView;
        if (wv != null) runOnMain(() -> { try { wv.reload(); } catch (Throwable ignored) {} });
    }

    /** 加载指定地址（切换账号时用）：先把页面就绪标记复位，避免旧页面的就绪状态被误判。 */
    public static void loadUrl(final String url) {
        final WebView wv = sWebView;
        if (wv == null) return;
        runOnMain(() -> {
            sPageLoaded = false;
            try {
                wv.loadUrl(url);
                Util.log("页面重新加载: " + url);
            } catch (Throwable t) {
                Util.log("loadUrl 失败: " + t.getMessage());
            }
        });
    }

    public static void injectBridge() { DeepSeekController.get().injectBridge(); }

    /** 彻底销毁（仅在用户主动停止服务时调用）。 */
    public static void destroy() {
        final WebView wv = sWebView;
        sWebView = null;
        sPageLoaded = false;
        sCurrentUrl = "";
        if (wv == null) return;
        runOnMain(() -> {
            try {
                ViewGroup p = (ViewGroup) wv.getParent();
                if (p != null) p.removeView(wv);
                wv.stopLoading();
                wv.destroy();
                Util.log("WebView 已销毁");
            } catch (Throwable ignored) {}
        });
    }

    /**
     * DeepSeek 页面里点到外部网站：留在 WebView 会跳走且回不来（还会影响本机 API 抓取），
     * 所以只放行 deepseek.com 自己的域名，其它链接一律用系统浏览器打开。
     */
    static boolean handleNav(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            android.net.Uri u = android.net.Uri.parse(url);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return !("about".equals(scheme) || "javascript".equals(scheme) || "data".equals(scheme));
            }
            if (host.equals("deepseek.com") || host.endsWith(".deepseek.com")) return false;   // 自己的页面：留在 WebView
            openExternal(url);
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    private static void openExternal(String url) {
        try {
            Activity a = sActivity;
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            if (a != null) a.startActivity(i);
            else if (sActivity == null) {
                // 没有 Activity 时用应用上下文
                try {
                    android.content.Context c = sWebView != null ? sWebView.getContext().getApplicationContext() : null;
                    if (c != null) c.startActivity(i);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    /* ================= 内部 ================= */

    private static void configure(WebView wv) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            }
        } catch (Throwable ignored) {}
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setTextZoom(100);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUserAgentString(DESKTOP_UA);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setAllowFileAccess(true);
        applyDark(wv);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);
        wv.setBackgroundColor(sDark ? 0xFF0E1116 : 0xFFFFFFFF);
        wv.addJavascriptInterface(new JsBridge(), "DSB");
        wv.setWebViewClient(new WebViewClient() {
            @Override public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                try { if (url != null) sCurrentUrl = url; } catch (Throwable ignored) {}
            }
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                Util.log("页面加载完成: " + url);
                try { if (url != null) sCurrentUrl = url; } catch (Throwable ignored) {}
                sPageLoaded = true;
                sLoadSeq++;
                DeepSeekController.get().injectBridge();
                MAIN.postDelayed(() -> DeepSeekController.get().probe(), 350L);
                MAIN.postDelayed(WebHost::persistCookies, 2500L);
                MAIN.postDelayed(WebHost::backupLoginStorage, 3500L);
                if (!sLoginChecked) { sLoginChecked = true; MAIN.postDelayed(WebHost::tryRestoreLogin, 4000L); }
                MAIN.postDelayed(WebHost::applyTheme, 600L);
                MAIN.postDelayed(WebHost::applyTheme, 1800L);   // React 渲染完可能覆盖 class，补一次
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return handleNav(req.getUrl() == null ? "" : req.getUrl().toString());
            }

            @SuppressWarnings("deprecation")
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleNav(url);
            }
        });
        wv.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                try {
                    WebView temp = new WebView(view.getContext());
                    temp.setWebViewClient(new WebViewClient() {
                        @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { openExternal(url); return true; }
                        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                            openExternal(r.getUrl() == null ? "" : r.getUrl().toString());
                            return true;
                        }
                    });
                    WebView.WebViewTransport tr = (WebView.WebViewTransport) resultMsg.obj;
                    tr.setWebView(temp);
                    resultMsg.sendToTarget();
                    return true;
                } catch (Throwable t) { return false; }
            }
            @Override public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> cb, FileChooserParams params) {
                FileChooserHandler h = sFileChooser;
                if (h != null) { try { return h.onShow(cb, params); } catch (Throwable ignored) {} }
                try { cb.onReceiveValue(null); } catch (Throwable ignored) {}
                return false;
            }
            @Override public boolean onConsoleMessage(ConsoleMessage m) {
                if (m != null && m.message() != null && m.message().contains("DSWB")) Util.log("JS: " + m.message());
                return true;
            }
        });
    }

    private static void applyDark(WebView wv) {
        try {
            WebSettings s = wv.getSettings();
            if (Build.VERSION.SDK_INT >= 33) s.setAlgorithmicDarkeningAllowed(sDark);
            else if (Build.VERSION.SDK_INT >= 29) s.setForceDark(sDark ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
        } catch (Throwable ignored) {}
    }

    public static String loadBridgeJs(Context ctx) {
        try (InputStream in = ctx.getAssets().open("bridge.js");
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        } catch (Exception e) {
            Util.log("加载 bridge.js 失败: " + e.getMessage());
            return "";
        }
    }

    private static class JsBridge {
        @android.webkit.JavascriptInterface
        public void onEvent(String json) { DeepSeekController.get().onJsEvent(json); }
    }
}
