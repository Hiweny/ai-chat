package com.hiweny.dswebapi;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * AIChat 的消息通知：只在应用不在前台时弹出（由 ShellActivity 判定）。
 * 与 API 服务的前台常驻通知分开，独立渠道，方便单独静音。
 */
final class Notifier {
    static final String CH_MSG = "aichat_msg";
    private static int seq = 200;

    private Notifier() {}

    private static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH_MSG) != null) return;
        NotificationChannel ch = new NotificationChannel(CH_MSG, "AI 主动消息", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("AI 主动发来的消息");
        ch.enableVibration(true);
        ch.setShowBadge(true);
        nm.createNotificationChannel(ch);
    }

    static void show(Context ctx, String title, String body) {
        try {
            ensureChannel(ctx);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent i = new Intent(ctx, ShellActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, i, flags);

            String t = (title == null || title.trim().isEmpty()) ? "AI 发来一条消息" : title.trim();
            String b = body == null ? "" : body.trim();
            if (b.length() > 160) b = b.substring(0, 160) + "…";

            Notification.Builder nb;
            if (Build.VERSION.SDK_INT >= 26) nb = new Notification.Builder(ctx, CH_MSG);
            else nb = new Notification.Builder(ctx);
            nb.setSmallIcon(android.R.drawable.stat_notify_chat)
              .setContentTitle(t)
              .setContentText(b)
              .setStyle(new Notification.BigTextStyle().bigText(b))
              .setAutoCancel(true)
              .setContentIntent(pi);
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
