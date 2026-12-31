package com.fnpocket.installer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * 常驻前台服务：让 fnOS 的 PRoot 进程在退到后台、锁屏后不被系统回收。
 * 通知栏常驻一条「fnOS 正在运行」，带「打开后台」和「停止保活」两个动作。
 */
public class FnService extends Service {
    static final String ACTION_START = "com.fnpocket.START";
    static final String ACTION_STOP = "com.fnpocket.STOP";
    private static final String CH = "fnos_run";
    private static final int ID = 1001;

    private PowerManager.WakeLock lock;
    private static volatile boolean running = false;

    static boolean isRunning() {
        return running;
    }

    static void start(Context ctx) {
        Intent i = new Intent(ctx, FnService.class).setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception e) {
            FnLog.w(ctx, "前台服务启动失败：" + e.getMessage());
        }
    }

    static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, FnService.class));
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopForeground(true);
            releaseLock();
            running = false;
            stopSelf();
            FnLog.i(this, "后台保活已停止");
            return START_NOT_STICKY;
        }
        ensureChannel();
        startForeground(ID, buildNotification());
        acquireLock();
        running = true;
        FnLog.i(this, "后台保活已开启");
        return START_STICKY;
    }

    private void ensureChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "fnOS 运行状态",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        int webPort = 5666;
        String url = "http://127.0.0.1:" + webPort;
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        Intent stop = new Intent(this, FnService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        b.setContentTitle("fnOS 正在后台运行")
                .setContentText("点此返回 FnPocket · " + url)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setOngoing(true)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(null, "停止保活", stopPi).build());
        return b.build();
    }

    private void acquireLock() {
        if (lock != null && lock.isHeld()) return;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fnpocket:fnos");
        lock.setReferenceCounted(false);
        lock.acquire();
    }

    private void releaseLock() {
        if (lock != null && lock.isHeld()) lock.release();
    }

    @Override
    public void onDestroy() {
        running = false;
        releaseLock();
        super.onDestroy();
    }
}
