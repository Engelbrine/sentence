package com.engel.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

// Shows "Call with ..." while a call is on. Android needs this to let the microphone
// keep working when you switch to another app or lock the screen. It stops when the call ends.
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("call_ongoing", "Ongoing call", NotificationManager.IMPORTANCE_LOW))
        val name = intent?.getStringExtra("name") ?: "someone"
        val open = Intent(this, MainActivity::class.java)
        open.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        val pi = PendingIntent.getActivity(this, 7, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "call_ongoing")
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setContentTitle("Call with $name")
            .setContentText("Tap to return to the call")
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(3, n)
        }
        return START_NOT_STICKY
    }
}
