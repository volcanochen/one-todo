package com.onyx.jdreadnotes;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/**
 * 前台服务：仅保活（进程被杀后重启），不持有任何唤醒锁。
 * 墨水屏断电后画面保持：系统休眠时屏幕仍显示 todo 内容，整机功耗极低；
 * 休眠期间轮询线程被冻结，用户触摸唤醒后自动恢复同步。绝不能再加 CPU/WiFi 锁。
 */
public class KeepAliveService extends Service {

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(1001, buildNotification());
        return START_STICKY;
    }

    private Notification buildNotification() {
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("one-todo 运行中")
                .setContentText("触摸屏幕可唤醒 · 点此打开")
                .setContentIntent(pi)
                .setOngoing(true);
        return b.build();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
