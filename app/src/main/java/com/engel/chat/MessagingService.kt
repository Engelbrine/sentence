package com.engel.chat

import android.app.NotificationManager
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// Receives push notifications from Google's servers (works even when the app is closed)
class MessagingService : FirebaseMessagingService() {

    // Google gave this phone a new push address: tell our server
    override fun onNewToken(token: String) {
        val prefs = getSharedPreferences("chat", MODE_PRIVATE)
        prefs.edit().putString("fcm_token", token).apply()
        val auth = prefs.getString("token", "") ?: ""
        val server = prefs.getString("server", "") ?: ""
        if (auth.isEmpty() || server.isEmpty()) return   // it will be registered when the app opens
        val base = if (server.startsWith("http")) server else "http://$server"
        Thread {
            try {
                val c = URL("$base/fcm/register").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 8000
                c.readTimeout = 8000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Authorization", "Bearer $auth")
                c.outputStream.use { it.write(JSONObject().put("token", token).toString().toByteArray()) }
                c.responseCode
                c.disconnect()
            } catch (e: Exception) {
            }
        }.start()
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val d = message.data
        // the caller hung up before you answered: stop the ringing
        if (d["type"] == "call_end") {
            getSystemService(NotificationManager::class.java).cancel("call".hashCode())
            return
        }
        if (AppState.foreground) return
        val type = d["type"] ?: return
        val title = d["title"] ?: "Sentence"
        val body = d["body"] ?: ""
        when (type) {
            "chat" -> {
                val from = d["sender"] ?: d["from"] ?: ""
                Notifier.show(this, "messages", from.hashCode(), title, body, mapOf("chat" to from))
            }
            "group" -> {
                val gid = d["group_id"] ?: return
                Notifier.show(this, "groups", ("g" + gid).hashCode(), title, body,
                    mapOf("group_id" to gid, "group_name" to (d["group_name"] ?: "Group")))
            }
            "group_added" -> {
                val gid = d["group_id"] ?: return
                Notifier.show(this, "groups", ("ga" + gid).hashCode(), title, body,
                    mapOf("group_id" to gid, "group_name" to (d["group_name"] ?: "Group")))
            }
            "system" -> {
                Notifier.show(this, "messages", "system".hashCode(), title, body, mapOf("system" to "1"))
            }
            "call" -> {
                Notifier.show(this, "calls", "call".hashCode(), title, body, mapOf("call_id" to (d["call_id"] ?: "")), true)
            }
            "missed_call" -> {
                val from = d["sender"] ?: d["from"] ?: ""
                Notifier.show(this, "messages", ("missed:" + from).hashCode(), title, body, mapOf("chat" to from))
            }
            "request" -> {
                val from = d["sender"] ?: d["from"] ?: ""
                Notifier.show(this, "requests", ("req:" + from).hashCode(), title, body, mapOf("requests" to "1"))
            }
        }
    }
}
