package com.engel.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Lets the service know whether the app is on screen (no pop-ups while you're in it)
object AppState {
    @Volatile var foreground = false
}

// Keeps a connection open to the server and shows a notification when
// a message or a friend request arrives, even if the app is closed.
class NotifyService : Service() {
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        makeChannels()
        val n = Notification.Builder(this, "service")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Wifi Chat")
            .setContentText("Listening for new messages")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(1, n)
        }
        if (!running) {
            running = true
            Thread { loop() }.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    private fun makeChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("service", "Background connection", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel("messages", "Messages", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("requests", "Friend requests", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun pause(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { }
    }

    // Same idea as the app: read the server's current address from the gist
    private fun lookupServer(prefs: SharedPreferences): String {
        if (Config.DIRECT_SERVER.isNotBlank()) return Config.DIRECT_SERVER
        val saved = prefs.getString("server", "") ?: ""
        if (Config.ADDRESS_URL.isBlank() || prefs.getBoolean("manual", false)) return saved
        try {
            val c = URL(Config.ADDRESS_URL + "?t=" + System.currentTimeMillis()).openConnection() as HttpURLConnection
            c.connectTimeout = 5000
            c.readTimeout = 5000
            if (c.responseCode == 200) {
                val t = c.inputStream.bufferedReader().readText().trim().lines().first().trim()
                c.disconnect()
                if (t.startsWith("http")) {
                    prefs.edit().putString("server", t).apply()
                    return t
                }
            } else {
                c.disconnect()
            }
        } catch (e: Exception) {
        }
        return saved
    }

    private fun loop() {
        val prefs = getSharedPreferences("chat", MODE_PRIVATE)
        while (running) {
            val token = prefs.getString("token", "") ?: ""
            if (token.isEmpty()) { stopSelf(); return }
            var server = prefs.getString("server", "") ?: ""
            if (server.isEmpty()) server = lookupServer(prefs)
            if (server.isEmpty()) { pause(10000); continue }
            val base = if (server.startsWith("http")) server else "http://$server"
            try {
                val since = prefs.getInt("notif_since", -1)
                val known = prefs.getString("notif_known", "") ?: ""
                val url = "$base/notifications?since=$since&wait=25&known=" + URLEncoder.encode(known, "UTF-8")
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 40000
                c.setRequestProperty("Authorization", "Bearer $token")
                val code = c.responseCode
                if (code == 200) {
                    val j = JSONObject(c.inputStream.bufferedReader().readText())
                    c.disconnect()
                    handle(j, prefs)
                } else {
                    c.disconnect()
                    if (code == 401) { stopSelf(); return }
                    if (code >= 500) lookupServer(prefs)
                    pause(5000)
                }
            } catch (e: Exception) {
                lookupServer(prefs)
                pause(5000)
            }
        }
    }

    private fun handle(j: JSONObject, prefs: SharedPreferences) {
        val msgs = j.getJSONArray("messages")
        val bySender = LinkedHashMap<String, MutableList<String>>()
        for (i in 0 until msgs.length()) {
            val o = msgs.getJSONObject(i)
            bySender.getOrPut(o.getString("from")) { mutableListOf() }.add(o.getString("text"))
        }
        val reqs = j.getJSONArray("requests")
        val pending = j.getJSONArray("pending")
        val pendingNames = (0 until pending.length()).map { pending.getString(it) }

        if (!AppState.foreground) {
            for ((from, texts) in bySender) {
                val text = if (texts.size > 1) texts.last() + "  (+" + (texts.size - 1) + " more)" else texts.last()
                post("messages", from.hashCode(), from, text, "chat", from)
            }
            for (i in 0 until reqs.length()) {
                val name = reqs.getString(i)
                post("requests", ("req:" + name).hashCode(), "Friend request", "$name wants to add you", "requests", "1")
            }
        }
        prefs.edit()
            .putInt("notif_since", j.getInt("max_id"))
            .putString("notif_known", pendingNames.joinToString(","))
            .apply()
    }

    private fun post(channel: String, id: Int, title: String, text: String, key: String, value: String) {
        val open = Intent(this, MainActivity::class.java)
        open.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        open.putExtra(key, value)
        val pi = PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(id, n)
    }
}
