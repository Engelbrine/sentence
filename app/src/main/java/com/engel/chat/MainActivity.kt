package com.engel.chat

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Msg(val id: Int, val from: String, val text: String)

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var root: FrameLayout

    private var server = ""
    private var token = ""
    private var me = ""

    private var friends = listOf<String>()
    private var requests = listOf<String>()
    private var chatWith: String? = null
    private var lastId = 0
    private val msgs = mutableListOf<Msg>()
    private val friendNames = mutableListOf<String>()

    // Home screen views
    private lateinit var homeView: FrameLayout
    private lateinit var friendAdapter: ArrayAdapter<String>
    private lateinit var emptyText: TextView
    private lateinit var bellHolder: FrameLayout
    private lateinit var badge: TextView
    private lateinit var panel: LinearLayout

    // Chat screen views
    private lateinit var chatView: LinearLayout
    private lateinit var chatTitle: TextView
    private lateinit var chatList: ListView
    private lateinit var chatAdapter: ChatAdapter

    private val gray = Color.parseColor("#E0E0E0")
    private val blue = Color.parseColor("#2196F3")

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("chat", MODE_PRIVATE)
        server = prefs.getString("server", "") ?: ""
        token = prefs.getString("token", "") ?: ""
        me = prefs.getString("me", "") ?: ""

        root = FrameLayout(this)
        root.setBackgroundColor(gray)
        setContentView(root)
        buildHome()
        buildChat()
        root.addView(homeView, FrameLayout.LayoutParams(-1, -1))
        root.addView(chatView, FrameLayout.LayoutParams(-1, -1))
        chatView.visibility = View.GONE
        refreshHomeUi()
    }

    // ---------- networking ----------

    private fun api(method: String, path: String, body: JSONObject? = null, cb: (Int, JSONObject) -> Unit) {
        val base = if (server.startsWith("http")) server else "http://$server"
        val tok = token
        Thread {
            var code = -1
            var json = JSONObject()
            try {
                val c = URL(base + path).openConnection() as HttpURLConnection
                c.requestMethod = method
                c.connectTimeout = 4000
                c.readTimeout = 4000
                if (tok.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $tok")
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                val text = stream?.bufferedReader()?.readText() ?: "{}"
                json = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
                c.disconnect()
            } catch (e: Exception) {
            }
            ui.post { cb(code, json) }
        }.start()
    }

    private val ticker = object : Runnable {
        override fun run() {
            poll()
            ui.postDelayed(this, 1500)
        }
    }

    override fun onResume() {
        super.onResume()
        ui.removeCallbacks(ticker)
        ui.post(ticker)
    }

    override fun onPause() {
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    private fun poll() {
        if (token.isEmpty() || server.isEmpty()) return
        val who = chatWith
        if (who == null) {
            api("GET", "/overview") { code, j ->
                if (code == 401) {
                    logout()
                } else if (code == 200 && chatWith == null) {
                    me = j.optString("me", me)
                    friends = j.getJSONArray("friends").strings()
                    requests = j.getJSONArray("requests").strings()
                    refreshHomeUi()
                }
            }
        } else {
            api("GET", "/messages?with=$who&since=$lastId") { code, j ->
                if (code == 401) {
                    logout()
                } else if (code == 200 && chatWith == who) {
                    val arr = j.getJSONArray("messages")
                    var added = false
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val id = o.getInt("id")
                        if (id > lastId) {
                            msgs.add(Msg(id, o.getString("from"), o.getString("text")))
                            lastId = id
                            added = true
                        }
                    }
                    if (added) {
                        chatAdapter.notifyDataSetChanged()
                        chatList.setSelection(msgs.size - 1)
                    }
                }
            }
        }
    }

    // ---------- home screen ----------

    private fun buildHome() {
        homeView = FrameLayout(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        val titleView = TextView(this)
        titleView.text = "Chats"
        titleView.textSize = 22f
        titleView.setTextColor(Color.BLACK)
        titleView.setTypeface(null, Typeface.BOLD)
        titleView.setOnLongClickListener { confirmLogout(); true }

        val bell = ImageButton(this)
        bell.setImageResource(R.drawable.ic_bell)
        bell.background = null
        bell.setOnClickListener {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            renderPanel()
        }
        badge = TextView(this)
        badge.textSize = 11f
        badge.setTextColor(Color.WHITE)
        badge.gravity = Gravity.CENTER
        badge.minWidth = dp(18)
        badge.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.RED) }
        bellHolder = FrameLayout(this)
        bellHolder.addView(bell, FrameLayout.LayoutParams(-1, -1))
        bellHolder.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(4), dp(4), 0) })

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(16), dp(8), dp(8), dp(8))
        bar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(bellHolder, LinearLayout.LayoutParams(dp(48), dp(48)))
        col.addView(bar)

        friendAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, friendNames)
        val friendList = ListView(this)
        friendList.adapter = friendAdapter
        friendList.setOnItemClickListener { _, _, pos, _ -> openChat(friendNames[pos]) }
        emptyText = TextView(this)
        emptyText.gravity = Gravity.CENTER
        emptyText.textSize = 16f
        emptyText.setTextColor(Color.DKGRAY)
        val body = FrameLayout(this)
        body.addView(friendList, FrameLayout.LayoutParams(-1, -1))
        body.addView(emptyText, FrameLayout.LayoutParams(-1, -1))
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        homeView.addView(col, FrameLayout.LayoutParams(-1, -1))

        val fab = ImageButton(this)
        fab.setImageResource(R.drawable.ic_plus)
        fab.scaleType = ImageView.ScaleType.CENTER
        fab.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(blue) }
        fab.elevation = dp(6).toFloat()
        fab.setOnClickListener { if (token.isEmpty()) showSignup() else showAddFriend() }
        homeView.addView(fab, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(20), dp(24)) })

        panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.setPadding(dp(12), dp(12), dp(12), dp(12))
        panel.background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(12).toFloat() }
        panel.elevation = dp(8).toFloat()
        panel.visibility = View.GONE
        homeView.addView(panel, FrameLayout.LayoutParams(dp(280), -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(60), dp(8), 0) })
    }

    private fun refreshHomeUi() {
        val loggedIn = token.isNotEmpty()
        bellHolder.visibility = if (loggedIn) View.VISIBLE else View.GONE
        badge.visibility = if (requests.isEmpty()) View.GONE else View.VISIBLE
        badge.text = requests.size.toString()
        friendNames.clear()
        friendNames.addAll(friends)
        friendAdapter.notifyDataSetChanged()
        emptyText.text = when {
            !loggedIn -> "Tap + to create an account"
            friends.isEmpty() -> "No chats yet.\nTap + to add someone"
            else -> ""
        }
        if (panel.visibility == View.VISIBLE) renderPanel()
    }

    private fun renderPanel() {
        panel.removeAllViews()
        if (requests.isEmpty()) {
            val t = TextView(this)
            t.text = "No notifications"
            t.setTextColor(Color.DKGRAY)
            panel.addView(t)
            return
        }
        for (name in requests) {
            val label = TextView(this)
            label.text = "$name wants to add you"
            label.setTextColor(Color.BLACK)
            val accept = smallButton("Accept") { respond(name, true) }
            val decline = smallButton("Decline") { respond(name, false) }
            val buttons = LinearLayout(this)
            buttons.orientation = LinearLayout.HORIZONTAL
            buttons.addView(accept)
            buttons.addView(decline)
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.setPadding(0, dp(4), 0, dp(4))
            item.addView(label)
            item.addView(buttons)
            panel.addView(item)
        }
    }

    private fun smallButton(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = 13f
        b.setOnClickListener { onClick() }
        return b
    }

    private fun respond(name: String, accept: Boolean) {
        requests = requests.filter { it != name }
        refreshHomeUi()
        api("POST", "/requests/respond", JSONObject().put("username", name).put("accept", accept)) { _, _ -> poll() }
    }

    // ---------- dialogs ----------

    private fun field(hint: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
        val e = EditText(this)
        e.hint = hint
        e.inputType = type
        return e
    }

    private fun form(vararg views: View): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        for (v in views) box.addView(v)
        return box
    }

    private fun saveSession(j: JSONObject) {
        token = j.getString("token")
        me = j.getString("username")
        prefs.edit().putString("server", server).putString("token", token).putString("me", me).apply()
        refreshHomeUi()
        poll()
    }

    private fun showSignup() {
        val serverE = field("Server, e.g. 192.168.1.20:8080", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        serverE.setText(server)
        val emailE = field("Gmail address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val userE = field("Username")
        val passE = field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val errorT = TextView(this)
        errorT.setTextColor(Color.RED)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Create account")
            .setView(form(serverE, emailE, userE, passE, errorT))
            .setPositiveButton("Create", null)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Log in instead") { _, _ -> showLogin() }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                server = serverE.text.toString().trim()
                val body = JSONObject()
                    .put("email", emailE.text.toString().trim())
                    .put("username", userE.text.toString().trim())
                    .put("password", passE.text.toString())
                api("POST", "/signup", body) { code, j ->
                    if (code == 200) {
                        saveSession(j)
                        dlg.dismiss()
                    } else {
                        errorT.text = j.optString("error", "Can't reach server")
                    }
                }
            }
        }
        dlg.show()
    }

    private fun showLogin() {
        val serverE = field("Server, e.g. 192.168.1.20:8080", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        serverE.setText(server)
        val userE = field("Username")
        val passE = field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val errorT = TextView(this)
        errorT.setTextColor(Color.RED)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Log in")
            .setView(form(serverE, userE, passE, errorT))
            .setPositiveButton("Log in", null)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Create account") { _, _ -> showSignup() }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                server = serverE.text.toString().trim()
                val body = JSONObject()
                    .put("username", userE.text.toString().trim())
                    .put("password", passE.text.toString())
                api("POST", "/login", body) { code, j ->
                    if (code == 200) {
                        saveSession(j)
                        dlg.dismiss()
                    } else {
                        errorT.text = j.optString("error", "Can't reach server")
                    }
                }
            }
        }
        dlg.show()
    }

    private fun showAddFriend() {
        val userE = field("Their username")
        val errorT = TextView(this)
        errorT.setTextColor(Color.RED)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Add someone")
            .setView(form(userE, errorT))
            .setPositiveButton("Add", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val body = JSONObject().put("username", userE.text.toString().trim())
                api("POST", "/friends/add", body) { code, j ->
                    if (code == 200) {
                        toast(j.optString("message", "Done"))
                        dlg.dismiss()
                        poll()
                    } else {
                        errorT.text = j.optString("error", "Can't reach server")
                    }
                }
            }
        }
        dlg.show()
    }

    private fun confirmLogout() {
        if (token.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Log out?")
            .setPositiveButton("Log out") { _, _ -> logout() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun logout() {
        token = ""
        me = ""
        friends = listOf()
        requests = listOf()
        prefs.edit().remove("token").remove("me").apply()
        panel.visibility = View.GONE
        closeChat()
        refreshHomeUi()
    }

    // ---------- chat screen ----------

    private inner class ChatAdapter : BaseAdapter() {
        override fun getCount() = msgs.size
        override fun getItem(position: Int): Any = msgs[position]
        override fun getItemId(position: Int) = msgs[position].id.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val m = msgs[position]
            val mine = m.from.equals(me, ignoreCase = true)
            val tv = TextView(this@MainActivity)
            tv.text = m.text
            tv.textSize = 16f
            tv.maxWidth = dp(260)
            tv.setPadding(dp(12), dp(8), dp(12), dp(8))
            tv.setTextColor(if (mine) Color.WHITE else Color.BLACK)
            tv.background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (mine) blue else Color.WHITE)
            }
            val row = LinearLayout(this@MainActivity)
            row.gravity = if (mine) Gravity.END else Gravity.START
            row.setPadding(dp(8), dp(3), dp(8), dp(3))
            row.addView(tv)
            return row
        }
    }

    private fun buildChat() {
        chatView = LinearLayout(this)
        chatView.orientation = LinearLayout.VERTICAL

        val back = TextView(this)
        back.text = "\u2190"
        back.textSize = 26f
        back.setTextColor(Color.BLACK)
        back.setPadding(dp(16), dp(8), dp(16), dp(8))
        back.setOnClickListener { closeChat() }
        chatTitle = TextView(this)
        chatTitle.textSize = 20f
        chatTitle.setTextColor(Color.BLACK)
        chatTitle.setTypeface(null, Typeface.BOLD)
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(0, dp(8), dp(16), dp(8))
        bar.addView(back)
        bar.addView(chatTitle)
        chatView.addView(bar)

        chatAdapter = ChatAdapter()
        chatList = ListView(this)
        chatList.adapter = chatAdapter
        chatList.divider = null
        chatList.setSelector(android.R.color.transparent)
        chatView.addView(chatList, LinearLayout.LayoutParams(-1, 0, 1f))

        val input = EditText(this)
        input.hint = "Message"
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.maxLines = 4
        input.setPadding(dp(16), dp(10), dp(16), dp(10))
        input.background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(24).toFloat() }

        val send = ImageButton(this)
        send.setImageResource(R.drawable.ic_send)
        send.scaleType = ImageView.ScaleType.CENTER
        send.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(blue) }
        send.setOnClickListener {
            val text = input.text.toString().trim()
            val who = chatWith
            if (text.isNotEmpty() && who != null) {
                input.text.clear()
                api("POST", "/send", JSONObject().put("to", who).put("text", text)) { code, j ->
                    if (code != 200) toast(j.optString("error", "Send failed"))
                    poll()
                }
            }
        }

        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.HORIZONTAL
        bottom.gravity = Gravity.CENTER_VERTICAL
        bottom.setPadding(dp(8), dp(8), dp(8), dp(8))
        bottom.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(send, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(dp(8), 0, 0, 0) })
        chatView.addView(bottom)
    }

    private fun openChat(name: String) {
        chatWith = name
        lastId = 0
        msgs.clear()
        chatAdapter.notifyDataSetChanged()
        chatTitle.text = name
        panel.visibility = View.GONE
        homeView.visibility = View.GONE
        chatView.visibility = View.VISIBLE
        poll()
    }

    private fun closeChat() {
        chatWith = null
        chatView.visibility = View.GONE
        homeView.visibility = View.VISIBLE
        poll()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when {
            panel.visibility == View.VISIBLE -> panel.visibility = View.GONE
            chatWith != null -> closeChat()
            else -> super.onBackPressed()
        }
    }
}
