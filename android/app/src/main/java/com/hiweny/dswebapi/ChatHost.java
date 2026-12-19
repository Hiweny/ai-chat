package com.hiweny.dswebapi;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceResponse;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * AIChat 前端的全局唯一 WebView（由前台服务持有）。
 * 与 Activity 生命周期解耦：退到后台后页面仍然活着，主动消息 / 定时 tick 照常运行，
 * 回到前台时直接把同一个 WebView 挂回界面，不重新加载、不丢状态。
 */
public final class ChatHost {
    private static volatile WebView sWeb;
    private static volatile Activity sActivity;
    private static volatile boolean sLoaded = false;
    private static volatile boolean sAssetsFallback = false;
    private static volatile int sRetry = 0;
    private static volatile boolean sDark = false;
    private static volatile Context sAppCtx;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ChatHost() {}

    public static WebView get() { return sWeb; }
    public static boolean isReady() { return sWeb != null && sLoaded; }
    public static void setActivity(Activity a) { sActivity = a; }

    /** 前端页面地址：虚拟 https 域名，资源由 shouldInterceptRequest 从 assets 直接返回。
     *  这样页面完全不依赖本地 HTTP 服务，服务可以按需启停。 */
    public static final String APP_HOST = "aichat.local";

    public static String localUrl(Context ctx) {
        return "https://" + APP_HOST + "/index.html";
    }

    private static final java.util.Map<String, String> MIME = new java.util.HashMap<>();
    static {
        MIME.put("html", "text/html");
        MIME.put("css", "text/css");
        MIME.put("js", "application/javascript");
        MIME.put("mjs", "application/javascript");
        MIME.put("json", "application/json");
        MIME.put("png", "image/png");
        MIME.put("jpg", "image/jpeg");
        MIME.put("jpeg", "image/jpeg");
        MIME.put("webp", "image/webp");
        MIME.put("svg", "image/svg+xml");
        MIME.put("ico", "image/x-icon");
        MIME.put("woff", "font/woff");
        MIME.put("woff2", "font/woff2");
    }

    private static WebResourceResponse serveAsset(String path) {
        String rel = (path == null || path.isEmpty() || "/".equals(path)) ? "/index.html" : path;
        if (rel.contains("..")) return null;
        String asset = "web" + rel;
        try {
            java.io.InputStream in = sAppCtx.getAssets().open(asset);
            String ext = rel.substring(rel.lastIndexOf('.') + 1).toLowerCase();
            String mime = MIME.containsKey(ext) ? MIME.get(ext) : "application/octet-stream";
            WebResourceResponse r = new WebResourceResponse(mime, "utf-8", in);
            java.util.Map<String, String> h = new java.util.HashMap<>();
            h.put("Cache-Control", "no-cache, no-store, must-revalidate");
            r.setResponseHeaders(h);
            return r;
        } catch (Throwable t) {
            return null;      // 找不到资源就交给 WebView 报错/按需回退，别用 index.html 冒充（会掩盖缺失、还会让 iframe 套娃出整个 App）
        }
    }

    public static void reload(Context ctx) {
        final WebView w = sWeb;
        if (w == null) return;
        sAssetsFallback = false;
        runOnMain(() -> { try { w.loadUrl(localUrl(ctx)); } catch (Throwable ignored) {} });
    }

    /** 创建并加载前端（幂等）。 */
    public static void ensure(final Context appCtx) {
        if (sWeb != null) return;
        sAppCtx = appCtx.getApplicationContext();
        runOnMain(() -> {
            if (sWeb != null) return;
            try {
                WebView wv = new WebView(appCtx.getApplicationContext());
                WebSettings s = wv.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setDatabaseEnabled(true);
                s.setUseWideViewPort(false);
                s.setLoadWithOverviewMode(false);
                s.setSupportZoom(false);
                s.setBuiltInZoomControls(false);
                s.setDisplayZoomControls(false);
                s.setTextZoom(100);
                s.setMediaPlaybackRequiresUserGesture(false);
                s.setCacheMode(WebSettings.LOAD_DEFAULT);
                try { s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW); } catch (Throwable ignored) {}
                // 只保留 file:// 回退页读自己 assets 的能力；跨源（Universal）不放开——主页面走 https://aichat.local，用不到它
                try { s.setAllowFileAccessFromFileURLs(true); s.setAllowUniversalAccessFromFileURLs(false); } catch (Throwable ignored) {}
                if (Build.VERSION.SDK_INT >= 29) {
                    try { s.setForceDark(WebSettings.FORCE_DARK_OFF); } catch (Throwable ignored) {}
                }
                // 只在调试构建里开 WebView 调试（release 包不开，避免被 adb / 其它客户端连进来）
                try {
                    if ((appCtx.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                        WebView.setWebContentsDebuggingEnabled(true);
                    }
                } catch (Throwable ignored) {}
                int bg = Theme.of(appCtx).dark ? 0xFF101216 : 0xFFF4F6FB;
                wv.setBackgroundColor(bg);
                wv.setOverScrollMode(View.OVER_SCROLL_NEVER);
                wv.addJavascriptInterface(new Bridge(), "AIChatNative");
                wv.setWebViewClient(new WebViewClient() {
                    @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                        try {
                            if (req != null && req.getUrl() != null && APP_HOST.equals(req.getUrl().getHost())) {
                                String path = req.getUrl().getPath();
                                // 子框架（HTML 预览 iframe）禁止加载 AIChat 自己的页面：防止预览页跳回宿主地址后「套娃」渲染出整个 App
                                // 只有静态资源（js/css/vendor/图片字体）放行；页面本身（.html、/、无扩展名路径）一律 403
                                String lp = path == null ? "" : path.toLowerCase();
                                boolean staticAsset = lp.startsWith("/js/") || lp.startsWith("/css/") || lp.startsWith("/vendor/")
                                        || lp.endsWith(".js") || lp.endsWith(".css") || lp.endsWith(".woff2") || lp.endsWith(".woff")
                                        || lp.endsWith(".png") || lp.endsWith(".jpg") || lp.endsWith(".svg") || lp.endsWith(".ico");
                                if (!req.isForMainFrame() && !staticAsset) {
                                    return new WebResourceResponse("text/plain", "utf-8", 403, "Forbidden",
                                            java.util.Collections.<String, String>emptyMap(),
                                            new java.io.ByteArrayInputStream(new byte[0]));
                                }
                                WebResourceResponse r = serveAsset(path);
                                if (r != null) return r;
                            }
                        } catch (Throwable ignored) {}
                        return null;
                    }
                    @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return handleUrl(url); }
                    @Override public void onPageFinished(WebView v, String url) {
                        sLoaded = true;
                        MAIN.postDelayed(ChatHost::markReady, 600);   // 兜底：即使 JS 没回传也放行
                        MAIN.postDelayed(ChatHost::pushMetrics, 120);
                        MAIN.postDelayed(ChatHost::applyDark, 200);
                    }
                    @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                        if (Build.VERSION.SDK_INT >= 23 && r.isForMainFrame()) fallback(appCtx);
                    }
                    @SuppressWarnings("deprecation")
                    @Override public void onReceivedError(WebView v, int code, String desc, String failingUrl) {
                        if (Build.VERSION.SDK_INT < 23) fallback(appCtx);
                    }
                });
                wv.setWebChromeClient(new WebChromeClient() {
                    @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                        try {
                            WebView temp = new WebView(view.getContext());
                            temp.setWebViewClient(new WebViewClient() {
                                @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { openWithBrowser(url); return true; }
                                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                                    openWithBrowser(r.getUrl() == null ? "" : r.getUrl().toString());
                                    return true;
                                }
                            });
                            WebView.WebViewTransport tr = (WebView.WebViewTransport) resultMsg.obj;
                            tr.setWebView(temp);
                            resultMsg.sendToTarget();
                            return true;
                        } catch (Throwable t) { return false; }
                    }
                    @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params) {
                        Activity a = sActivity;
                        if (a instanceof ShellActivity) return ((ShellActivity) a).showFileChooser(cb, params);
                        return false;
                    }
                    // WebView 默认不弹 confirm/prompt，会导致「删除对话」这类确认操作点了没反应
                    @Override public boolean onJsAlert(WebView v, String url, String message, final android.webkit.JsResult result) {
                        jsDialog(message, null, result, null, 0); return true;
                    }
                    @Override public boolean onJsConfirm(WebView v, String url, String message, final android.webkit.JsResult result) {
                        jsDialog(message, null, result, null, 1); return true;
                    }
                    @Override public boolean onJsPrompt(WebView v, String url, String message, String defaultValue, final android.webkit.JsPromptResult result) {
                        jsDialog(message, defaultValue, null, result, 2); return true;
                    }
                });
                sWeb = wv;
                markNotReady();
                wv.loadUrl(localUrl(appCtx));
                startTicker();
                Util.log("AIChat WebView 已创建");
            } catch (Throwable t) {
                Util.log("AIChat WebView 创建失败: " + t.getMessage());
            }
        });
    }

    private static void fallback(final Context ctx) {
        final WebView w = sWeb;
        if (w == null || sAssetsFallback) return;
        if (sRetry++ < 3) {
            // 多半是本地服务还没起来：稍等再试，别急着退化成 file://
            MAIN.postDelayed(() -> { try { w.loadUrl(localUrl(ctx)); } catch (Throwable ignored) {} }, 1600);
            return;
        }
        sAssetsFallback = true;
        runOnMain(() -> { try { w.loadUrl("file:///android_asset/web/index.html"); } catch (Throwable ignored) {} });
    }

    private static boolean handleUrl(String url) {
        if (url == null) return true;
        try {
            android.net.Uri u = Uri.parse(url);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
            if ("file".equals(scheme) || "about".equals(scheme) || "javascript".equals(scheme) || "data".equals(scheme)) return false;
            if ("aichat.local".equals(host) || "127.0.0.1".equals(host) || "localhost".equals(host)) return false;
            // 其它网页（外链）一律交给系统浏览器：别在 App 的 WebView 里跑，否则一进就回不来了
            openWithBrowser(url);
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    private static void openWithBrowser(String url) {
        try {
            Activity a = sActivity;
            if (a != null) {
                android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(i);
            } else if (sAppCtx != null) {
                android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                sAppCtx.startActivity(i);
            }
        } catch (Throwable ignored) {}
    }

    /** 用 App 自己的深浅色弹原生对话框，替代 WebView 默认不实现的 alert/confirm/prompt。 */
    private static void jsDialog(final String message, final String defaultValue,
                                 final android.webkit.JsResult result,
                                 final android.webkit.JsPromptResult prompt, final int type) {
        runOnMain(() -> {
            try {
                Activity a = sActivity;
                if (a == null || a.isFinishing()) {
                    if (prompt != null) prompt.cancel(); else if (result != null) result.cancel();
                    return;
                }
                Theme th = Theme.of(a);
                android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(a,
                        th.dark ? android.R.style.Theme_Material_Dialog_Alert
                                : android.R.style.Theme_Material_Light_Dialog_Alert);
                b.setMessage(message);
                final android.widget.EditText input = (type == 2) ? new android.widget.EditText(a) : null;
                if (input != null) {
                    input.setText(defaultValue == null ? "" : defaultValue);
                    input.setSingleLine(false);
                    b.setView(input);
                }
                b.setPositiveButton(android.R.string.ok, (d, w) -> {
                    if (prompt != null) prompt.confirm(input != null ? input.getText().toString() : "");
                    else if (result != null) result.confirm();
                });
                if (type != 0) {
                    b.setNegativeButton(android.R.string.cancel, (d, w) -> {
                        if (prompt != null) prompt.cancel(); else if (result != null) result.cancel();
                    });
                }
                b.setOnCancelListener(d -> { if (prompt != null) prompt.cancel(); else if (result != null) result.cancel(); });
                b.show();
            } catch (Throwable t) {
                Util.log("JS 对话框失败: " + t.getMessage());
                if (prompt != null) prompt.cancel(); else if (result != null) result.cancel();
            }
        });
    }

    /** 把 WebView 挂进界面容器。 */
    public static void attachTo(final ViewGroup parent) {
        final WebView w = sWeb;
        if (w == null || parent == null) return;
        runOnMain(() -> {
            try {
                ViewGroup old = (ViewGroup) w.getParent();
                if (old != null && old != parent) old.removeView(w);
                if (w.getParent() == null) parent.addView(w, new ViewGroup.LayoutParams(-1, -1));
                pushMetrics();
            } catch (Throwable t) { Util.log("attach 前端失败: " + t.getMessage()); }
        });
    }

    public static void detachFromParent() {
        final WebView w = sWeb;
        if (w == null) return;
        runOnMain(() -> {
            try {
                ViewGroup p = (ViewGroup) w.getParent();
                if (p != null) p.removeView(w);
            } catch (Throwable ignored) {}
        });
    }

    public static void setDark(boolean dark) {
        sDark = dark;
        applyDark();
    }

    /** WebView 的 prefers-color-scheme 不一定跟随系统，这里直接把结果告诉页面。 */
    public static void applyDark() {
        final WebView w = sWeb;
        if (w == null) return;
        final boolean d = sDark;
        runOnMain(() -> {
            try {
                w.evaluateJavascript("(function(){try{window.__aichatTheme&&window.__aichatTheme(" + d + ")}catch(e){}})()", null);
            } catch (Throwable ignored) {}
        });
    }

    private static final Handler TICK_H = new Handler(Looper.getMainLooper());
    private static final Runnable TICK_R = new Runnable() {
        @Override public void run() {
            tick();
            TICK_H.postDelayed(this, 60000L);
        }
    };

    /* ---------- 页面就绪队列：冷启动时也能收到通知/转发的指令 ---------- */
    private static final java.util.ArrayDeque<String> sPendingJs = new java.util.ArrayDeque<>();
    private static volatile boolean sJsReady = false;

    public static void evalJs(String js) {
        final WebView w = sWeb;
        if (w == null || js == null) return;
        runOnMain(() -> {
            try { w.evaluateJavascript(js, null); } catch (Throwable ignored) {}
        });
    }

    /** 页面还没初始化完时先排队，JS 调 jsReady 后统一投递（避免通知点进来落空）。 */
    public static void runJsWhenReady(String js) {
        if (js == null) return;
        synchronized (sPendingJs) {
            if (!sJsReady || sWeb == null) {
                if (sPendingJs.size() > 30) sPendingJs.pollFirst();
                sPendingJs.addLast(js);
                return;
            }
        }
        evalJs(js);
    }

    private static void markReady() {
        sJsReady = true;
        java.util.ArrayList<String> list = new java.util.ArrayList<>();
        synchronized (sPendingJs) { while (!sPendingJs.isEmpty()) list.add(sPendingJs.pollFirst()); }
        for (String js : list) evalJs(js);
    }

    private static void markNotReady() { sJsReady = false; }

    /** 由宿主进程自己驱动心跳（服务没开时也能跑）。 */
    public static void startTicker() {
        TICK_H.removeCallbacks(TICK_R);
        TICK_H.postDelayed(TICK_R, 60000L);
    }

    public static void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else MAIN.post(r);
    }

    /** 后台定时心跳：驱动前端自己的定时检查（长期/短期主动消息、免流节流兜底）。 */
    public static void tick() {
        final WebView w = sWeb;
        if (w == null) return;
        runOnMain(() -> {
            try {
                w.evaluateJavascript("(function(){try{window.__aichatTick&&window.__aichatTick()}catch(e){}})()", null);
            } catch (Throwable ignored) {}
        });
    }

    private static volatile int[] sLastMetrics = new int[]{0, 0, 0};

    public static void pushMetrics() {
        final WebView w = sWeb;
        if (w == null) return;
        Activity a = sActivity;
        if (a instanceof ShellActivity) sLastMetrics = ((ShellActivity) a).webMetrics();
        int[] m = sLastMetrics;
        int safeTop = m[0], safeBottom = m[1], navH = m[2];
        String js = "(function(){try{var r=document.documentElement;"
                + "r.style.setProperty('--app-safe-top','" + safeTop + "px');"
                + "r.style.setProperty('--app-safe-bottom','" + safeBottom + "px');"
                + "r.style.setProperty('--app-nav-h','" + navH + "px');"
                + "if(window.__aichatMetrics)window.__aichatMetrics({safeTop:" + safeTop + ",safeBottom:" + safeBottom + ",navH:" + navH + "});"
                + "}catch(e){}})();";
        try { w.evaluateJavascript(js, null); } catch (Throwable ignored) {}
    }

    /* ================= JS 桥 ================= */

    private static final class Bridge {
        @android.webkit.JavascriptInterface
        public void setNavVisible(boolean visible) {
            Activity a = sActivity;
            if (a instanceof ShellActivity) ((ShellActivity) a).setNavFromWeb(visible);
        }

        @android.webkit.JavascriptInterface
        public void setImmersive(boolean on) { setNavVisible(!on); }

        @android.webkit.JavascriptInterface
        public void toast(String s) {
            Activity a = sActivity;
            if (a instanceof ShellActivity && s != null) ((ShellActivity) a).toastPublic(s);
        }

        /** 下载图片（交给系统 DownloadManager，完成后通知栏可见，保存在「下载」目录） */
        @android.webkit.JavascriptInterface
        public void saveImage(String url) {
            try {
                if (url != null && url.startsWith("data:image/")) { saveImageData(url); return; }
                if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) { toast("图片地址无效"); return; }
                Activity a = sActivity;
                if (a == null) return;
                android.app.DownloadManager dm = (android.app.DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm == null) { toast("当前设备不支持下载"); return; }
                String name = "aichat_" + System.currentTimeMillis() + ".jpg";
                try {
                    String p = android.net.Uri.parse(url).getLastPathSegment();
                    if (p != null && p.length() > 0) {
                        int q = p.indexOf('?');
                        if (q > 0) p = p.substring(0, q);
                        if (p.length() > 60) p = p.substring(p.length() - 60);
                        String clean = p.replaceAll("[^A-Za-z0-9._-]", "_");
                        if (clean.length() > 4) name = "aichat_" + clean;
                    }
                } catch (Throwable ignored) {}
                if (!name.matches("(?i).*\\.(jpg|jpeg|png|webp|gif|bmp)$")) name = name + ".jpg";
                android.app.DownloadManager.Request req = new android.app.DownloadManager.Request(android.net.Uri.parse(url));
                req.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    req.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, name);
                } else {
                    req.setDestinationInExternalFilesDir(a, android.os.Environment.DIRECTORY_DOWNLOADS, name);
                }
                req.addRequestHeader("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
                dm.enqueue(req);
                toast("开始下载图片，完成后在「下载」里查看");
            } catch (Throwable t) {
                Util.log("saveImage 失败: " + t.getMessage());
                toast("下载失败：" + t.getMessage());
            }
        }

        /** 保存生图接口返回的 data:image/...;base64 图片（写入系统「下载」目录） */
        private void saveImageData(String dataUrl) {
            try {
                final Activity a = sActivity;
                if (a == null) { toast("保存失败：页面不可用"); return; }
                int comma = dataUrl.indexOf(',');
                if (comma <= 0) { toast("图片数据无效"); return; }
                String head = dataUrl.substring(0, comma);
                String mime = "image/png";
                int sm = head.indexOf("data:");
                int em = head.indexOf(';');
                if (sm >= 0 && em > sm + 5) mime = head.substring(sm + 5, em).trim();
                String ext = "png";
                if (mime.contains("jpeg") || mime.contains("jpg")) ext = "jpg";
                else if (mime.contains("webp")) ext = "webp";
                else if (mime.contains("gif")) ext = "gif";
                byte[] bytes = android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT);
                if (bytes == null || bytes.length == 0) { toast("图片数据为空"); return; }
                String name = "aichat_gen_" + System.currentTimeMillis() + "." + ext;
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    android.content.ContentValues v = new android.content.ContentValues();
                    v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime);
                    v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
                    android.net.Uri uri = a.getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) { toast("保存失败：无法创建文件"); return; }
                    java.io.OutputStream os = a.getContentResolver().openOutputStream(uri);
                    if (os == null) { toast("保存失败：无法写入文件"); return; }
                    try { os.write(bytes); } finally { try { os.close(); } catch (Throwable ignored) {} }
                    toast("图片已保存到「下载」");
                } else {
                    java.io.File dir = new java.io.File(a.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "AIChat");
                    if (!dir.exists()) dir.mkdirs();
                    java.io.File f = new java.io.File(dir, name);
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
                    try { fos.write(bytes); } finally { try { fos.close(); } catch (Throwable ignored) {} }
                    try { android.media.MediaScannerConnection.scanFile(a, new String[]{f.getAbsolutePath()}, new String[]{mime}, null); } catch (Throwable ignored) {}
                    toast("图片已保存：" + f.getAbsolutePath());
                }
            } catch (Throwable t) {
                Util.log("saveImage(data) 失败: " + t.getMessage());
                toast("下载失败：" + t.getMessage());
            }
        }

        @android.webkit.JavascriptInterface
        public boolean isForeground() { return ShellActivity.sForeground; }

        @android.webkit.JavascriptInterface
        public void notify(String title, String body) { notify(title, body, null, null); }

        @android.webkit.JavascriptInterface
        public void notify(String title, String body, String iconUrl) { notify(title, body, iconUrl, null); }

        @android.webkit.JavascriptInterface
        public void notify(String title, String body, String iconUrl, String convId) {
            Context c = sActivity;
            if (c == null) return;
            if (ShellActivity.sForeground) return;   // 在前台就不弹通知
            Notifier.show(c, title, body, iconUrl, convId);
        }

        /** 只有选中「本机网页 API」时才保持 DeepSeek 引擎，其余情况释放。 */
        @android.webkit.JavascriptInterface
        public void setApiEnabled(boolean on) {
            try { ApiService.setApiActive(sAppCtx, on); } catch (Throwable t) { Util.log("setApiEnabled 失败: " + t.getMessage()); }
        }

        /** 自动化实测：前端把判定结果打到日志里，CI 用 logcat 读。 */
        @android.webkit.JavascriptInterface
        public void e2eLog(String tag, String msg) {
            Util.log("E2E " + tag + " " + msg);
        }

        /** 系统现在的深浅（网页「跟随系统」直接问这个，避免 WebView 的媒体查询不准）。 */
        @android.webkit.JavascriptInterface
        public boolean isSystemDark() {
            try { return Theme.systemDark(sAppCtx); } catch (Throwable t) { return false; }
        }

        /** 本机服务状态：前端用它判断「服务是否已就绪」，没就绪就先等，别让第一条消息直接失败。 */
        @android.webkit.JavascriptInterface
        public String localApiState() {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("running", ApiService.instance() != null);
                o.put("webReady", WebHost.isReady());
                o.put("loggedIn", ApiService.isLoggedInText().startsWith("已登录"));
                o.put("searchOn", "on".equals(Util.prefs(sAppCtx).getString("search_mode", "on")));
                o.put("stateless", Util.prefs(sAppCtx).getBoolean("stateless", false));
                return o.toString();
            } catch (Throwable t) {
                return "{}";
            }
        }

        /** 本机网页 API：消息列表切换对话时，新建一个 DeepSeek 官网会话，避免官网记忆串人格。 */
        @android.webkit.JavascriptInterface
        public void newDeepSeekChat() {
            try { ApiService.rotateDeepSeekSession(); } catch (Throwable t) { Util.log("newDeepSeekChat 失败: " + t.getMessage()); }
        }

        /** 会话绑定：切到当前 AIChat 对话对应的官网会话（sid 为空 = 新建官网对话；非空 = 恢复该绑定会话）。 */
        @android.webkit.JavascriptInterface
        public void dsSwitchSession(String sid) {
            try { ApiService.switchDeepSeekSession(sid == null ? "" : sid); } catch (Throwable t) { Util.log("dsSwitchSession 失败: " + t.getMessage()); }
        }

        /** 会话绑定状态快照：当前官网会话 sid / 绑定 sid / 累计用量 / 上限 / 是否正在切换 / 绑定是否失效。 */
        @android.webkit.JavascriptInterface
        public String dsSessionState() {
            try { return ApiService.sessionStateJson(); } catch (Throwable t) { return "{}"; }
        }

        /** 前端当前对话模式 ↔ 控制面板「无状态模式」开关同步（true=全量模式/开关开，false=增量模式/开关关）。 */
        @android.webkit.JavascriptInterface
        public void dsSyncBindMode(boolean fullMode) {
            try { ApiService.syncBindMode(sAppCtx, fullMode); } catch (Throwable t) { Util.log("dsSyncBindMode 失败: " + t.getMessage()); }
        }

        /** 按 sid 读取记住的官网会话累计用量（绑定对话上下文展示用）。 */
        @android.webkit.JavascriptInterface
        public String dsSessionTokens(String sid) {
            try { return String.valueOf(ApiService.tokensForSidPublic(sid)); } catch (Throwable t) { return "0"; }
        }

        /** 前端驱动的多步自动化（如超长历史分块总结）：整段过程持续锁住 DeepSeek 网页，成对调用。 */
        @android.webkit.JavascriptInterface
        public void webLock() {
            try { ApiService.lockWeb(); } catch (Throwable t) { }
        }

        @android.webkit.JavascriptInterface
        public void webUnlock() {
            try { ApiService.unlockWeb(); } catch (Throwable t) { }
        }

        /** 按需刷新某条绑定会话的官方累计用量 / 失效状态（后台线程）。 */
        @android.webkit.JavascriptInterface
        public void dsProbeUsage(String sid) {
            try { ApiService.asyncRefreshOfficialUsage(sid); } catch (Throwable t) { }
        }

        /** 导出 APK 控制面板里可以迁移的设置项（不含 API Key / 端口等设备相关凭据）。 */
        @android.webkit.JavascriptInterface
        public String exportPrefs() {
            try {
                android.content.SharedPreferences sp = Util.prefs(sAppCtx);
                org.json.JSONObject o = new org.json.JSONObject();
                String[] keys = {"thinking_mode", "search_mode", "stateless", "auto_newchat", "context_tokens",
                        "max_prompt_chars", "newchat_threshold", "keep_screen", "lan_enabled", "pre_switch", "floating_ball"};
                java.util.Map<String, ?> all = sp.getAll();
                for (String k : keys) {
                    if (!all.containsKey(k)) continue;
                    Object v = all.get(k);
                    if (v instanceof Boolean || v instanceof Integer) o.put(k, v);
                    else if (v instanceof Long) o.put(k, (Long) v);
                    else if (v != null) o.put(k, String.valueOf(v));
                }
                return o.toString();
            } catch (Throwable t) { return "{}"; }
        }

        /** 导入 APK 控制面板设置项（网页端导出的备份没有这些字段 → 保持当前/默认值）。 */
        @android.webkit.JavascriptInterface
        public boolean importPrefs(String json) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(json == null ? "{}" : json);
                android.content.SharedPreferences.Editor ed = Util.prefs(sAppCtx).edit();
                java.util.Iterator<String> it = o.keys();
                int n = 0;
                while (it.hasNext()) {
                    String k = it.next();
                    Object v = o.opt(k);
                    if (v instanceof Boolean) { ed.putBoolean(k, (Boolean) v); n++; }
                    else if (v instanceof Integer) { ed.putInt(k, (Integer) v); n++; }
                    else if (v instanceof Long) { ed.putInt(k, ((Long) v).intValue()); n++; }
                    else if (v instanceof String) { ed.putString(k, (String) v); n++; }
                }
                // 绑定临时态不跟着备份走
                ed.remove("stateless_before_bind").apply();
                if (n > 0) Util.log("导入 APK 设置项 " + n + " 个");
                return n > 0;
            } catch (Throwable t) { return false; }
        }

        /** 前端初始化完成（含会话数据读盘），放行排队中的跳转指令。 */
        @android.webkit.JavascriptInterface
        public void jsReady() { markReady(); }

        /** 网页里切换浅色/深色时，原生导航与控制面板一起跟随。 */
        @android.webkit.JavascriptInterface
        public void setDark(boolean dark) { setTheme(dark ? "dark" : "light"); }

        @android.webkit.JavascriptInterface
        public void setTheme(String scheme) {
            Activity a = sActivity;
            if (a instanceof ShellActivity) ((ShellActivity) a).setThemeFromWeb(scheme);
        }

        @android.webkit.JavascriptInterface
        public String apiConfig() {
            try {
                Context c = sActivity;
                if (c == null) return "{}";
                int port = Util.prefs(c).getInt("port_active", Util.prefs(c).getInt("port", 8787));
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("base", "http://127.0.0.1:" + port + "/v1");
                o.put("key", Util.prefs(c).getString("apikey", "sk-deepseek"));
                o.put("host", "http://127.0.0.1:" + port);
                o.put("platform", "android");
                return o.toString();
            } catch (Throwable t) { return "{}"; }
        }

        @android.webkit.JavascriptInterface
        public String env() {
            try {
                Context c = sActivity;
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("dark", c != null && Theme.of(c).dark);
                o.put("platform", "android");
                if (c != null) o.put("version", Util.appVersion(c));
                return o.toString();
            } catch (Throwable t) { return "{}"; }
        }

        @android.webkit.JavascriptInterface
        public void requestNotifyPermission() {
            Activity a = sActivity;
            if (a instanceof ShellActivity) ((ShellActivity) a).askNotifPermission();
        }

        @android.webkit.JavascriptInterface
        public void keepAwake(boolean on) {
            Activity a = sActivity;
            if (a instanceof ShellActivity) ((ShellActivity) a).setKeepScreen(on);
        }
    }
}
