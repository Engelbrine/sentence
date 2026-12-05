package com.engel.chat

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Friend(val name: String, val last: String)
data class Msg(val id: Int, val from: String, val text: String, val ts: Long)

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var root: FrameLayout

    private var server = ""
    private var token = ""
    private var me = ""
    private var lastRefresh = 0L

    private var friends = listOf<Friend>()
    private var requests = listOf<String>()
    private var chatWith: String? = null
    private var lastId = 0
    private val msgs = mutableListOf<Msg>()
    private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

    // Home screen
    private lateinit var homeView: FrameLayout
    private lateinit var friendAdapter: FriendAdapter
    private lateinit var emptyText: TextView
    private lateinit var bellHolder: FrameLayout
    private lateinit var badge: TextView
    private lateinit var panel: LinearLayout
    private lateinit var banner1: TextView

    // Chat screen
    private lateinit var chatView: LinearLayout
    private lateinit var chatTitle: TextView
    private lateinit var chatAvatarHolder: FrameLayout
    private lateinit var chatList: ListView
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var banner2: TextView

    // Palette
    private val cBg = Color.parseColor("#F0F1F3")
    private val cCard = Color.WHITE
    private val cText = Color.parseColor("#1B1D21")
    private val cSub = Color.parseColor("#6B7280")
    private val cAccent = Color.parseColor("#4F46E5")
    private val cWarn = Color.parseColor("#F59E0B")

    private val auto: Boolean
        get() = Config.DIRECT_SERVER.isNotBlank() || Config.ADDRESS_URL.isNotBlank()

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    private fun roundBg(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun circleBg(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun avatar(name: String, sizeDp: Int): TextView {
        val palette = intArrayOf(
            Color.parseColor("#EF4444"), Color.parseColor("#F59E0B"), Color.parseColor("#10B981"),
            Color.parseColor("#3B82F6"), Color.parseColor("#8B5CF6"), Color.parseColor("#EC4899"),
            Color.parseColor("#14B8A6")
        )
        val tv = TextView(this)
        tv.text = name.take(1).uppercase()
        tv.setTextColor(Color.WHITE)
        tv.gravity = Gravity.CENTER
        tv.textSize = sizeDp * 0.4f
        tv.setTypeface(null, Typeface.BOLD)
        tv.background = circleBg(palette[(name.lowercase().hashCode() and 0x7fffffff) % palette.size])
        tv.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return tv
    }

    private fun pill(label: String, filled: Boolean, onClick: () -> Unit): TextView {
        val t = TextView(this)
        t.text = label
        t.textSize = 14f
        t.gravity = Gravity.CENTER
        t.setTypeface(null, Typeface.BOLD)
        t.setPadding(dp(18), dp(8), dp(18), dp(8))
        if (filled) {
            t.setTextColor(Color.WHITE)
            t.background = roundBg(cAccent, 20)
        } else {
            t.setTextColor(cSub)
            t.background = roundBg(Color.parseColor("#E5E7EB"), 20)
        }
        t.setOnClickListener { onClick() }
        return t
    }

    private fun makeBanner(): TextView {
        val b = TextView(this)
        b.text = "Reconnecting\u2026"
        b.textSize = 13f
        b.setTextColor(Color.WHITE)
        b.gravity = Gravity.CENTER
        b.setPadding(0, dp(6), 0, dp(6))
        b.setBackgroundColor(cWarn)
        b.visibility = View.GONE
        return b
    }

    private fun setOnline(online: Boolean) {
        val v = if (online) View.GONE else View.VISIBLE
        banner1.visibility = v
        banner2.visibility = v
    }

    private var ready = false

    private fun showError(trace: String) {
        val tv = TextView(this)
        tv.text = "The app hit an error. Please send a screenshot of this:\n\n" + trace.take(2500)
        tv.textSize = 11f
        tv.setTextIsSelectable(true)
        tv.setPadding(dp(16), dp(40), dp(16), dp(16))
        val sv = ScrollView(this)
        sv.addView(tv)
        setContentView(sv)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val crashFile = java.io.File(filesDir, "crash.txt")
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            try { crashFile.writeText(Log.getStackTraceString(e)) } catch (x: Exception) {}
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        if (crashFile.exists()) {
            val trace = crashFile.readText()
            crashFile.delete()
            showError(trace)
            return
        }
        try {
            setup()
        } catch (e: Throwable) {
            showError(Log.getStackTraceString(e))
        }
    }

    @Suppress("DEPRECATION")
    private fun setup() {
        prefs = getSharedPreferences("chat", MODE_PRIVATE)
        server = prefs.getString("server", "") ?: ""
        token = prefs.getString("token", "") ?: ""
        me = prefs.getString("me", "") ?: ""

        window.statusBarColor = cBg
        window.navigationBarColor = cBg
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        root = FrameLayout(this)
        root.setBackgroundColor(cBg)
        setContentView(root)
        buildHome()
        buildChat()
        root.addView(homeView, FrameLayout.LayoutParams(-1, -1))
        root.addView(chatView, FrameLayout.LayoutParams(-1, -1))
        chatView.visibility = View.GONE
        refreshHomeUi()
        refreshServer(force = true)
        ready = true
    }

    // ---------- finding the server ----------

    // Reads the server's current address from the gist (no IP typing needed)
    private fun refreshServer(force: Boolean = false, done: () -> Unit = {}) {
        if (!auto || prefs.getBoolean("manual", false)) { done(); return }
        if (Config.DIRECT_SERVER.isNotBlank()) {
            server = Config.DIRECT_SERVER
            done()
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastRefresh < 15000) { done(); return }
        lastRefresh = now
        Thread {
            var found = ""
            try {
                val c = URL(Config.ADDRESS_URL + "?t=" + now).openConnection() as HttpURLConnection
                c.connectTimeout = 4000
                c.readTimeout = 4000
                if (c.responseCode == 200) found = c.inputStream.bufferedReader().readText().trim()
                c.disconnect()
            } catch (e: Exception) {
            }
            ui.post {
                if (found.startsWith("http")) {
                    server = found.lines().first().trim()
                    prefs.edit().putString("server", server).apply()
                }
                done()
            }
        }.start()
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
                c.connectTimeout = 5000
                c.readTimeout = 5000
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
            ui.post {
                val down = code == -1 || code >= 500
                setOnline(!down)
                if (down) refreshServer()
                cb(code, json)
            }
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
        if (!ready || token.isEmpty()) return
        if (server.isEmpty()) { refreshServer(); return }
        val who = chatWith
        if (who == null) {
            api("GET", "/overview") { code, j ->
                if (code == 401) {
                    logout()
                } else if (code == 200 && chatWith == null) {
                    me = j.optString("me", me)
                    val arr = j.getJSONArray("friends")
                    friends = (0 until arr.length()).map {
                        // New servers send {username, last}; old ones send just the name
                        val item = arr.get(it)
                        if (item is JSONObject) Friend(item.getString("username"), item.optString("last", ""))
                        else Friend(item.toString(), "")
                    }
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
                            msgs.add(Msg(id, o.getString("from"), o.getString("text"), o.optLong("ts", 0)))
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

    private inner class FriendAdapter : BaseAdapter() {
        override fun getCount() = friends.size
        override fun getItem(position: Int): Any = friends[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val f = friends[position]
            val name = TextView(this@MainActivity)
            name.text = f.name
            name.textSize = 17f
            name.setTextColor(cText)
            name.setTypeface(null, Typeface.BOLD)
            val last = TextView(this@MainActivity)
            last.text = if (f.last.isEmpty()) "Say hi \uD83D\uDC4B" else f.last
            last.textSize = 14f
            last.setTextColor(cSub)
            last.maxLines = 1
            last.ellipsize = TextUtils.TruncateAt.END
            val col = LinearLayout(this@MainActivity)
            col.orientation = LinearLayout.VERTICAL
            col.addView(name)
            col.addView(last)

            val card = LinearLayout(this@MainActivity)
            card.orientation = LinearLayout.HORIZONTAL
            card.gravity = Gravity.CENTER_VERTICAL
            card.setPadding(dp(14), dp(12), dp(14), dp(12))
            card.background = roundBg(cCard, 18)
            card.addView(avatar(f.name, 48))
            card.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(14), 0, 0, 0) })

            val outer = FrameLayout(this@MainActivity)
            outer.setPadding(dp(16), dp(5), dp(16), dp(5))
            outer.addView(card, FrameLayout.LayoutParams(-1, -2))
            return outer
        }
    }

    private fun buildHome() {
        homeView = FrameLayout(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        val titleView = TextView(this)
        titleView.text = "Chats"
        titleView.textSize = 30f
        titleView.setTextColor(cText)
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        titleView.setOnLongClickListener { showMenu(); true }

        val bell = ImageButton(this)
        bell.setImageResource(R.drawable.ic_bell)
        bell.scaleType = ImageView.ScaleType.CENTER
        bell.background = circleBg(cCard)
        bell.setOnClickListener {
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            renderPanel()
        }
        badge = TextView(this)
        badge.textSize = 11f
        badge.setTextColor(Color.WHITE)
        badge.gravity = Gravity.CENTER
        badge.minWidth = dp(18)
        badge.background = circleBg(Color.parseColor("#EF4444"))
        bellHolder = FrameLayout(this)
        bellHolder.addView(bell, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
        bellHolder.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(2), dp(2), 0) })

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(20), dp(14), dp(14), dp(10))
        bar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(bellHolder, LinearLayout.LayoutParams(dp(52), dp(52)))
        col.addView(bar)

        banner1 = makeBanner()
        col.addView(banner1)

        friendAdapter = FriendAdapter()
        val list = ListView(this)
        list.adapter = friendAdapter
        list.divider = null
        list.setSelector(android.R.color.transparent)
        list.clipToPadding = false
        list.setPadding(0, dp(4), 0, dp(100))
        list.setOnItemClickListener { _, _, pos, _ -> openChat(friends[pos].name) }
        emptyText = TextView(this)
        emptyText.gravity = Gravity.CENTER
        emptyText.textSize = 16f
        emptyText.setTextColor(cSub)
        emptyText.setLineSpacing(0f, 1.3f)
        val body = FrameLayout(this)
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        body.addView(emptyText, FrameLayout.LayoutParams(-1, -1))
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        homeView.addView(col, FrameLayout.LayoutParams(-1, -1))

        val fab = ImageButton(this)
        fab.setImageResource(R.drawable.ic_plus)
        fab.scaleType = ImageView.ScaleType.CENTER
        fab.background = circleBg(cAccent)
        fab.elevation = dp(6).toFloat()
        fab.setOnClickListener { if (token.isEmpty()) showSignup() else showAddFriend() }
        homeView.addView(fab, FrameLayout.LayoutParams(dp(62), dp(62), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(22), dp(26)) })

        panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.setPadding(dp(16), dp(14), dp(16), dp(10))
        panel.background = roundBg(cCard, 20)
        panel.elevation = dp(12).toFloat()
        panel.visibility = View.GONE
        homeView.addView(panel, FrameLayout.LayoutParams(dp(300), -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(72), dp(12), 0) })
    }

    private fun refreshHomeUi() {
        val loggedIn = token.isNotEmpty()
        bellHolder.visibility = if (loggedIn) View.VISIBLE else View.GONE
        badge.visibility = if (requests.isEmpty()) View.GONE else View.VISIBLE
        badge.text = requests.size.toString()
        friendAdapter.notifyDataSetChanged()
        emptyText.text = when {
            !loggedIn -> "Welcome!\nTap + to create an account"
            friends.isEmpty() -> "No chats yet\nTap + to add someone"
            else -> ""
        }
        if (panel.visibility == View.VISIBLE) renderPanel()
    }

    private fun renderPanel() {
        panel.removeAllViews()
        val head = TextView(this)
        head.text = "Friend requests"
        head.textSize = 16f
        head.setTextColor(cText)
        head.setTypeface(null, Typeface.BOLD)
        head.setPadding(0, 0, 0, dp(8))
        panel.addView(head)
        if (requests.isEmpty()) {
            val t = TextView(this)
            t.text = "Nothing new"
            t.setTextColor(cSub)
            t.setPadding(0, dp(4), 0, dp(8))
            panel.addView(t)
            return
        }
        for (name in requests) {
            val label = TextView(this)
            label.text = name
            label.textSize = 16f
            label.setTextColor(cText)
            label.setTypeface(null, Typeface.BOLD)
            val sub = TextView(this)
            sub.text = "wants to add you"
            sub.textSize = 13f
            sub.setTextColor(cSub)
            val who = LinearLayout(this)
            who.orientation = LinearLayout.VERTICAL
            who.addView(label)
            who.addView(sub)
            val top = LinearLayout(this)
            top.orientation = LinearLayout.HORIZONTAL
            top.gravity = Gravity.CENTER_VERTICAL
            top.addView(avatar(name, 40))
            top.addView(who, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(12), 0, 0, 0) })

            val buttons = LinearLayout(this)
            buttons.orientation = LinearLayout.HORIZONTAL
            buttons.gravity = Gravity.END
            buttons.setPadding(0, dp(8), 0, 0)
            buttons.addView(pill("Decline", false) { respond(name, false) })
            buttons.addView(pill("Accept", true) { respond(name, true) }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, 0, 0) })

            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.setPadding(0, dp(6), 0, dp(10))
            item.addView(top)
            item.addView(buttons)
            panel.addView(item)
        }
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

    private fun errorView(): TextView {
        val t = TextView(this)
        t.setTextColor(Color.parseColor("#DC2626"))
        t.setPadding(0, dp(6), 0, 0)
        return t
    }

    private fun saveSession(j: JSONObject) {
        token = j.getString("token")
        me = j.getString("username")
        prefs.edit().putString("server", server).putString("token", token).putString("me", me).apply()
        refreshHomeUi()
        poll()
    }

    // Makes sure we know where the server is before sending anything
    private fun withServer(errorT: TextView, run: () -> Unit) {
        if (server.isNotEmpty()) { run(); return }
        refreshServer(force = true) {
            if (server.isEmpty()) {
                errorT.text = if (auto) "Can't find the server right now" else "Enter the server address"
            } else {
                run()
            }
        }
    }

    private fun submitAuth(path: String, body: JSONObject, errorT: TextView, dlg: AlertDialog, retry: Boolean) {
        errorT.text = ""
        api("POST", path, body) { code, j ->
            if (code == 200) {
                saveSession(j)
                dlg.dismiss()
            } else if ((code == -1 || code >= 500) && retry && auto) {
                // The address may have changed: look it up again and retry once
                val old = server
                refreshServer(force = true) {
                    if (server != old) submitAuth(path, body, errorT, dlg, false)
                    else errorT.text = "Can't reach the server"
                }
            } else {
                errorT.text = j.optString("error", "Can't reach the server")
            }
        }
    }

    private fun showSignup() {
        val serverE = field("Server address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        serverE.setText(server)
        val emailE = field("Gmail address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val userE = field("Username")
        val passE = field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val errorT = errorView()
        val views = ArrayList<View>()
        if (!auto) views.add(serverE)
        views.add(emailE)
        views.add(userE)
        views.add(passE)
        views.add(errorT)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Create account")
            .setView(form(*views.toTypedArray()))
            .setPositiveButton("Create", null)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Log in instead") { _, _ -> showLogin() }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!auto) server = serverE.text.toString().trim()
                val body = JSONObject()
                    .put("email", emailE.text.toString().trim())
                    .put("username", userE.text.toString().trim())
                    .put("password", passE.text.toString())
                withServer(errorT) { submitAuth("/signup", body, errorT, dlg, true) }
            }
        }
        dlg.show()
    }

    private fun showLogin() {
        val serverE = field("Server address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        serverE.setText(server)
        val userE = field("Username")
        val passE = field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val errorT = errorView()
        val views = ArrayList<View>()
        if (!auto) views.add(serverE)
        views.add(userE)
        views.add(passE)
        views.add(errorT)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Log in")
            .setView(form(*views.toTypedArray()))
            .setPositiveButton("Log in", null)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Create account") { _, _ -> showSignup() }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!auto) server = serverE.text.toString().trim()
                val body = JSONObject()
                    .put("username", userE.text.toString().trim())
                    .put("password", passE.text.toString())
                withServer(errorT) { submitAuth("/login", body, errorT, dlg, true) }
            }
        }
        dlg.show()
    }

    private fun showAddFriend() {
        val userE = field("Their username")
        val errorT = errorView()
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
                        errorT.text = j.optString("error", "Can't reach the server")
                    }
                }
            }
        }
        dlg.show()
    }

    // Long-press the "Chats" title
    private fun showMenu() {
        val items = ArrayList<String>()
        if (token.isNotEmpty()) items.add("Log out")
        items.add("Server address")
        AlertDialog.Builder(this)
            .setItems(items.toTypedArray()) { _, i ->
                if (items[i] == "Log out") logout() else showServerDialog()
            }
            .show()
    }

    private fun showServerDialog() {
        val e = field("Server address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        e.setText(server)
        val b = AlertDialog.Builder(this)
            .setTitle("Server address")
            .setView(form(e))
            .setPositiveButton("Use this") { _, _ ->
                server = e.text.toString().trim()
                prefs.edit().putString("server", server).putBoolean("manual", true).apply()
            }
            .setNegativeButton("Cancel", null)
        if (auto) {
            b.setNeutralButton("Automatic") { _, _ ->
                prefs.edit().putBoolean("manual", false).apply()
                refreshServer(force = true)
            }
        }
        b.show()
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
            val r = dp(18).toFloat()
            val s = dp(5).toFloat()
            val radii = if (mine) floatArrayOf(r, r, r, r, s, s, r, r) else floatArrayOf(r, r, r, r, r, r, s, s)

            val tv = TextView(this@MainActivity)
            tv.text = m.text
            tv.textSize = 16f
            tv.maxWidth = dp(270)
            tv.setPadding(dp(14), dp(9), dp(14), dp(9))
            tv.setTextColor(if (mine) Color.WHITE else cText)
            tv.background = GradientDrawable().apply {
                setColor(if (mine) cAccent else cCard)
                cornerRadii = radii
            }
            val row = LinearLayout(this@MainActivity)
            row.orientation = LinearLayout.VERTICAL
            row.gravity = if (mine) Gravity.END else Gravity.START
            row.setPadding(dp(12), dp(3), dp(12), dp(3))
            row.addView(tv)
            if (m.ts > 0) {
                val t = TextView(this@MainActivity)
                t.text = timeFmt.format(Date(m.ts * 1000))
                t.textSize = 11f
                t.setTextColor(cSub)
                t.setPadding(dp(6), dp(2), dp(6), 0)
                row.addView(t)
            }
            return row
        }
    }

    private fun buildChat() {
        chatView = LinearLayout(this)
        chatView.orientation = LinearLayout.VERTICAL

        val back = ImageButton(this)
        back.setImageResource(R.drawable.ic_back)
        back.scaleType = ImageView.ScaleType.CENTER
        back.background = null
        back.setOnClickListener { closeChat() }
        chatAvatarHolder = FrameLayout(this)
        chatTitle = TextView(this)
        chatTitle.textSize = 19f
        chatTitle.setTextColor(cText)
        chatTitle.setTypeface(null, Typeface.BOLD)
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(4), dp(8), dp(16), dp(8))
        bar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(chatAvatarHolder, LinearLayout.LayoutParams(dp(40), dp(40)))
        bar.addView(chatTitle, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(12), 0, 0, 0) })
        chatView.addView(bar)

        banner2 = makeBanner()
        chatView.addView(banner2)

        chatAdapter = ChatAdapter()
        chatList = ListView(this)
        chatList.adapter = chatAdapter
        chatList.divider = null
        chatList.setSelector(android.R.color.transparent)
        chatList.clipToPadding = false
        chatList.setPadding(0, dp(8), 0, dp(8))
        chatView.addView(chatList, LinearLayout.LayoutParams(-1, 0, 1f))

        val input = EditText(this)
        input.hint = "Message"
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.maxLines = 4
        input.setPadding(dp(18), dp(11), dp(18), dp(11))
        input.background = roundBg(cBg, 24)

        val send = ImageButton(this)
        send.setImageResource(R.drawable.ic_send)
        send.scaleType = ImageView.ScaleType.CENTER
        send.background = circleBg(cAccent)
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
        bottom.setPadding(dp(10), dp(8), dp(10), dp(8))
        bottom.setBackgroundColor(cCard)
        bottom.elevation = dp(4).toFloat()
        bottom.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(send, LinearLayout.LayoutParams(dp(46), dp(46)).apply { setMargins(dp(8), 0, 0, 0) })
        chatView.addView(bottom)
    }

    private fun openChat(name: String) {
        chatWith = name
        lastId = 0
        msgs.clear()
        chatAdapter.notifyDataSetChanged()
        chatTitle.text = name
        chatAvatarHolder.removeAllViews()
        chatAvatarHolder.addView(avatar(name, 40), FrameLayout.LayoutParams(-1, -1))
        panel.visibility = View.GONE
        homeView.visibility = View.GONE
        chatView.visibility = View.VISIBLE
        poll()
    }

    private fun closeChat() {
        chatWith = null
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(chatView.windowToken, 0)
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
