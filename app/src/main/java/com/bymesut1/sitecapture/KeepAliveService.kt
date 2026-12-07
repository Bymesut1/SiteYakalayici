package com.bymesut1.sitecapture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Uygulama arka plana geçse bile süreç öldürülmesin diye ön plan servisi. */
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val b: Notification.Builder
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel("sy_keep", "Yakalama", NotificationManager.IMPORTANCE_LOW))
                b = Notification.Builder(this, "sy_keep")
            } else {
                @Suppress("DEPRECATION")
                b = Notification.Builder(this)
            }
            val n = b.setContentTitle("Site Yakalayıcı çalışıyor")
                .setContentText("Ağ trafiği yakalanıyor, rapor arka planda da kaydedilir")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(1, n)
            }
        } catch (_: Exception) {
        }
        return START_STICKY
    }
}
