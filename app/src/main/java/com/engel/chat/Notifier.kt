package com.engel.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager

// True while the app is on screen (no pop-ups while you're using it)
object AppState {
    @Volatile var foreground = false
}

object Notifier {
    fun show(ctx: Context, channel: String, id: Int, title: String, text: String, extras: Map<String, String>, call: Boolean = false) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("messages", "Messages", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("groups", "Groups", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("requests", "Friend requests", NotificationManager.IMPORTANCE_HIGH))
        val ring = NotificationChannel("calls", "Calls", NotificationManager.IMPORTANCE_HIGH)
        ring.setSound(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        ring.enableVibration(true)
        nm.createNotificationChannel(ring)

        val open = Intent(ctx, MainActivity::class.java)
        open.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        for ((k, v) in extras) open.putExtra(k, v)
        val pi = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
        if (call) {
            b.setCategory(Notification.CATEGORY_CALL)
            b.setTimeoutAfter(45000)
        }
        val n = b.build()
        if (call) n.flags = n.flags or Notification.FLAG_INSISTENT   // keeps ringing until you react
        nm.notify(id, n)
    }
}
