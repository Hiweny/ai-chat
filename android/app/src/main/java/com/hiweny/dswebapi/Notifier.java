package com.hiweny.dswebapi;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * AIChat 的消息通知：像聊天软件一样，标题用对话名，头像用该对话的 AI 头像。
 * 只在应用不在前台时弹出（由 ChatHost / ShellActivity 判定）。
 */
final class Notifier {
    static final String CH_MSG = "aichat_msg";
    private static int seq = 200;
    private static final Map<String, Bitmap> ICONS = new HashMap<>();

    private Notifier() {}

    private static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH_MSG) != null) return;
        NotificationChannel ch = new NotificationChannel(CH_MSG, "聊天消息", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("AI 发来的新消息");
        ch.enableVibration(true);
        ch.setShowBadge(true);
        nm.createNotificationChannel(ch);
    }

    private static Bitmap loadIcon(String url) {
        if (url == null || url.isEmpty()) return null;
        synchronized (ICONS) {
            if (ICONS.containsKey(url)) return ICONS.get(url);
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setInstanceFollowRedirects(true);
            if (c.getResponseCode() != 200) return null;
            InputStream in = c.getInputStream();
            Bitmap b = BitmapFactory.decodeStream(in);
            in.close();
            if (b != null) {
                synchronized (ICONS) {
                    if (ICONS.size() > 16) ICONS.clear();
                    ICONS.put(url, b);
                }
            }
            return b;
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static void show(Context ctx, String title, String body) { show(ctx, title, body, null, null); }

    static void show(Context ctx, String title, String body, String iconUrl) { show(ctx, title, body, iconUrl, null); }

    static void show(Context ctx, String title, String body, String iconUrl, String convId) {
        if (iconUrl != null && !iconUrl.isEmpty()) {
            final Context c = ctx.getApplicationContext();
            new Thread(() -> doShow(c, title, body, loadIcon(iconUrl), convId)).start();
            return;
        }
        doShow(ctx, title, body, null, convId);
    }

    private static void doShow(Context ctx, String title, String body, Bitmap icon, String convId) {
        try {
            ensureChannel(ctx);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent i = new Intent(ctx, ShellActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (convId != null && !convId.isEmpty()) i.putExtra("conv_id", convId);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            int reqCode = (convId == null || convId.isEmpty()) ? 0 : (convId.hashCode() & 0x7fffffff);
            PendingIntent pi = PendingIntent.getActivity(ctx, reqCode, i, flags);

            String t = (title == null || title.trim().isEmpty()) ? "AI Chat" : title.trim();
            String b = body == null ? "" : body.trim();
            if (b.length() > 200) b = b.substring(0, 200) + "…";

            Notification.Builder nb;
            if (Build.VERSION.SDK_INT >= 26) nb = new Notification.Builder(ctx, CH_MSG);
            else nb = new Notification.Builder(ctx);
            nb.setSmallIcon(android.R.drawable.stat_notify_chat)
              .setContentTitle(t)
              .setContentText(b)
              .setStyle(new Notification.BigTextStyle().bigText(b))
              .setAutoCancel(true)
              .setContentIntent(pi);
            if (icon != null) nb.setLargeIcon(icon);
            if (Build.VERSION.SDK_INT >= 21) nb.setCategory(Notification.CATEGORY_MESSAGE);
            nm.notify(seq++, nb.build());
        } catch (Throwable t) {
            Util.log("通知失败: " + t.getMessage());
        }
    }

    static void clear(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancelAll();
        } catch (Throwable ignored) {}
    }
}
