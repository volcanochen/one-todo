package com.onyx.jdreadnotes;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;

/** 前台服务：保活 + 常显守护。持有 CPU 锁与 WiFi 锁，避免系统深度休眠导致收不到消息。 */
public class KeepAliveService extends Service {
    private PowerManager.WakeLock cpuLock;
    private WifiManager.WifiLock wifiLock;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(1001, buildNotification());
        acquireLocks();
        return START_STICKY;
    }

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jdreadnotes:cpu");
            cpuLock.setReferenceCounted(false);
            if (!cpuLock.isHeld()) cpuLock.acquire();
        } catch (Exception e) {}
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "jdreadnotes:wifi");
            wifiLock.setReferenceCounted(false);
            if (!wifiLock.isHeld()) wifiLock.acquire();
        } catch (Exception e) {}
    }

    private void releaseLocks() {
        try { if (cpuLock != null && cpuLock.isHeld()) cpuLock.release(); } catch (Exception e) {}
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception e) {}
    }

    private Notification buildNotification() {
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("速记板常显中")
                .setContentText("墨水屏告示牌运行中 · 点此打开")
                .setContentIntent(pi)
                .setOngoing(true);
        return b.build();
    }

    @Override
    public void onDestroy() {
        releaseLocks();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
