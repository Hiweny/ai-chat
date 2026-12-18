package com.hiweny.dswebapi;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 前台常驻服务：承载本地 OpenAI 兼容 HTTP 接口，把请求桥接到官网 WebView。 */
public class ApiService extends Service {

    public static final String ACTION_START = "com.hiweny.dswebapi.START";
    public static final String ACTION_STOP = "com.hiweny.dswebapi.STOP";
    private static final int NOTIF_ID = 1001;
    private static final String CHANNEL_ID = "dswebapi";

    public static volatile boolean serviceRunning = false;
    private static volatile ApiService sInstance;
    /** 供界面（悬浮球开关等）访问当前服务实例；未运行时为 null。 */
    public static ApiService instance() { return sInstance; }
    public static volatile long lastPingOk = 0L;
    private static volatile String sState = "未启动";

    private HttpBridgeServer server;
    private PowerManager.WakeLock wakeLock;
    private final ExecutorService chatExec = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService pingExec = Executors.newScheduledThreadPool(2);
    private final Handler watchdog = new Handler(Looper.getMainLooper());
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private static final AtomicInteger inflight = new AtomicInteger(0);
    private static final AtomicInteger totalCalls = new AtomicInteger(0);
    private static final AtomicInteger okCalls = new AtomicInteger(0);
    private static volatile String lastCallInfo = "—";
    /** 最近一次请求由哪个账号承接（UI 展示用）。 */
    private static volatile boolean lastProbeLoggedIn = false, lastProbeReady = false;

    // 会话上下文监控（估算 tokens）：跟踪当前官网会话累计上下文，达阈值自动轮换
    private static final Object ctxLock = new Object();
    private static volatile long sSessionTokens = 0L;
    private static volatile String sTrackedSessionId = "";
    /** 当前被「会话绑定」的官网会话 id（空 = 未绑定）。绑定会话不做自动轮换、超限也不悄悄换会话。 */
    private static volatile String sBoundSessionId = "";
    /** 正在切换/恢复官网会话（前端可显示「切换中」）。 */
    private static volatile boolean sSwitching = false;
    /** 绑定会话被判定失效（被删 / 换账号）：前端轮询到后会在新官网会话里自动重建绑定。 */
    private static volatile boolean sBoundLost = false;
    /** 最近一次被探测判定「已失效（被删 / 当前账号无权访问）」的官网会话 id（前端按 sid 精确比对）。 */
    private static volatile String sLostSid = "";
    /** 绑定会话的页面探测状态（ok / unauth / lost / error）与上次探测时间（防抖）。 */
    private static final java.util.Map<String, String> sProbeState = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> sUsageProbeAt = new java.util.concurrent.ConcurrentHashMap<>();
    /** 会话切换/恢复串行锁：快速来回切对话时避免多个切换线程互相打架。 */
    private static final Object switchLock = new Object();
    private static volatile String sContextInfo = "—";
    private static final long DEFAULT_CONTEXT_TOKENS = 1000000L;
    /** 最近一次请求声明的工具名：部分客户端只在部分请求里带 tools，用它兜底校验。 */
    private static volatile java.util.Set<String> sLastToolNames = java.util.Collections.emptySet();
    private static final int DEFAULT_THRESHOLD_PCT = 70;

    private static volatile Context sCtx;

    public static void start(Context ctx) {
        if (ctx == null) return;
        if (!Util.prefs(ctx).getBoolean("api_active", false)) return;   // 不用本机 API 就不起服务
        sCtx = ctx.getApplicationContext();
        Intent i = new Intent(ctx, ApiService.class).setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable t) {
            // Android 12+ 在后台启动前台服务会被拒，别让整个 App 崩掉
            Util.log("启动服务失败（前台服务限制）: " + t.getMessage());
            try { ctx.startService(i); }
            catch (Throwable t2) { Util.log("启动服务失败: " + t2.getMessage()); }
        }
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, ApiService.class));
    }

    public static String state() { return sState; }

    /** 切换「局域网访问」后重启 HTTP 服务（换绑定地址必须重建 socket）。 */
    public static void restartHttp() {
        final ApiService svc = sInstance;
        if (svc == null) return;
        new Thread(() -> {
            try {
                if (svc.server != null) { svc.server.stop(); svc.server = null; }
                svc.startHttp();
            } catch (Throwable t) {
                Util.log("重启 HTTP 失败: " + t.getMessage());
            }
        }, "restart-http").start();
    }
    public static String isLoggedInText() { return lastProbeLoggedIn ? "已登录" : "未登录（请在「对话页」登录）"; }
    public static String totalCallsText() { return totalCalls.get() + " 次（成功 " + okCalls.get() + "）"; }
    public static String lastCallText() { return lastCallInfo; }

    @Override public IBinder onBind(Intent intent) { return null; }

    /** 前端选择「本机网页 API」时才需要 DeepSeek 引擎常驻，其余时候释放，省内存和电。 */
    public static void setApiActive(boolean on) { setApiActive(null, on); }

    public static void setApiActive(Context fallbackCtx, boolean on) {
        ApiService s = sInstance;
        Context ctx = (s != null) ? s : (sCtx != null ? sCtx : fallbackCtx);
        if (ctx == null) return;
        boolean cur = Util.prefs(ctx).getBoolean("api_active", false);
        // 状态要和实际情况一致：prefs 说开着但服务已经没了，仍然要重新拉起
        if (cur == on && (on ? s != null : s == null)) return;
        Util.prefs(ctx).edit().putBoolean("api_active", on).apply();
        if (on) {
            if (s == null) { start(ctx); return; }
            Util.log("按需启用网页 API 引擎");
            try { s.startForegroundCompat(); s.updateNotification(); } catch (Throwable ignored) {}
            try { WebHost.ensure(s, WebHost.loadBridgeJs(s)); } catch (Throwable t) { Util.log("启用失败: " + t.getMessage()); }
        } else {
            if (s == null) return;
            Util.log("释放网页 API 引擎（当前不用本机接口）");
            try { WebHost.persistCookies(true); WebHost.destroy(); } catch (Throwable ignored) {}
            try { s.stopForeground(true); } catch (Throwable ignored) {}
            try { s.stopSelf(); } catch (Throwable ignored) {}
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        serviceRunning = true;
        createChannel();
        startForegroundCompat();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DSWebAPI::svc");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(24 * 60 * 60 * 1000L);
        } catch (Throwable ignored) {}
        KeepAlive.scheduleHeartbeat(this);

        // 读取 bridge.js 并确保 WebView 存在（服务侧持有，Activity 关闭后仍运行）
        if (Util.prefs(this).getBoolean("api_active", false)) {
            String bridgeJs = WebHost.loadBridgeJs(this);
            WebHost.ensure(this, bridgeJs);
        }

        startHttp();
        // AIChat 前端宿主（后台常驻）：长期/短期主动消息都靠它定时驱动
        try {
            ChatHost.ensure(this);
            tickHandler.removeCallbacks(tickTask);
            tickHandler.postDelayed(tickTask, 30000L);
        } catch (Throwable t) {
            Util.log("前端宿主启动失败: " + t.getMessage());
        }
        startWatchdog();
        KeepAliveJobService.schedule(this);
        maybeShowFloatingBall();
        updateNotification();
        Util.log("ApiService 已启动");
    }

    private final android.os.Handler tickHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable tickTask = new Runnable() {
        @Override public void run() {
            try { ChatHost.tick(); } catch (Throwable ignored) {}
            tickHandler.postDelayed(this, 60000L);
        }
    };

    private void startHttp() {
        final int port = port();
        final boolean lan = Util.prefs(this).getBoolean("lan_enabled", false);
        final String bind = lan ? "0.0.0.0" : "127.0.0.1";
        try {
            server = new HttpBridgeServer(port, this::route, bind);
            server.start();
        } catch (Exception e) {
            Util.log("HTTP 启动失败(端口 " + port + "): " + e.getMessage());
            // 端口占用则顺延
            for (int p = port + 1; p < port + 20; p++) {
                try {
                    server = new HttpBridgeServer(p, this::route, bind);
                    server.start();
                    Util.prefs(this).edit().putInt("port_active", p).apply();
                    Util.log("改用端口 " + p);
                    break;
                } catch (Exception ignored) {}
            }
        }
        lastPingOk = System.currentTimeMillis();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            Util.prefs(this).edit().putBoolean("service_enabled", false).apply();
            KeepAliveJobService.cancel(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        Util.prefs(this).edit().putBoolean("service_enabled", true).apply();
        KeepAlive.scheduleHeartbeat(this);
        return START_STICKY;
    }

    private final Runnable watchdogTask = new Runnable() {
        @Override public void run() {
            try {
                if (server == null) startHttp();
                if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(24 * 60 * 60 * 1000L);
                if (WebHost.get() == null) {
                    WebHost.ensure(ApiService.this, WebHost.loadBridgeJs(ApiService.this));
                } else {
                    DeepSeekController.get().injectBridge();
                }
                updateNotification();
                sState = WebHost.isReady() ? (lastProbeLoggedIn ? "运行中（已就绪）" : "运行中（等待登录）") : "运行中（页面加载中）";
                lastPingOk = System.currentTimeMillis();
            } catch (Exception e) {
                Util.log("看门狗异常: " + e.getMessage());
            }
            watchdog.postDelayed(this, 60000L);
        }
    };

    private void startWatchdog() { watchdog.removeCallbacks(watchdogTask); watchdog.postDelayed(watchdogTask, 60000L); }

    @Override public void onTaskRemoved(Intent rootIntent) {
        if (Util.prefs(this).getBoolean("service_enabled", false)) KeepAlive.scheduleServiceRestart(this, 1000L);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        boolean intentional = !Util.prefs(this).getBoolean("service_enabled", false);
        if (sInstance == this) sInstance = null;
        serviceRunning = false;
        sState = "已停止";
        watchdog.removeCallbacks(watchdogTask);
        tickHandler.removeCallbacks(tickTask);
        hideFloatingBall();
        if (server != null) { server.stop(); server = null; }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        chatExec.shutdownNow();
        pingExec.shutdownNow();
        try { WebHost.persistCookies(); } catch (Throwable ignored) {}
        if (intentional) { KeepAlive.cancelHeartbeat(this); WebHost.destroy(); }
        else KeepAlive.scheduleServiceRestart(this, 3000L);
        Util.log("ApiService 已销毁");
        super.onDestroy();
    }

    /* ================= bridge 状态回调 ================= */

    public static void onBridgeStatus(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String type = o.optString("type");
            if ("probe".equals(type) || "boot".equals(type)) {
                if (o.has("loggedIn")) lastProbeLoggedIn = o.optBoolean("loggedIn");
                if (o.has("ready")) lastProbeReady = o.optBoolean("ready");
            } else if ("session".equals(type)) {
                String sid = o.optString("sessionId", "");
                synchronized (ctxLock) {
                    if (!sid.equals(sTrackedSessionId)) {
                        sTrackedSessionId = sid;
                        sSessionTokens = tokensForSid(sid);     // 绑定/历史会话：恢复它的累计用量
                        long lim = contextLimitTokens();
                        sContextInfo = (sSessionTokens <= 0L) ? "新会话 · 0"
                                : (fmtTokens(sSessionTokens) + " / " + fmtTokens(lim) + "（" + (lim > 0 ? sSessionTokens * 100 / lim : 0) + "%）");
                        Util.log("会话切换 → " + (sid.isEmpty() ? "上下文计数重置" : ("恢复会话 " + shortId(sid) + " 用量≈" + sSessionTokens)));
                    }
                }
            } else if ("usage".equals(type)) {
                // 官网历史接口自带的官方累计用量（accumulated_token_usage）：有就以它为准
                String sid = o.optString("sessionId", "");
                long tk = o.optLong("tokens", 0L);
                if (tk > 0) {
                    synchronized (ctxLock) {
                        if (!sid.isEmpty() && !sid.equals(sTrackedSessionId)) sTrackedSessionId = sid;
                        if (tk > sSessionTokens) {
                            sSessionTokens = tk;
                            long lim = contextLimitTokens();
                            sContextInfo = fmtTokens(tk) + " / " + fmtTokens(lim) + "（" + (lim > 0 ? tk * 100 / lim : 0) + "%）";
                            rememberTokens(sTrackedSessionId, tk);
                            Util.log("官方用量刷新: " + fmtTokens(tk) + " (" + shortId(sTrackedSessionId) + ")");
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    /* ================= 多账号 ================= */

    public static boolean probeLoggedIn() { return lastProbeLoggedIn; }

    private static volatile long sLastHealMs = 0L;

    /* ================= 会话上下文监控 ================= */

    public static String contextInfoText() { return sContextInfo; }

    /** 手动新建对话后重置上下文计数。 */
    public static void resetContext() {
        synchronized (ctxLock) {
            sSessionTokens = 0;
            sTrackedSessionId = "";
            sContextInfo = "0 / " + fmtTokens(DEFAULT_CONTEXT_TOKENS);
        }
    }

    private static long contextLimitTokens() {
        Context c = sCtx;
        int v = (c != null) ? Util.prefs(c).getInt("context_tokens", (int) DEFAULT_CONTEXT_TOKENS) : (int) DEFAULT_CONTEXT_TOKENS;
        if (v < 8000) v = 8000;
        return v;
    }

    private int newChatThresholdPct() {
        int v = Util.prefs(this).getInt("newchat_threshold", DEFAULT_THRESHOLD_PCT);
        if (v < 10) v = 10;
        if (v > 100) v = 100;
        return v;
    }

    private boolean autoNewChat() { return Util.prefs(this).getBoolean("auto_newchat", true); }

    /**
     * 单请求 prompt 字符上限（0=不限）。
     * 2026-11 起官网把 C 端单次输入压到约 4 万字，默认取 38000 留一点余量；
     * 历史值 1500000 已被上游拒绝，务必不要改回去。
     */
    private int maxPromptChars() {
        android.content.SharedPreferences sp = Util.prefs(this);
        if (!sp.getBoolean("prompt_limit_migrated_v2", false)) {
            int v = sp.getInt("max_prompt_chars", 40000);
            // 旧默认 1500000（对应官网早期的 2621440 硬上限）现在必然被拒，统一迁移
            if (v > 100000) sp.edit().putInt("max_prompt_chars", 40000).apply();
            sp.edit().putBoolean("prompt_limit_migrated_v2", true).apply();
        }
        if (!sp.getBoolean("prompt_limit_migrated_v3", false)) {
            int v = sp.getInt("max_prompt_chars", 40000);
            if (v == 38000) sp.edit().putInt("max_prompt_chars", 40000).apply();
            sp.edit().putBoolean("prompt_limit_migrated_v3", true).apply();
        }
        return Math.max(0, sp.getInt("max_prompt_chars", 40000));
    }

    /** 单请求图片附件数量上限（0=不限；网页端实测成功 40 张、失败 52 张，默认取 40）。 */
    private int maxRefImages() {
        return Math.max(0, Util.prefs(this).getInt("max_ref_images", 40));
    }

    /** 网页端「消息发送频繁 / 稍后再试」这类限流提示。 */
    static boolean lookRateLimited(String s) {
        if (s == null || s.isEmpty()) return false;
        String u = s.toUpperCase(java.util.Locale.ROOT);
        if (u.contains("RATE_LIMIT") || u.contains("TOO MANY REQUESTS")) return true;
        return s.contains("发送频繁") || s.contains("频率") || s.contains("稍后再试") || s.contains("请求过于频繁");
    }

    /** 错误里带「上下文超限」标记（网页端自然语言错误）。 */
    static boolean lookContextLimit(String err) {
        if (err == null || err.isEmpty()) return false;
        if (err.toUpperCase(java.util.Locale.ROOT).contains("CONTEXT_LIMIT")) return true;
        if (err.toUpperCase(java.util.Locale.ROOT).contains("INPUT_EXCEEDS_LIMIT")) return true;
        String u = err.toUpperCase(java.util.Locale.ROOT);
        if (u.contains("CHARACTER LIMIT") || u.contains("INPUT TOO LONG")) return true;
        if (err.contains("字数") && (err.contains("超") || err.contains("限制") || err.contains("上限"))) return true;
        if (err.contains("输入过长") || err.contains("内容过长")) return true;
        if (err.contains("上下文") && (err.contains("上限") || err.contains("超出") || err.contains("过长") || err.contains("达到"))) return true;
        if (err.contains("长度上限") || err.contains("达到最大长度") || err.contains("输入过长")
                || err.contains("内容过长") || err.contains("文本过长") || err.contains("字数上限")) return true;
        String low = err.toLowerCase(java.util.Locale.ROOT);
        return (low.contains("too long") || low.contains("too large") || low.contains("exceed"))
                && (low.contains("content") || low.contains("prompt") || low.contains("context")
                    || low.contains("input") || low.contains("message") || low.contains("text") || low.contains("token"));
    }

    /** 错误里带「附件/引用文件过多」标记（网页端 biz_code 10 / too many ref file）。 */
    static boolean lookTooManyRefFiles(String err) {
        if (err == null || err.isEmpty()) return false;
        if (err.contains("附件") && (err.contains("过多") || err.contains("上限") || err.contains("超出") || err.contains("超限"))) return true;
        if (err.contains("引用文件") || err.contains("文件数量")) return true;
        String low = err.toLowerCase(java.util.Locale.ROOT);
        return low.contains("too many ref") || low.contains("ref file");
    }

    /** 官网把「上下文超限，请开启新对话」当成一条普通回复返回时的识别（严格限长，避免误判正常回答）。 */
    static boolean lookContextLimitText(String content, String thinking) {
        if (content == null || content.isEmpty()) return false;
        if (thinking != null && !thinking.isEmpty()) return false;   // 有思考内容 = 正常回答
        String c = content.trim();
        if (c.length() > 120) return false;
        if (lookContextLimit(c)) return true;
        return c.contains("请开启新对话") || c.contains("请新建对话") || c.contains("开启新对话后");
    }

    /** 粗略估算 tokens：中日韩字符 ≈1.35 token/字，其余 ≈4 字符/token。 */
    private static long estTokens(String s) {
        if (s == null || s.isEmpty()) return 0;
        long cjk = 0, other = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF)
                    || (c >= 0x3040 && c <= 0x30FF) || (c >= 0x3000 && c <= 0x303F)
                    || (c >= 0xFF00 && c <= 0xFFEF)) cjk++;
            else other++;
        }
        return Math.round(cjk * 1.35 + other / 4.0);
    }

    private static String fmtTokens(long t) {
        if (t >= 10000) return String.format(java.util.Locale.CHINA, "%.1f万", t / 10000.0);
        return String.valueOf(t);
    }

    private static String shortId(String sid) {
        if (sid == null || sid.isEmpty()) return "";
        return sid.length() <= 8 ? sid : sid.substring(0, 8);
    }

    /* ============ 按官网会话记住上下文用量（绑定会话切回来时恢复） ============ */
    private static final Object tokensMapLock = new Object();
    private static JSONObject sTokensMap;

    private static JSONObject tokensMapLocked() {
        if (sTokensMap == null) {
            sTokensMap = new JSONObject();
            try {
                Context c = sCtx;
                if (c != null) {
                    String raw = Util.prefs(c).getString("session_tokens_map", "{}");
                    if (raw != null && !raw.isEmpty()) sTokensMap = new JSONObject(raw);
                }
            } catch (Exception ignored) {}
        }
        return sTokensMap;
    }

    private static long tokensForSid(String sid) {
        if (sid == null || sid.isEmpty()) return 0L;
        synchronized (tokensMapLock) {
            try { return tokensMapLocked().optLong(sid, 0L); } catch (Exception e) { return 0L; }
        }
    }

    private static void rememberTokens(String sid, long tokens) {
        if (sid == null || sid.isEmpty()) return;
        synchronized (tokensMapLock) {
            try {
                JSONObject m = tokensMapLocked();
                if (tokens <= 0) m.remove(sid); else m.put(sid, tokens);
                if (m.length() > 80) {
                    java.util.ArrayList<String> keys = new java.util.ArrayList<>();
                    java.util.Iterator<String> it = m.keys();
                    while (it.hasNext()) keys.add(it.next());
                    for (int i = 0; i < keys.size() - 80; i++) m.remove(keys.get(i));
                }
                Context c = sCtx;
                if (c != null) Util.prefs(c).edit().putString("session_tokens_map", m.toString()).apply();
            } catch (Exception ignored) {}
        }
    }

    /** 每轮回复结束后累计会话上下文；达到阈值则自动新建对话并尽力删除旧会话。 */
    private void afterReply(JSONObject r, String promptText, boolean noRotate) {
        try {
            long promptTok = estTokens(promptText);
            long accTok = r == null ? 0L : r.optLong("accTokens", 0L);
            String sid = r == null ? "" : r.optString("sessionId", "");
            long replyTok = r == null ? 0 : (estTokens(r.optString("content", "")) + estTokens(r.optString("thinking", "")));
            long used, limit;
            int pct;
            boolean rotate = false;
            boolean boundHere = false;
            synchronized (ctxLock) {
                if (sid.isEmpty()) sid = sTrackedSessionId;
                if (!sid.isEmpty() && !sid.equals(sTrackedSessionId)) { sTrackedSessionId = sid; sSessionTokens = tokensForSid(sid); }
                // 官方累计用量（accumulated_token_usage）是真值：带了就直接用它，不再在上面叠估算
                if (accTok > 0) sSessionTokens = accTok;
                else sSessionTokens += promptTok + replyTok;
                used = sSessionTokens;
                limit = contextLimitTokens();
                pct = newChatThresholdPct();
                long threshold = limit * pct / 100;
                boundHere = !sid.isEmpty() && sid.equals(sBoundSessionId);
                if (autoNewChat() && !boundHere && !noRotate && threshold > 0 && used >= threshold && inflight.get() <= 1) {
                    rememberTokens(sid, used);
                    rotate = true;
                    sSessionTokens = 0;
                    sTrackedSessionId = "";
                } else if (!sid.isEmpty()) {
                    rememberTokens(sid, used);
                }
                sContextInfo = fmtTokens(used) + " / " + fmtTokens(limit) + "（" + (limit > 0 ? used * 100 / limit : 0) + "%）";
            }
            Util.log("会话上下文 ≈ " + used + " tokens / " + limit + "（阈值 " + pct + "%）" + (rotate ? " → 自动新建对话" : "") + (boundHere ? " [绑定会话·不自动轮换]" : ""));
            // 回复结束后再从官网历史接口取一次官方累计用量校准（流里没带 accTokens 时尤其重要）
            final String fsid = sid;
            if (!fsid.isEmpty() && WebHost.get() != null) {
                new Thread(() -> { try { refreshOfficialUsage(fsid, true); } catch (Throwable ignored) {} }, "ds-usage-after").start();
            }
            if (rotate) rotateSession();
            updateNotification();
        } catch (Exception ignored) {}
    }

    /**
     * 消息列表切换对话时调用（未绑定对话）：新建一个官网对话。
     * 官网会话自带记忆，如果不新建，切到 AIChat 的另一个对话时会被上一段记忆污染。
     */
    public static void rotateDeepSeekSession() {
        switchDeepSeekSession("");
    }

    /**
     * 切换当前 AIChat 对话对应的官网会话（会话绑定用）：
     *   sid 为空  → 新建官网对话（未绑定 / 解绑后，等同旧行为）
     *   sid 非空  → 恢复（打开）这条绑定的官网会话，后续消息续在同一条会话里
     * 纯增量：不传 / 传空时与旧行为完全一致。
     */
    public static void switchDeepSeekSession(final String sid) {
        final String want = sid == null ? "" : sid.trim();
        new Thread(() -> {
            lockWeb();
            try {
                // 服务可能刚启动，WebView 还没建好：最多等 30 秒
                long t0 = System.currentTimeMillis();
                while (WebHost.get() == null && System.currentTimeMillis() - t0 < 30000) {
                    try { Thread.sleep(400); } catch (InterruptedException e) { return; }
                }
                if (WebHost.get() == null) { Util.log("切换会话：DeepSeek 页面还没就绪，跳过（" + (want.isEmpty() ? "新开" : shortId(want)) + "）"); return; }
                sSwitching = true;
                synchronized (switchLock) {
                    if (want.isEmpty()) {
                        sBoundSessionId = "";
                        sBoundLost = false;
                        sLostSid = "";
                        boolean ok = newChatWithFallbackLocked();
                        Util.log("切换会话 → 新建官网对话: " + (ok ? "ok" : "失败"));
                    } else {
                        sBoundSessionId = want;
                        sBoundLost = false;
                        sLostSid = "";
                        boolean ok = resumeSessionLocked(want);
                        Util.log("切换会话 → 恢复绑定会话(" + shortId(want) + "): " + (ok ? "ok" : "失败/超时"));
                    }
                }
            } catch (Throwable t) {
                Util.log("切换会话异常: " + t.getMessage());
            } finally {
                sSwitching = false;
                unlockWeb();
                try { ApiService si = sInstance; if (si != null) si.updateNotification(); } catch (Throwable ignored) {}
            }
        }, "rotate-deepseek").start();
    }

    /** 新建官网对话：点击「开启新对话」（v2 候选 + 落地校验），失败则整页重载到官网首页兜底。 */
    private static boolean newChatWithFallback() {
        synchronized (switchLock) { return newChatWithFallbackLocked(); }
    }

    private static boolean newChatWithFallbackLocked() {
        if (WebHost.get() == null) return false;
        JSONObject n = DeepSeekController.get().newChat();
        boolean ok = n.optBoolean("ok");
        if (!ok) {
            Util.log("新建官网对话第一次未成功（" + n.optString("error", "") + "），重试");
            try { Thread.sleep(300); } catch (InterruptedException ignored) {}
            n = DeepSeekController.get().newChat();
            ok = n.optBoolean("ok");
        }
        if (!ok) {
            Util.log("新建官网对话未成功（tried=" + n.optString("tried", "") + "），兜底重载官网首页");
            WebHost.gotoNewChatHome();
            return false;
        }
        synchronized (ctxLock) {
            sTrackedSessionId = "";
            sSessionTokens = 0;
            sContextInfo = "新会话 · 0";
        }
        return true;
    }

    /** 恢复（打开）指定官网会话：导航到 /a/chat/s/<sid>，等页面就绪且 URL 上的 sid 对上。 */
    private static boolean resumeSession(String sid) {
        synchronized (switchLock) { return resumeSessionLocked(sid); }
    }

    private static boolean resumeSessionLocked(String sid) {
        if (sid == null || sid.isEmpty()) return false;
        if (WebHost.get() == null) return false;
        if (sid.equals(WebHost.currentSessionId()) && WebHost.isReady()) {
            restoreSessionUsage(sid);
            asyncRefreshOfficialUsage(sid);
            return true;
        }
        WebHost.loadUrl("https://chat.deepseek.com/a/chat/s/" + sid);
        long t0 = System.currentTimeMillis();
        while (System.currentTimeMillis() - t0 < 20000) {
            try { Thread.sleep(250); } catch (InterruptedException e) { return false; }
            if (!WebHost.isReady()) continue;
            if (!sid.equals(WebHost.currentSessionId())) continue;
            try {
                JSONObject st = DeepSeekController.get().evalState();
                String gotSid = st.optString("sid", "");
                if (st.optBoolean("ready", false) && gotSid.equals(sid)) {
                    DeepSeekController.get().probe();
                    restoreSessionUsage(sid);
                    asyncRefreshOfficialUsage(sid);
                    return true;
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    /** 前端当前对话模式 ↔ 控制面板「无状态模式」开关同步：开(full)=全量模式，关(incremental)=增量模式。
     *  说明：AI Chat 的每个本机请求都会显式带 ds_mode，不依赖这个 pref；它只用于控制面板开关的显示与
     *  旧客户端 / 其它 OpenAI 客户端走「无 ds_mode」兼容路径时的默认行为。 */
    public static void syncBindMode(Context ctx, boolean fullMode) {
        if (ctx == null) { ApiService s = sInstance; if (s != null) ctx = s; }
        if (ctx == null) ctx = sCtx;
        if (ctx == null) return;
        try {
            android.content.SharedPreferences sp = Util.prefs(ctx);
            boolean cur = sp.getBoolean("stateless", true);
            android.content.SharedPreferences.Editor ed = sp.edit();
            if (sp.contains("stateless_before_bind")) ed.remove("stateless_before_bind");
            if (cur != fullMode) ed.putBoolean("stateless", fullMode);
            ed.apply();
        } catch (Throwable ignored) {}
    }

    /** 供前端按 sid 读取记住的累计用量（上下文展示用）。 */
    public static long tokensForSidPublic(String sid) {
        try { return tokensForSid(sid == null ? "" : sid); } catch (Throwable t) { return 0L; }
    }

    /** 在页面上下文里探测某条官网会话（官方历史接口）：返回 {state, tokens, code}；失败/超时返回 {}。 */
    private static JSONObject probeSessionViaPage(String sid) {
        JSONObject out = new JSONObject();
        if (sid == null || sid.isEmpty() || WebHost.get() == null) return out;
        try {
            DeepSeekController.get().evalRaw("window.DSKB && DSKB.requestProbe && DSKB.requestProbe(" + JSONObject.quote(sid) + ")", 1500);
        } catch (Throwable ignored) {}
        long t0 = System.currentTimeMillis();
        while (System.currentTimeMillis() - t0 < 6000) {
            try {
                String s = DeepSeekController.get().evalRaw(
                        "((window.DSKB && DSKB.probeResult) ? DSKB.probeResult(" + JSONObject.quote(sid) + ") : '')", 1500);
                if (s != null && !s.isEmpty()) {
                    JSONObject o = new JSONObject(s);
                    String st = o.optString("state", "");
                    if (!st.isEmpty() && !"pending".equals(st)) return o;
                }
            } catch (Throwable ignored) {}
            try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return out;
    }

    /** 用官方累计用量（history_messages 的 accumulated_token_usage）校准本地记忆；force=true 忽略节流。 */
    private static long refreshOfficialUsage(String sid, boolean force) {
        if (sid == null || sid.isEmpty()) return 0;
        long now = System.currentTimeMillis();
        Long last = sUsageProbeAt.get(sid);
        if (last != null && now - last < (force ? 800L : 12000L)) return tokensForSid(sid);
        sUsageProbeAt.put(sid, now);
        JSONObject r = probeSessionViaPage(sid);
        String st = r == null ? "" : r.optString("state", "");
        if (!st.isEmpty()) sProbeState.put(sid, st);
        if ("ok".equals(st)) {
            if (sid.equals(sLostSid)) sLostSid = "";
            long tok = r.optLong("tokens", 0L);
            if (tok > 0) {
                rememberTokens(sid, tok);
                synchronized (ctxLock) {
                    if (sid.equals(sTrackedSessionId)) {
                        sSessionTokens = tok;
                        long lim = contextLimitTokens();
                        sContextInfo = fmtTokens(tok) + " / " + fmtTokens(lim) + "（" + (lim > 0 ? tok * 100 / lim : 0) + "%）";
                    }
                }
                if (sid.equals(sBoundSessionId)) sBoundLost = false;
            }
            return tok > 0 ? tok : tokensForSid(sid);
        }
        if ("lost".equals(st) || "unauth".equals(st)) {
            sLostSid = sid;
            if (sid.equals(sBoundSessionId)) sBoundLost = true;
        }
        return tokensForSid(sid);
    }

    /** 前端按需刷新某条绑定会话的官方用量/状态（后台线程，不阻塞）。 */
    public static void asyncRefreshOfficialUsage(final String sid) {
        if (sid == null || sid.isEmpty() || WebHost.get() == null) return;
        // force=true（内部仍有 800ms 防抖）：切对话 / 打开绑定对话时立刻校准官方累计用量
        new Thread(() -> { try { refreshOfficialUsage(sid, true); } catch (Throwable ignored) {} }, "ds-usage-probe").start();
    }

    /** 把某个官网会话的累计用量恢复到跟踪状态（按 sid 从本地记忆里取）。 */
    private static void restoreSessionUsage(String sid) {
        synchronized (ctxLock) {
            sTrackedSessionId = sid == null ? "" : sid;
            sSessionTokens = tokensForSid(sTrackedSessionId);
            long lim = contextLimitTokens();
            sContextInfo = (sSessionTokens <= 0L) ? "新会话 · 0"
                    : (fmtTokens(sSessionTokens) + " / " + fmtTokens(lim) + "（" + (lim > 0 ? sSessionTokens * 100 / lim : 0) + "%）");
        }
    }

    /** 会话绑定状态快照（前端上下文用量展示 / 解绑判断用）。 */
    public static String sessionStateJson() {
        try {
            JSONObject o = new JSONObject();
            long used, lim; String sid;
            synchronized (ctxLock) { used = sSessionTokens; lim = contextLimitTokens(); sid = sTrackedSessionId; }
            o.put("sid", sid);
            o.put("bound", sBoundSessionId);
            o.put("tokens", used);
            o.put("limit", lim);
            o.put("pct", lim > 0 ? Math.min(100, used * 100 / lim) : 0);
            o.put("switching", sSwitching);
            o.put("boundLost", sBoundLost);
            o.put("lostSid", sLostSid);
            o.put("ready", WebHost.isReady());
            o.put("pageSid", WebHost.currentSessionId());
            return o.toString();
        } catch (Throwable t) { return "{}"; }
    }

    /** 自动轮换：上下文达阈值时点击「新建对话」（旧会话不自动删除，由用户自行处理）。 */
    private void rotateSession() {
        chatExec.submit(() -> {
            lockWeb();
            try {
                boolean ok = newChatWithFallback();
                Util.log("自动新建对话: " + (ok ? "成功" : "失败"));
            } catch (Exception e) {
                Util.log("自动新建对话异常: " + e.getMessage());
            } finally {
                unlockWeb();
            }
            updateNotification();
        });
    }

    /* ================= HTTP 路由 ================= */

    /* ---- DeepSeek 网页占用锁：系统调用网页自动化期间锁住页面，避免和用户手动点击冲突 ---- */
    private static final java.util.concurrent.atomic.AtomicInteger sWebLockRef = new java.util.concurrent.atomic.AtomicInteger(0);
    public static void lockWeb() {
        try { if (sWebLockRef.incrementAndGet() == 1) WebHost.setWebLocked(true); } catch (Throwable ignored) {}
    }
    public static void unlockWeb() {
        try {
            int n = sWebLockRef.decrementAndGet();
            if (n <= 0) { sWebLockRef.set(0); WebHost.setWebLocked(false); }
        } catch (Throwable ignored) {}
    }

    private void route(HttpBridgeServer.Request req, HttpBridgeServer.Response res) throws Exception {
        String p = req.path;
        lastPingOk = System.currentTimeMillis();
        if ("/".equals(p) || "/health".equals(p) || "/v1".equals(p) || "/v1/".equals(p)) { health(res); return; }
        if ("/v1/models".equals(p) || "/models".equals(p)) {
            if (!auth(req, res)) return;
            res.sendJson(OpenAiAdapter.modelsList().toString());
            return;
        }
        if ("/api/openai-proxy".equals(p)) {
            OpenAiProxy.handle(req, res);
            return;
        }
        if ("/api/http".equals(p)) {
            HttpTool.handle(req, res);
            return;
        }
        if (p.startsWith("/app/") || "/app".equals(p) || "/app/index.html".equals(p)) {
            serveApp(p, res);
            return;
        }
        if ("/v1/chat/completions".equals(p) || "/chat/completions".equals(p) || "/v1/completions".equals(p)) {
            if (!auth(req, res)) return;
            if (!"POST".equals(req.method)) { res.sendJson(405, errJson("Method not allowed", "invalid_request_error")); return; }
            handleChat(req, res);
            return;
        }
        res.sendJson(404, errJson("Not found: " + p, "invalid_request_error"));
    }

    /** 托管内置前端（assets/web），让页面与本地 API 同源，省掉 CORS 与混合内容问题。 */
    private void serveApp(String path, HttpBridgeServer.Response res) throws Exception {
        String rel = path.startsWith("/app") ? path.substring(4) : path;
        if (rel.isEmpty() || "/".equals(rel)) rel = "/index.html";
        if (rel.contains("..")) { res.sendJson(400, errJson("Bad path", "invalid_request_error")); return; }
        String asset = "web" + rel;
        byte[] data;
        try {
            java.io.InputStream in = getAssets().open(asset);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            data = bo.toByteArray();
        } catch (Exception e) {
            // 单页应用：找不到的路径回退到 index.html
            if (rel.indexOf('.') > 0) { res.sendJson(404, errJson("Not found: " + path, "invalid_request_error")); return; }
            java.io.InputStream in = getAssets().open("web/index.html");
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            data = bo.toByteArray();
        }
        res.sendBytes(200, mimeOf(rel), data, false);
    }

    private static String mimeOf(String p) {
        String s = p.toLowerCase();
        if (s.endsWith(".html")) return "text/html; charset=utf-8";
        if (s.endsWith(".css")) return "text/css; charset=utf-8";
        if (s.endsWith(".js") || s.endsWith(".mjs")) return "application/javascript; charset=utf-8";
        if (s.endsWith(".json")) return "application/json; charset=utf-8";
        if (s.endsWith(".png")) return "image/png";
        if (s.endsWith(".jpg") || s.endsWith(".jpeg")) return "image/jpeg";
        if (s.endsWith(".webp")) return "image/webp";
        if (s.endsWith(".svg")) return "image/svg+xml";
        if (s.endsWith(".ico")) return "image/x-icon";
        if (s.endsWith(".woff2")) return "font/woff2";
        if (s.endsWith(".woff")) return "font/woff";
        return "application/octet-stream";
    }

    private void health(HttpBridgeServer.Response res) throws Exception {
        JSONObject o = new JSONObject();
        o.put("status", "ok");
        o.put("service", "deepseek-web-api");
        o.put("running", serviceRunning);
        o.put("page_ready", WebHost.isReady());
        o.put("bridge_attached", DeepSeekController.get().isAttached());
        o.put("logged_in", lastProbeLoggedIn);
        o.put("inflight", inflight.get());
        o.put("total_calls", totalCalls.get());
        o.put("ok_calls", okCalls.get());
        o.put("endpoint", "http://127.0.0.1:" + port() + "/v1");
        o.put("prompt_limit_chars", maxPromptChars());
        boolean lan = Util.prefs(this).getBoolean("lan_enabled", false);
        o.put("lan_enabled", lan);
        o.put("lan_url", lan && !Util.lanIp().isEmpty() ? "http://" + Util.lanIp() + ":" + port() + "/v1" : "");
        res.sendJson(o.toString());
    }

    private boolean auth(HttpBridgeServer.Request req, HttpBridgeServer.Response res) throws Exception {
        String key = apiKey();
        if (key == null || key.isEmpty()) return true;
        String got = req.bearer();
        if (key.equals(got)) return true;
        res.sendJson(401, errJson("Incorrect API key provided.", "invalid_request_error"));
        return false;
    }

    /* ================= 聊天补全 ================= */

    private void handleChat(final HttpBridgeServer.Request req, final HttpBridgeServer.Response res) {
        JSONObject body;
        try { body = new JSONObject(req.body == null ? "{}" : req.body); }
        catch (Exception e) { try { res.sendJson(400, errJson("Invalid JSON body", "invalid_request_error")); } catch (Exception ignored) {} return; }

        if (!DeepSeekController.get().isAttached()) {
            try { res.sendJson(503, errJson("网页桥未就绪：请保持 App 运行并在「对话页」登录 DeepSeek 官网。", "server_error")); } catch (Exception ignored) {}
            return;
        }

        final String model = body.optString("model", "deepseek");
        final boolean stream = body.optBoolean("stream", false);
        // ===== 本机会话模式（AI Chat 前端统一模型）=====
        //   ds_mode = "full"        全量模式（控制面板「无状态模式」开）：每轮发送完整历史（单次上限约 4 万字符），同一条绑定官网会话里发，
        //                           不依赖服务端上下文、不需要回填；换绑时机 = 首次 / 总结 / 清空 / 失效 / 模式切换 / 官网用量达阈值
        //   ds_mode = "incremental" 增量模式（控制面板「无状态模式」关）：固定一条官网会话；ds_session_id 为空=种子（完整上下文），非空=增量（只发新增量）
        //   两种模式都绑定一条官网会话（ds_session_id）；区别只是 PromptBuilder 发全量还是增量，以及换绑时机。
        //   兼容旧客户端：没有 ds_mode 时按旧的 ds_session_bind / stateless 开关处理
        final boolean freshSession = body.optBoolean("ds_fresh_session", false);   // 总结分块 / 后台请求：先确保在空白官网会话里再发
        final boolean summaryMode = body.optBoolean("ds_summary_mode", false);     // 总结请求：放宽单次提示词上限
        final String modeRaw = body.optString("ds_mode", "").trim();
        final boolean explicitFull = "full".equals(modeRaw);
        final boolean explicitInc = "incremental".equals(modeRaw);
        final String legacyBind = body.optString("ds_session_bind", "").trim();
        final boolean legacyBound = !explicitFull && !explicitInc && !legacyBind.isEmpty();
        final boolean incManaged = explicitInc || legacyBound;      // 由本服务管理官网会话的增量模式
        final boolean fullManaged = explicitFull;                   // 由本服务管理官网会话的全量模式
        final String bindRaw = (explicitInc || explicitFull) ? body.optString("ds_session_id", "").trim() : legacyBind;
        final boolean bindPending = (incManaged || fullManaged) && (bindRaw.isEmpty() || "pending".equals(bindRaw));
        final String bindSid = bindPending ? "" : bindRaw;
        final boolean bindMode = incManaged;
        // PromptBuilder 的 stateless 参数语义 = 「完整上下文」：
        //   全量模式 / 增量种子 → true；增量已落定 → false（只发增量）；旧客户端 → 沿用控制面板 stateless 开关
        final boolean stateless = fullManaged ? true
                : incManaged ? bindPending
                : Util.prefs(this).getBoolean("stateless", true);
        final String modeTag = fullManaged ? "full" : (incManaged ? "incremental" : "legacy");
        // 控制面板「搜索策略」默认开启：交给 DeepSeek 网页自带的联网搜索（服务端完成）
        final boolean webSearchOn = "on".equals(Util.prefs(this).getString("search_mode", "on"));
        // 前端（AI Chat）已在系统提示词里提供本机内置联网能力说明时，不再注入旧的内置 WEB_SEARCH_NOTE，避免两份描述重复
        final boolean noSearchPrompt = body.optBoolean("ds_no_search_prompt", false);

        // 增量模式（种子 / 增量）与总结请求：官网会话容量远大于本机 4 万字符单次上限，放宽到 22 万字符；
        // 全量模式：严格按本机单次发送上限（约 4 万字符），因为它的「上下文」口径就是 DeepSeek 单次会话的发送上限
        // 单次发送上限统一按「单次输入上限（字符）」配置（默认 40000，对齐官网当前约 4 万字上限）；
        // 旧的增量种子 / 总结放宽到 22 万字的口径已移除，避免长历史种子被官网直接拒绝。
        final int promptCap = maxPromptChars();
        final PromptBuilder.Result pb;
        try { pb = PromptBuilder.build(body, stateless, promptCap, maxRefImages(), webSearchOn && !noSearchPrompt); }
        catch (Exception e) { try { res.sendJson(400, errJson("Bad request: " + e.getMessage(), "invalid_request_error")); } catch (Exception ignored) {} return; }

        // 上限保护提示（超长 prompt 中段截断 / 图片附件超出数量上限只保留最近 N 张）
        if (pb.truncated) Util.log("prompt 超长，已中段截断：省略约 " + pb.omittedChars + " 字符（保留系统指令与最近对话）");
        if (pb.omittedImages > 0) Util.log("附件图片超出上限，已略过最早 " + pb.omittedImages + " 张（本次只带 " + pb.attachments.size() + " 张）");

        if (!pb.toolNames.isEmpty()) sLastToolNames = new java.util.LinkedHashSet<>(pb.toolNames);
        final java.util.Set<String> toolNames = pb.toolNames.isEmpty() ? sLastToolNames : new java.util.LinkedHashSet<>(pb.toolNames);
        // 工具声明的 JSON Schema：用于按类型归一化参数（声明为 string 的参数不得传对象/数组）
        final JSONArray toolDefs = body.optJSONArray("tools");

        if (pb.text.trim().isEmpty() && pb.attachments.isEmpty()) {
            try { res.sendJson(400, errJson("messages 为空", "invalid_request_error")); } catch (Exception ignored) {}
            return;
        }

        // 思考/搜索策略
        String thinking = Util.prefs(this).getString("thinking_mode", "on");
        String search = Util.prefs(this).getString("search_mode", "on");
        String re = body.optString("reasoning_effort", "");
        if ("none".equalsIgnoreCase(re)) thinking = "off";
        else if (!re.isEmpty()) thinking = "on";
        else if (model.toLowerCase().contains("reasoner") || model.toLowerCase().contains("think")) thinking = "on";
        DeepSeekController.get().configure(thinking, search);

        inflight.incrementAndGet();
        totalCalls.incrementAndGet();
        final long t0 = System.currentTimeMillis();
        updateNotification();

        chatExec.submit(() -> {
            lockWeb();
            try {
                // ① 需要空白官网会话的请求：
                //    · 总结 / 后台请求（freshSession）：每次换一块空白会话，不占用 / 不污染原绑定会话
                //    · 首次建立绑定（bindPending：全量 / 增量模式还没有 sid）：种子请求必须落在空白会话里
                if (freshSession || bindPending) {
                    boolean blank = false;
                    try {
                        if (WebHost.isReady() && WebHost.currentSessionId().isEmpty()) {
                            blank = DeepSeekController.get().evalState().optBoolean("ready", false);
                        }
                    } catch (Throwable ignored) {}
                    if (!blank) {
                        synchronized (switchLock) {
                            if (bindPending) { sBoundSessionId = ""; sBoundLost = false; }
                            blank = newChatWithFallbackLocked();
                        }
                        Util.log((freshSession ? "总结/后台请求" : (fullManaged ? "全量模式首次" : "增量模式种子")) + "：准备空白官网会话 " + (blank ? "ok" : "未确认（继续尝试发送）"));
                    }
                } else if ((incManaged || fullManaged) && !bindSid.isEmpty()) {
                    // ② 两种模式都已绑定 sid：先把页面切到 / 确认在该官网会话上（全量发完整历史，增量发新增量）
                    if (!bindSid.equals(sBoundSessionId)) { sBoundSessionId = bindSid; sBoundLost = false; sLostSid = ""; }
                    boolean resumed = bindSid.equals(WebHost.currentSessionId()) && WebHost.isReady();
                    if (!resumed) resumed = resumeSession(bindSid);
                    // 发送前必须向官网核对这条会话在当前登录账号下是否仍然存在：
                    // 手动切换账号后页面 URL 仍能打开旧会话（resume 看似成功），但历史接口会返回空/错误；
                    // 官网里删掉会话也是同样表现。必须识别出来让前端在新官网会话里重建上下文，绝不能继续发送拿到空回复。
                    JSONObject pr = probeSessionViaPage(bindSid);
                    String pst = pr == null ? "" : pr.optString("state", "");
                    if (!pst.isEmpty()) sProbeState.put(bindSid, pst);
                    Util.log("绑定会话校验(" + shortId(bindSid) + ") 恢复=" + resumed + " 页面探测=" + pst + " code=" + (pr == null ? "" : pr.optString("code")));
                    if ("lost".equals(pst) || "unauth".equals(pst)) {
                        sBoundLost = true;
                        sLostSid = bindSid;
                        String msg = "BOUND_SESSION_LOST:本机绑定的官网会话已失效（在官网被删除或当前登录账号无权访问）：请重试，AI Chat 会在新的官网会话里带上系统设定＋摘要＋近期历史自动重建";
                        res.sendJson(400, errJson(msg, "bound_session_lost"));
                        lastCallInfo = "绑定会话已失效";
                        return;
                    }
                    if (!resumed) Util.log("绑定会话恢复未完成(" + shortId(bindSid) + ")，页面探测=" + pst + "，直接尝试发送");
                    if ("ok".equals(pst)) {
                        if (bindSid.equals(sLostSid)) sLostSid = "";
                        long tokProbe = pr == null ? 0L : pr.optLong("tokens", 0L);
                        if (tokProbe > 0) {
                            rememberTokens(bindSid, tokProbe);
                            synchronized (ctxLock) {
                                if (bindSid.equals(sTrackedSessionId)) {
                                    sSessionTokens = tokProbe;
                                    long lim = contextLimitTokens();
                                    sContextInfo = fmtTokens(tokProbe) + " / " + fmtTokens(lim) + "（" + (lim > 0 ? tokProbe * 100 / lim : 0) + "%）";
                                }
                            }
                            if (bindSid.equals(sBoundSessionId)) sBoundLost = false;
                        }
                    }
                    // 发送前用官方累计用量校准一次（节流），避免本地估算漂移导致展示/上限判断不准
                    refreshOfficialUsage(bindSid, false);
                    long usedNow, limNow;
                    synchronized (ctxLock) { usedNow = sSessionTokens; limNow = contextLimitTokens(); }
                    if (limNow > 0 && usedNow * 100 / limNow >= 98) {
                        if (incManaged) {
                            String msg = "增量模式的官网会话上下文已满（" + (usedNow * 100 / limNow) + "%）：请先总结对话（会自动切换到新的官网会话）后再继续";
                            res.sendJson(400, errJson(msg, "context_length_exceeded"));
                            lastCallInfo = "增量会话已满";
                            return;
                        }
                        // 全量模式：官方会话快满了 → 直接换一条空白官网会话（本轮仍是完整历史，不依赖旧会话上下文）
                        synchronized (switchLock) {
                            sBoundSessionId = "";
                            sBoundLost = false;
                            boolean okBlank = newChatWithFallbackLocked();
                            Util.log("全量模式：官网会话用量 " + (usedNow * 100 / limNow) + "% → 自动换到新官网会话 " + (okBlank ? "ok" : "未确认"));
                        }
                    }
                }
                // 附件：逐个注入官网，等待上传/解析
                for (PromptBuilder.Attachment a : pb.attachments) {
                    JSONObject r = DeepSeekController.get().attachFile(a.name, a.mime, a.base64, 150);
                    if (!r.optBoolean("ok")) Util.log("附件挂载失败: " + a.name + " " + r.optString("error"));
                }
                if (stream) runStream(model, pb, res, toolNames, toolDefs, modeTag);
                else runBlocking(model, pb, res, toolNames, toolDefs, modeTag);
                long cost = System.currentTimeMillis() - t0;
                okCalls.incrementAndGet();
                lastCallInfo = "成功 · " + (cost / 1000.0) + "s · " + (pb.attachments.size() > 0 ? pb.attachments.size() + "附件 · " : "");
            } catch (Exception e) {
                Util.log("chat 处理异常: " + e.getMessage());
                lastCallInfo = "异常: " + e.getMessage();
                try { res.sendJson(500, errJson(e.getMessage(), "server_error")); } catch (Exception ignored) {}
            } finally {
                if (!stream) { try { res.close(); } catch (Exception ignored) {} }
                inflight.decrementAndGet();
                unlockWeb();
                updateNotification();
            }
        });
    }

    /** 剥离 DeepSeek 联网搜索正文里的 [reference:N] / [citation:N] 来源标记（前端不做来源跳转） */
    public static String stripCiteMarkers(String content) {
        if (content == null || content.isEmpty()) return content;
        if (content.indexOf("[reference:") < 0 && content.indexOf("[citation:") < 0) return content;
        try {
            return content.replaceAll("\\s*\\[(?:citation|reference):\\d+\\]", "");
        } catch (Throwable t) {
            return content;
        }
    }

    /** 响应元信息：recalled=本轮是否被防撤回拦截；session_id=本轮实际所在的官网会话；mode=full / incremental / legacy */
    private static JSONObject buildMeta(JSONObject r, String modeTag) { return buildMeta(r, modeTag, false); }
    private static JSONObject buildMeta(JSONObject r, String modeTag, boolean error) {
        JSONObject m = new JSONObject();
        try {
            m.put("recalled", r != null && r.optBoolean("recalled"));
            String sid = r == null ? "" : r.optString("sessionId", "");
            if (sid.isEmpty()) { try { sid = WebHost.currentSessionId(); } catch (Throwable ignored) {} }
            m.put("session_id", sid == null ? "" : sid);
            m.put("mode", modeTag == null ? "" : modeTag);
            m.put("error", error);
        } catch (Exception ignored) {}
        return m;
    }

    private void runBlocking(String model, PromptBuilder.Result pb, HttpBridgeServer.Response res,
                             java.util.Set<String> toolNames, JSONArray toolDefs, String modeTag) throws Exception {
        final boolean bindMode = "incremental".equals(modeTag);
        int timeout = Util.prefs(this).getInt("timeout", 300);
        JSONObject r = DeepSeekController.get().sendPrompt(pb.text, null, timeout);
        String thinking = r.optString("thinking");
        String content = stripCiteMarkers(r.optString("content"));

        // 上下文超限 / 附件数量超限 → 自动新开对话并重试一次（此时还没写任何响应，重试是安全的）
        String err0 = r.optString("error", "");
        boolean hitLimit = lookContextLimit(err0) || lookContextLimitText(content, thinking);
        boolean hitRef = lookTooManyRefFiles(err0);
        if (hitLimit || hitRef) {
            if (bindMode) {
                Util.log((hitRef ? "会话命中附件数量上限" : "上下文过长") + "（incremental）→ 不自动新开对话，返回错误");
                res.sendJson(400, errJson("增量模式的官网会话" + (hitRef ? "附件过多" : "上下文已满") + "：请先总结对话（会自动切换到新的官网会话）后再继续", "context_length_exceeded"));
                lastCallInfo = "绑定会话已满";
                return;
            }
            Util.log((hitRef ? "命中附件数量上限" : "命中上下文上限") + " → 自动新开对话并重试（" + (err0.isEmpty() ? content : err0) + "）");
            JSONObject nc = DeepSeekController.get().newChat();
            if (nc.optBoolean("ok")) { try { Thread.sleep(500); } catch (InterruptedException ignored) {} }
            r = DeepSeekController.get().sendPrompt(pb.text, null, timeout);
            thinking = r.optString("thinking");
            content = stripCiteMarkers(r.optString("content"));
        }

        if (content.isEmpty() && thinking.isEmpty()) {
            String err = r.optString("error", "EMPTY");
            res.sendJson(502, errJson("DeepSeek 未返回内容: " + err, "server_error"));
            lastCallInfo = "失败: " + err;
            return;
        }
        OpenAiAdapter.ChatResult cr = OpenAiAdapter.process(thinking, content, toolNames, toolDefs);
        String id = OpenAiAdapter.newId();
        long created = System.currentTimeMillis() / 1000;
        JSONObject out = OpenAiAdapter.buildCompletion(id, model, created, cr.thinking, cr.content, cr.toolCalls,
                cr.finishReason, OpenAiAdapter.estTokens(pb.text), OpenAiAdapter.estTokens(cr.content + cr.thinking));
        try { out.put("ds_meta", buildMeta(r, modeTag)); } catch (Exception ignored) {}
        res.sendJson(out.toString());
        lastCallInfo = "成功 · " + (cr.toolCalls != null ? "工具调用" : cr.content.length() + "字")
                + (r.optBoolean("recalled") ? " · 防撤回" : "");
        afterReply(r, pb.text, !"legacy".equals(modeTag));
    }

    /* ================= 流式 ================= */

    private static final int HOLD = 32;

    private void runStream(String model, PromptBuilder.Result pb, HttpBridgeServer.Response res, final java.util.Set<String> toolNames, final JSONArray toolDefs, final String modeTag) {
        final boolean bindMode = "incremental".equals(modeTag);
        int timeout = Util.prefs(this).getInt("timeout", 300);
        final String id = OpenAiAdapter.newId();
        final long created = System.currentTimeMillis() / 1000;

        final Object lock = new Object();
        final int[] lastTh = {0};
        final int[] emitted = {0};
        final boolean[] toolMode = {false};
        final boolean[] finished = {false};

        try { res.startSse(); } catch (Exception e) { return; }
        // 角色首帧
        writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, roleDelta(), null));
        // 心跳保活
        final ScheduledFuture<?>[] ping = new ScheduledFuture<?>[1];
        ping[0] = pingExec.scheduleAtFixedRate(() -> {
            synchronized (lock) { try { res.sseComment("ping"); } catch (Exception ignored) {} }
        }, 15, 15, TimeUnit.SECONDS);

        // 流式回复期间持续锁住 DeepSeek 网页，直到流结束（onFinish / 超时收尾）才释放
        final boolean[] webReleased = {false};
        lockWeb();
        DeepSeekController.get().sendPromptStream(pb.text, null, timeout, new DeepSeekController.StreamListener() {
            @Override public void onDelta(String th, String ct, boolean recalled) {
                synchronized (lock) {
                    if (finished[0]) return;
                    try {
                        if (th.length() > lastTh[0]) {
                            String piece = th.substring(lastTh[0]);
                            lastTh[0] = th.length();
                            writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, delta("reasoning_content", piece), null));
                        }
                        if (toolMode[0]) { /* 工具块，静默缓冲，结束时统一下发 */ }
                        else {
                            // 只要出现工具标记信号（宽窄变体、孤立残片都算），就停在标记之前，
                            // 绝不让标记或残片上屏（旧实现只认精确 <|tool_calls_begin|>）。
                            int safe = ToolMarkup.safeEmitEnd(ct, HOLD);
                            if (safe > emitted[0]) {
                                writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, delta("content", ct.substring(emitted[0], safe)), null));
                                emitted[0] = safe;
                            }
                            if (ToolMarkup.earliestSignal(ct) >= 0) toolMode[0] = true;
                        }
                    } catch (Exception ignored) {}
                }
            }

            @Override public void onFinish(JSONObject r) {
                try {
                synchronized (lock) {
                    if (finished[0]) return;
                    finished[0] = true;
                    if (ping[0] != null) ping[0].cancel(false);
                    try {
                        // 注意：流式期间 emitted 记录的是「原始正文」的字符下标（含 [reference:N] 标记），
                        // 收尾补发尾段时必须拿原始正文比长度；用剥离后的 content 去比会把最后一段吞掉。
                        String rawContent = r.optString("content");
                        String content = stripCiteMarkers(rawContent);
                        boolean ok = r.optBoolean("ok") || !content.isEmpty() || !r.optString("thinking").isEmpty();
                        if (!ok) {
                            String errStr = r.optString("error", "UNKNOWN");
                            if (bindMode && lookContextLimit(errStr)) {
                                errStr = "增量模式的官网会话上下文已满：请先总结对话（会自动切换到新的官网会话）后再继续";
                            } else if (lookContextLimit(errStr)) {
                                errStr = "上下文过长或官网会话已满：" + errStr;
                            }
                            if ("TIMEOUT".equals(errStr) && emitted[0] > 0) {
                                // 上游超时但已经输出了一部分：保留正文直接收尾，别在末尾追加一行 [错误]
                                Util.log("上游超时，已输出 " + emitted[0] + " 字，直接收尾");
                            } else {
                                // 错误：发一条错误内容后正常收尾
                                writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, delta("content", "\n[错误] " + errStr), null));
                            }
                            writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, emptyDelta(), "stop"));
                            try {
                                JSONObject mwrap = new JSONObject();
                                mwrap.put("ds_meta", buildMeta(r, modeTag, true));
                                writeChunk(res, lock, mwrap.toString());
                            } catch (Exception ignored) {}
                            finishSse(res, lock);
                            lastCallInfo = "失败: " + errStr;
                            return;
                        }
                        OpenAiAdapter.ChatResult cr = OpenAiAdapter.process(r.optString("thinking"), content, toolNames, toolDefs);
                        if (cr.toolCalls != null && cr.toolCalls.length() > 0) {
                            // 工具调用：content 中标签之前若还有未下发正文，先补发
                            String before = cr.content;
                            JSONArray tcs = OpenAiAdapter.toOpenAiToolCalls(cr.toolCalls);
                            for (int i = 0; i < tcs.length(); i++) {
                                JSONObject tc = tcs.optJSONObject(i);
                                JSONObject d = new JSONObject();
                                JSONArray arr = new JSONArray();
                                JSONObject item = new JSONObject();
                                try {
                                    item.put("index", i);
                                    item.put("id", tc.optString("id"));
                                    item.put("type", "function");
                                    item.put("function", tc.optJSONObject("function"));
                                } catch (Exception ignored) {}
                                arr.put(item);
                                d.put("tool_calls", arr);
                                writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, d, null));
                            }
                            writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, emptyDelta(), "tool_calls"));
                            lastCallInfo = "成功 · 工具调用 x" + tcs.length();
                        } else {
                            // 非有效工具调用：补发剩余正文。**必须先剥掉标记残片**，
                            // 否则「静默期之后」的残片会在这里逃逸成正文。
                            String tailText = rawContent.length() > emitted[0] ? rawContent.substring(emitted[0]) : "";
                            tailText = ToolMarkup.stripStray(stripCiteMarkers(tailText));
                            if (!tailText.isEmpty()) {
                                writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, delta("content", tailText), null));
                            }
                            if (toolMode[0]) Util.log("检测到标记但非有效工具调用，已按正文输出（残片已剥离）");
                            writeChunk(res, lock, OpenAiAdapter.chunk(id, model, created, emptyDelta(), "stop"));
                            lastCallInfo = "成功 · " + content.length() + "字" + (r.optBoolean("recalled") ? " · 防撤回" : "");
                        }
                        try {
                            JSONObject mwrap = new JSONObject();
                            mwrap.put("ds_meta", buildMeta(r, modeTag));
                            writeChunk(res, lock, mwrap.toString());
                        } catch (Exception ignored) {}
                        afterReply(r, pb.text, !"legacy".equals(modeTag));
                        finishSse(res, lock);
                    } catch (Exception e) {
                        Util.log("流式收尾异常: " + e.getMessage());
                        try { finishSse(res, lock); } catch (Exception ignored) {}
                    }
                }
                } finally {
                    // 无论成功失败/超时，onFinish 只解锁一次（释放流式阶段持有的网页锁）
                    synchronized (lock) {
                        if (!webReleased[0]) { webReleased[0] = true; unlockWeb(); }
                    }
                }
            }
        });
        if (!webReleased[0]) {
            // sendPromptStream 在同步阶段就失败（未进入监听）时也要释放
            try {
                if (WebHost.get() == null || !DeepSeekController.get().isAttached()) {
                    synchronized (lock) { if (!webReleased[0]) { webReleased[0] = true; unlockWeb(); } }
                }
            } catch (Throwable ignored) {}
        }
    }

    private void finishSse(HttpBridgeServer.Response res, Object lock) {
        synchronized (lock) {
            try { res.sseData("[DONE]"); } catch (Exception ignored) {}
            try { res.endChunked(); } catch (Exception ignored) {}
            try { res.close(); } catch (Exception ignored) {}
        }
    }

    private void writeChunk(HttpBridgeServer.Response res, Object lock, String json) {
        synchronized (lock) {
            try { res.sseData(json); } catch (Exception ignored) {}
        }
    }

    private static JSONObject roleDelta() {
        JSONObject d = new JSONObject();
        try { d.put("role", "assistant"); d.put("content", ""); } catch (Exception ignored) {}
        return d;
    }
    private static JSONObject emptyDelta() { return new JSONObject(); }
    private static JSONObject delta(String key, String value) {
        JSONObject d = new JSONObject();
        try { d.put(key, value); } catch (Exception ignored) {}
        return d;
    }

    private static String errJson(String msg, String type) {
        JSONObject e = new JSONObject();
        try {
            JSONObject err = new JSONObject();
            err.put("message", msg);
            err.put("type", type);
            err.put("code", type);
            e.put("error", err);
        } catch (Exception ignored) {}
        return e.toString();
    }

    /* ================= 配置 ================= */

    private int port() {
        SharedPreferences sp = Util.prefs(this);
        int p = sp.getInt("port_active", 0);
        if (p > 0) return p;
        return sp.getInt("port", 8787);
    }
    private String apiKey() { return Util.prefs(this).getString("api_key", "sk-deepseek"); }

    /* ================= 通知 ================= */

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "DeepSeek API 桥", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void startForegroundCompat() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            int types = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    | android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            try {
                startForeground(NOTIF_ID, n, types);
            } catch (SecurityException e) {
                // manifest 缺声明/权限时回退，绝不因前台类型导致启动失败
                Util.log("specialUse 前台失败，回退 dataSync: " + e.getMessage());
                startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            }
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, 1);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) {}
        // 悬浮球动效跟随「是否有请求进行中」
        final FloatingBallView bv = ballView;
        if (bv != null) {
            final boolean busy = inflight.get() > 0;
            bv.post(new Runnable() { @Override public void run() { bv.setBusy(busy); } });
        }
    }

    /* ================= 悬浮球 ================= */

    private volatile FloatingBallView ballView;

    /** 是否允许悬浮窗（Android 6+ 需用户授权 SYSTEM_ALERT_WINDOW）。 */
    public static boolean canOverlay(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        return android.provider.Settings.canDrawOverlays(ctx);
    }

    private void maybeShowFloatingBall() {
        if (ballView != null) return;
        if (!Util.prefs(this).getBoolean("floating_ball", false)) return;
        if (!canOverlay(this)) { Util.log("悬浮球：缺少悬浮窗权限，已跳过"); return; }
        try {
            ballView = new FloatingBallView(this, new FloatingBallView.Listener() {
                @Override public void onTap() {
                    try {
                        Intent i = new Intent(ApiService.this, ShellActivity.class);
                        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        startActivity(i);
                    } catch (Exception ignored) {}
                }
            });
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            wm.addView(ballView, ballView.params());
            ballView.setBusy(inflight.get() > 0);
        } catch (Exception e) {
            Util.log("悬浮球创建失败: " + e.getMessage());
            ballView = null;
        }
    }

    /** 供界面开关调用（主线程）。 */
    public void showFloatingBall() { maybeShowFloatingBall(); }

    public void hideFloatingBall() {
        final FloatingBallView bv = ballView;
        ballView = null;
        if (bv == null) return;
        try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(bv); } catch (Exception ignored) {}
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, ShellActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent contentPi = PendingIntent.getActivity(this, 1, open, piFlags);

        Intent stop = new Intent(this, ApiService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stop, piFlags);

        String stateText;
        if (!WebHost.isReady()) stateText = "网页加载中…";
        else if (lastProbeLoggedIn) stateText = "已就绪";
        else stateText = "等待登录 DeepSeek";

        String text = "端口 " + port() + " · " + stateText + " · 调用 " + totalCalls.get()
                + (inflight.get() > 0 ? "（进行中 " + inflight.get() + "）" : "")
                + "\n上下文: " + sContextInfo
                + "\n最近: " + lastCallInfo;

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL_ID);
        else b = new Notification.Builder(this);
        b.setContentTitle("DeepSeek Web API 运行中")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setOngoing(true)
                .setContentIntent(contentPi)
                .addAction(0, "停止", stopPi);
        return b.build();
    }
}
