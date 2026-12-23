package com.engel.chat

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BoxItem(val key: String, val title: String, val last: String, val lastFrom: String, val isGroup: Boolean)
data class Prefs(val mentions: Boolean = true, val images: Boolean = true, val calls: Boolean = true, val voice: Boolean = true)
data class Friend(val name: String, val last: String, val lastFrom: String, val avatarV: Int = 0,
                  val unread: Int = 0, val lastTs: Long = 0, val status: String = "", val muted: Boolean = false, val prefs: Prefs = Prefs(), val box: String = "")
data class ImgInfo(val id: String, val w: Int, val h: Int, val size: Int)
data class Msg(val id: Int, val from: String, val text: String, val ts: Long, val image: ImgInfo? = null)
data class Group(val id: Int, val name: String, val count: Int, val last: String, val lastFrom: String, val members: List<String> = listOf(),
                 val unread: Int = 0, val lastTs: Long = 0, val muted: Boolean = false, val prefs: Prefs = Prefs(), val box: String = "")
data class Found(val name: String, val status: String, val avatarV: Int = 0)
data class Note(val kind: String, val text: String, val who: String = "", val groupId: Int = 0, val groupName: String = "", val id: Int = 0, val ts: Long = 0)
data class MenuEntry(val label: String, val color: Int, val action: () -> Unit)

// Small arrow used by the long-press menu
private class TriangleView(context: Context, private val color: Int, private val down: Boolean = false) : View(context) {
    override fun onDraw(canvas: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = color
        val path = Path()
        if (down) {
            path.moveTo(0f, 0f)
            path.lineTo(width.toFloat(), 0f)
            path.lineTo(width / 2f, height.toFloat())
        } else {
            path.moveTo(width.toFloat(), 0f)
            path.lineTo(width.toFloat(), height.toFloat())
            path.lineTo(0f, height / 2f)
        }
        path.close()
        canvas.drawPath(path, p)
    }
}

// Gray pill with a round knob: yellow on the right = on, red on the left = off
private class SwitchView(context: Context, private var on: Boolean, private val onChange: (Boolean) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        setOnClickListener {
            on = !on
            invalidate()
            onChange(on)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = Color.parseColor("#B3B3B3")
        canvas.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
        paint.color = if (on) Color.parseColor("#FFD966") else Color.parseColor("#FF6B6B")
        val rad = h / 2 - h * 0.15f
        canvas.drawCircle(if (on) w - h / 2 else h / 2, h / 2, rad, paint)
    }
}

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var root: FrameLayout

    private var server = ""
    private var token = ""
    private var me = ""
    private var lastRefresh = 0L

    private var friends = listOf<Friend>()
    private var groups = listOf<Group>()
    private var tab = 0
    private var requests = listOf<String>()
    private var chatWith: String? = null
    private var lastId = 0
    private val msgs = mutableListOf<Msg>()
    private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

    // Home screen
    private lateinit var homeView: FrameLayout
    private lateinit var bodyView: FrameLayout
    private lateinit var friendAdapter: FriendAdapter
    private lateinit var groupAdapter: GroupAdapter
    private lateinit var friendList: ListView
    private lateinit var titleView: TextView
    private var navSlots: List<LinearLayout> = listOf()
    private var addOverlay: View? = null
    private lateinit var emptyText: TextView
    private lateinit var bellHolder: FrameLayout
    private lateinit var badge: TextView
    private lateinit var noteAdapter: NoteAdapter
    private lateinit var searchBtn: ImageButton
    private lateinit var moreBtn: ImageButton
    private var visibleFriends = listOf<Friend>()
    private var visibleGroups = listOf<Group>()
    private lateinit var boxView: FrameLayout
    private lateinit var boxTitle: TextView
    private lateinit var boxAdapter: BoxAdapter
    private lateinit var boxEmpty: TextView
    private var boxKind = "archived"
    private var boxItems = listOf<BoxItem>()
    private lateinit var gradBg: GradientDrawable
    private lateinit var whiteBg: GradientDrawable
    private val cPreview = Color.parseColor("#A9A9BE")
    private val cYellow = Color.parseColor("#FFD84D")
    private lateinit var chatBottom: LinearLayout
    private lateinit var chatReadOnly: TextView
    private var notes = listOf<Note>()
    private var groupNotes = listOf<Note>()
    private var sysText = ""
    private var sysId = 0
    private var sysTs = 0L
    private var seenNote = 0
    private var seenSys = 0
    private var myBio = ""
    private var myStatus = ""
    private var myAvatarV = 0
    private var nameWait = 0L
    private var shownAvatar = ""
    private val avatarVers = HashMap<String, Int>()
    private val avatarCache = HashMap<String, Bitmap>()
    private val avatarLoading = HashSet<String>()
    private val avatarFail = HashMap<String, Long>()
    private lateinit var profileScroll: ScrollView
    private lateinit var barSpacer: View
    private lateinit var pAvatarHolder: FrameLayout
    private lateinit var pBubble: TextView
    private lateinit var pName: TextView
    private lateinit var pFriends: TextView
    private lateinit var pBio: TextView
    private lateinit var otherView: LinearLayout
    private lateinit var oAvatarHolder: FrameLayout
    private lateinit var oBubble: TextView
    private lateinit var oName: TextView
    private lateinit var oFriends: TextView
    private lateinit var oBio: TextView
    private lateinit var oAction: FrameLayout
    private var otherUser = ""
    private var otherName = ""
    private var otherRel = "loading"
    private var otherBioText = ""
    private var otherStatusText = ""
    private var otherAvatarV = 0
    private var otherFriendCount = 0
    private var shownOther = ""
    private lateinit var banner1: TextView
    private var menuOverlay: View? = null

    // Search screen
    private lateinit var searchView: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchEmpty: TextView
    private lateinit var searchAdapter: SearchAdapter
    private var found = listOf<Found>()
    private val searchRunnable = Runnable { runSearch() }

    // Chat screen
    private lateinit var chatView: LinearLayout
    private lateinit var chatTitle: TextView
    private lateinit var chatAvatarHolder: FrameLayout
    private lateinit var chatList: ListView
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var banner2: TextView

    // Fonts (Montserrat, bundled in assets/fonts)
    private var fBold: Typeface = Typeface.DEFAULT_BOLD
    private var fSemi: Typeface = Typeface.DEFAULT_BOLD
    private var fReg: Typeface = Typeface.DEFAULT

    // Palette
    private val cBg = Color.parseColor("#F0F1F3")
    private val cCard = Color.WHITE
    private val cText = Color.parseColor("#1B1D21")
    private val cSub = Color.parseColor("#6B7280")
    private val cAccent = Color.parseColor("#5046E5")
    private val cWarn = Color.parseColor("#F59E0B")
    private val cGray = Color.parseColor("#B3B3B3")
    private val cDark = Color.parseColor("#737373")
    private val cCoral = Color.parseColor("#FF5C5C")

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

    private fun loadFonts() {
        try {
            fBold = Typeface.createFromAsset(assets, "fonts/Montserrat-Bold.ttf")
            fSemi = Typeface.createFromAsset(assets, "fonts/Montserrat-SemiBold.ttf")
            fReg = Typeface.createFromAsset(assets, "fonts/Montserrat-Regular.ttf")
        } catch (e: Exception) {
        }
    }

    // Black circle with a white person (shown until someone adds a photo)
    private fun defaultAvatar(sizeDp: Int): ImageView {
        val iv = ImageView(this)
        iv.setImageResource(R.drawable.ic_person)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        val p = dp(sizeDp) / 5
        iv.setPadding(p, p, p, p)
        iv.background = circleBg(Color.BLACK)
        iv.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return iv
    }

    // A person's profile photo (round) or the default picture
    private fun avatar(name: String, sizeDp: Int): ImageView {
        val v = avatarVers[name.lowercase()] ?: 0
        val bmp = if (v > 0) avatarBitmap(name, v) else null
        if (bmp == null) return defaultAvatar(sizeDp)
        val iv = ImageView(this)
        iv.setImageBitmap(bmp)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return iv
    }

    // Same as avatar(), but tapping it opens that person's profile
    private fun avatarLink(name: String, sizeDp: Int): ImageView {
        val iv = avatar(name, sizeDp)
        iv.setOnClickListener { openProfile(name) }
        return iv
    }

    private fun pill(label: String, filled: Boolean, onClick: () -> Unit): TextView {
        val t = TextView(this)
        t.text = label
        t.textSize = 14f
        t.gravity = Gravity.CENTER
        t.typeface = fBold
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
        b.typeface = fSemi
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

    @Suppress("DEPRECATION")
    private fun setBars(top: Int, bottom: Int) {
        window.statusBarColor = top
        window.navigationBarColor = bottom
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
        seenNote = prefs.getInt("seen_note", 0)
        seenSys = prefs.getInt("seen_sys", 0)
        loadFonts()

        setBars(cGray, cGray)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        root = FrameLayout(this)
        root.setBackgroundColor(cBg)
        setContentView(root)
        buildHome()
        buildChat()
        buildSearch()
        buildOther()
        buildBox()
        buildCall()
        root.addView(homeView, FrameLayout.LayoutParams(-1, -1))
        root.addView(boxView, FrameLayout.LayoutParams(-1, -1))
        root.addView(chatView, FrameLayout.LayoutParams(-1, -1))
        root.addView(searchView, FrameLayout.LayoutParams(-1, -1))
        root.addView(otherView, FrameLayout.LayoutParams(-1, -1))
        root.addView(callView, FrameLayout.LayoutParams(-1, -1))
        chatView.visibility = View.GONE
        searchView.visibility = View.GONE
        otherView.visibility = View.GONE
        boxView.visibility = View.GONE
        callView.visibility = View.GONE
        refreshHomeUi()
        refreshServer(force = true)
        ready = true
        pruneImageCache()
        startNotifier()
        handleIntent(intent)
    }

    // ---------- notifications ----------

    // Asks for notification permission (Android 13+) and registers this phone for push notifications
    private fun startNotifier() {
        if (token.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        registerPush()
    }

    private fun registerPush() {
        try {
            if (com.google.firebase.FirebaseApp.getApps(this).isEmpty()) return
            com.google.firebase.messaging.FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                val ft = if (task.isSuccessful) task.result else null
                if (ft != null) {
                    prefs.edit().putString("fcm_token", ft).apply()
                    api("POST", "/fcm/register", JSONObject().put("token", ft)) { _, _ -> }
                }
            }
        } catch (e: Exception) {
        }
    }

    // Opens the right screen when you tap a notification
    private fun handleIntent(i: Intent?) {
        if (i == null || token.isEmpty()) return
        val chat = i.getStringExtra("chat")
        if (chat != null) {
            i.removeExtra("chat")
            openChat(chat)
        }
        if (i.getStringExtra("system") != null) {
            i.removeExtra("system")
            openChatKey("sys", "System")
        }
        val gid = i.getStringExtra("group_id")
        if (gid != null) {
            val gname = i.getStringExtra("group_name") ?: "Group"
            i.removeExtra("group_id")
            i.removeExtra("group_name")
            openChatKey("g:" + gid, gname)
        }
        if (i.getStringExtra("requests") != null) {
            i.removeExtra("requests")
            setTab(2)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (ready) handleIntent(intent)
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
        AppState.foreground = true
        ui.removeCallbacks(ticker)
        ui.post(ticker)
    }

    override fun onPause() {
        AppState.foreground = false
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    private fun poll() {
        if (!ready || token.isEmpty()) return
        if (server.isEmpty()) { refreshServer(); return }
        // is someone calling me?
        if (callId.isEmpty()) {
            api("GET", "/call/current") { code, j ->
                if (code == 200 && callId.isEmpty()) handleCallInfo(j.optJSONObject("call"))
            }
        }
        val who = chatWith
        if (who == null) {
            api("GET", "/overview") { code, j ->
                if (code == 401) {
                    logout()
                } else if (code == 200 && chatWith == null) {
                    me = j.optString("me", me)
                    val arr = j.getJSONArray("friends")
                    friends = (0 until arr.length()).map {
                        // New servers send objects; old ones send just the name
                        val item = arr.get(it)
                        if (item is JSONObject) {
                            val av = item.optInt("avatar_v", 0)
                            avatarVers[item.getString("username").lowercase()] = av
                            Friend(item.getString("username"), item.optString("last", ""), item.optString("last_from", ""), av,
                                item.optInt("unread", 0), item.optLong("last_ts", 0), item.optString("status", ""),
                                item.optBoolean("muted", false), parsePrefs(item.optJSONObject("notif")), item.optString("box", ""))
                        } else {
                            Friend(item.toString(), "", "")
                        }
                    }
                    requests = j.getJSONArray("requests").strings()
                    val nArr = j.optJSONArray("notes")
                    groupNotes = if (nArr == null) listOf() else (0 until nArr.length()).map {
                        val o = nArr.getJSONObject(it)
                        Note("group", "", o.optString("by"), o.optInt("group_id"), o.optString("group_name"), o.optInt("id"), o.optLong("ts", 0))
                    }
                    sysText = j.optString("system_text", "")
                    sysId = j.optInt("system_id", 0)
                    sysTs = j.optLong("system_ts", 0)
                    val pr = j.optJSONObject("profile")
                    if (pr != null) {
                        myBio = pr.optString("bio", "")
                        myStatus = pr.optString("status", "")
                        myAvatarV = pr.optInt("avatar_v", 0)
                        nameWait = pr.optLong("name_wait", 0)
                        avatarVers[me.lowercase()] = myAvatarV
                    }
                    refreshHomeUi()
                }
            }
            if (tab == 1) {
                api("GET", "/groups") { code, j ->
                    if (code == 200 && chatWith == null) {
                        val arr = j.getJSONArray("groups")
                        groups = (0 until arr.length()).map {
                            val o = arr.getJSONObject(it)
                            Group(o.getInt("id"), o.getString("name"), o.getInt("count"),
                                o.optString("last", ""), o.optString("last_from", ""),
                                o.optJSONArray("members")?.strings() ?: listOf(),
                                o.optInt("unread", 0), o.optLong("last_ts", 0), o.optBoolean("muted", false),
                                parsePrefs(o.optJSONObject("notif")), o.optString("box", ""))
                        }
                        refreshHomeUi()
                    }
                }
            }
        } else {
            val path = when {
                who == "sys" -> "/system?since=$lastId"
                who.startsWith("g:") -> "/groups/messages?group=" + who.substring(2) + "&since=" + lastId
                else -> "/messages?with=$who&since=$lastId"
            }
            api("GET", path) { code, j ->
                if (code == 401) {
                    logout()
                } else if (code == 404 && who.startsWith("g:") && chatWith == who) {
                    toast("You're no longer in this group")
                    closeChat()
                } else if (code == 403 && !who.startsWith("g:") && who != "sys" && chatWith == who) {
                    toast("This chat is no longer available")
                    closeChat()
                } else if (code == 200 && chatWith == who) {
                    val arr = j.getJSONArray("messages")
                    var added = false
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val id = o.getInt("id")
                        if (id > lastId) {
                            val im = o.optJSONObject("image")
                            msgs.add(Msg(id, o.getString("from"), o.getString("text"), o.optLong("ts", 0),
                                if (im == null) null else ImgInfo(im.optString("id"), im.optInt("w"), im.optInt("h"), im.optInt("size"))))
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

    // ---------- chats screen ----------

    // "Just now", "Recently", a time for today, "Yesterday", or a date
    private fun timeLabel(ts: Long): String {
        if (ts <= 0) return ""
        val ms = ts * 1000
        val diff = System.currentTimeMillis() - ms
        if (diff < 60000) return "Just now"
        if (diff < 15 * 60000) return "Recently"
        val then = java.util.Calendar.getInstance()
        then.timeInMillis = ms
        val day = java.util.Calendar.getInstance()
        if (then.get(java.util.Calendar.YEAR) == day.get(java.util.Calendar.YEAR) &&
            then.get(java.util.Calendar.DAY_OF_YEAR) == day.get(java.util.Calendar.DAY_OF_YEAR)
        ) return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ms))
        day.add(java.util.Calendar.DAY_OF_YEAR, -1)
        if (then.get(java.util.Calendar.YEAR) == day.get(java.util.Calendar.YEAR) &&
            then.get(java.util.Calendar.DAY_OF_YEAR) == day.get(java.util.Calendar.DAY_OF_YEAR)
        ) return "Yesterday"
        return SimpleDateFormat("d/M/yyyy", Locale.getDefault()).format(Date(ms))
    }

    private fun smallIcon(res: Int, sizeDp: Int): ImageView {
        val iv = ImageView(this)
        iv.setImageResource(res)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return iv
    }

    // One row of the chats and groups lists
    private fun buildRow(title: String, last: String, lastFrom: String, trailing: String, isGroup: Boolean,
                         ts: Long, unread: Int, muted: Boolean, status: String): FrameLayout {
        val name = TextView(this)
        name.text = title
        name.textSize = 22f
        name.typeface = fBold
        name.setTextColor(Color.WHITE)
        name.maxLines = 1
        name.ellipsize = TextUtils.TruncateAt.END

        val mineLast = lastFrom.equals(me, ignoreCase = true)
        val pText = when {
            last.isEmpty() -> "No messages yet"
            lastFrom.isEmpty() -> last
            mineLast -> "You: " + last
            else -> lastFrom + ": " + last
        }
        val lastT = TextView(this)
        lastT.text = pText.replace("\n", " ")
        lastT.textSize = 15f
        lastT.typeface = fBold
        lastT.setTextColor(cPreview)
        lastT.maxLines = 1
        lastT.ellipsize = TextUtils.TruncateAt.END
        lastT.maxWidth = (resources.displayMetrics.widthPixels * 0.48f).toInt()
        val previewRow = LinearLayout(this)
        previewRow.orientation = LinearLayout.HORIZONTAL
        previewRow.gravity = Gravity.CENTER_VERTICAL
        previewRow.setPadding(0, dp(3), 0, 0)
        previewRow.addView(lastT)
        // ticks on your own last message: gray = sent, blue = they got it, blue + check = they read it
        if (!isGroup && mineLast && last.isNotEmpty() && status.isNotEmpty()) {
            val res = when (status) {
                "read" -> R.drawable.ic_tick_read
                "delivered" -> R.drawable.ic_tick_delivered
                else -> R.drawable.ic_tick_sent
            }
            previewRow.addView(smallIcon(res, 17), LinearLayout.LayoutParams(dp(17), dp(17)).apply { setMargins(dp(6), 0, 0, 0) })
        }
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.addView(name)
        col.addView(previewRow)

        // right side: time, then the muted bell or the new-message dot
        val timeT = TextView(this)
        timeT.text = timeLabel(ts)
        timeT.textSize = 15f
        timeT.typeface = fReg
        timeT.setTextColor(Color.WHITE)
        timeT.gravity = Gravity.END
        val flags = LinearLayout(this)
        flags.orientation = LinearLayout.HORIZONTAL
        flags.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        flags.setPadding(0, dp(6), 0, 0)
        if (trailing.isNotEmpty()) {
            val cnt = TextView(this)
            cnt.text = trailing
            cnt.textSize = 14f
            cnt.typeface = fBold
            cnt.setTextColor(Color.WHITE)
            flags.addView(cnt, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        }
        if (muted) {
            flags.addView(smallIcon(R.drawable.ic_bell_off, 22), LinearLayout.LayoutParams(dp(22), dp(22)))
        } else if (unread > 0) {
            val dot = View(this)
            dot.background = circleBg(cYellow)
            flags.addView(dot, LinearLayout.LayoutParams(dp(14), dp(14)))
            if (unread > 1) {
                val plus = TextView(this)
                plus.text = "+"
                plus.textSize = 16f
                plus.typeface = fBold
                plus.setTextColor(cYellow)
                plus.setPadding(dp(2), 0, 0, 0)
                flags.addView(plus)
            }
        }
        val right = LinearLayout(this)
        right.orientation = LinearLayout.VERTICAL
        right.gravity = Gravity.END
        right.addView(timeT)
        right.addView(flags)

        val card = LinearLayout(this)
        card.orientation = LinearLayout.HORIZONTAL
        card.gravity = Gravity.CENTER_VERTICAL
        card.minimumHeight = dp(78)
        card.setPadding(dp(16), dp(12), dp(16), dp(12))
        card.addView(if (isGroup) defaultAvatar(52) else avatarLink(title, 52))
        card.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(14), 0, dp(8), 0) })
        card.addView(right, LinearLayout.LayoutParams(-2, -2))

        val outer = FrameLayout(this)
        outer.addView(card, FrameLayout.LayoutParams(-1, -2))
        return outer
    }

    private fun friendRow(f: Friend) = buildRow(f.name, f.last, f.lastFrom, "", false, f.lastTs, f.unread, f.muted, f.status)

    private fun groupRow(g: Group) = buildRow(g.name, g.last, g.lastFrom, g.count.toString() + "P", true, g.lastTs, g.unread, g.muted, "")

    private inner class FriendAdapter : BaseAdapter() {
        override fun getCount() = visibleFriends.size
        override fun getItem(position: Int): Any = visibleFriends[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
            friendRow(visibleFriends[position])
    }

    private inner class GroupAdapter : BaseAdapter() {
        override fun getCount() = visibleGroups.size
        override fun getItem(position: Int): Any = visibleGroups[position]
        override fun getItemId(position: Int) = visibleGroups[position].id.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
            groupRow(visibleGroups[position])
    }

    private fun setTab(t: Int) {
        if (t == 3 && token.isEmpty()) {
            toast("Log in to see your profile")
            showLogin()
            return
        }
        dismissMenu()
        dismissAdd()
        tab = t
        titleView.text = when (t) { 0 -> "Chats"; 1 -> "Groups"; 2 -> "Notifications"; else -> "Profile" }
        titleView.textSize = if (t == 2) 24f else 32f
        titleView.gravity = if (t == 3) Gravity.CENTER else (Gravity.START or Gravity.CENTER_VERTICAL)
        barSpacer.visibility = if (t == 3) View.INVISIBLE else View.GONE
        searchBtn.visibility = if (t >= 2) View.GONE else View.VISIBLE
        friendList.adapter = when (t) { 0 -> friendAdapter; 1 -> groupAdapter; else -> noteAdapter }
        friendList.visibility = if (t == 3) View.GONE else View.VISIBLE
        profileScroll.visibility = if (t == 3) View.VISIBLE else View.GONE
        bodyView.background = if (t == 3) whiteBg else gradBg
        moreBtn.setImageResource(if (t == 3) R.drawable.ic_more else R.drawable.ic_more_round)
        if (t == 2) markSeen()
        if (t == 3) renderProfile()
        for ((i, slot) in navSlots.withIndex()) {
            slot.getChildAt(1).visibility = if (i == t) View.VISIBLE else View.INVISIBLE
        }
        refreshHomeUi()
        poll()
    }

    private fun onAddTapped() {
        if (token.isEmpty()) showSignup() else showAddMenu()
    }

    // ---------- notifications panel ----------

    private fun rebuildNotes() {
        val list = ArrayList<Note>()
        if (sysId > 0) list.add(Note("system", sysText, ts = sysTs))
        for (r in requests) list.add(Note("request", "", r))
        list.addAll(groupNotes.sortedByDescending { it.id })
        notes = list
    }

    private fun markSeen() {
        val newNote = maxOf(seenNote, groupNotes.maxOfOrNull { it.id } ?: 0)
        val newSys = maxOf(seenSys, sysId)
        if (newNote != seenNote || newSys != seenSys) {
            seenNote = newNote
            seenSys = newSys
            prefs.edit().putInt("seen_note", seenNote).putInt("seen_sys", seenSys).apply()
        }
    }

    private fun clearNotes() {
        groupNotes = listOf()
        refreshHomeUi()
        api("POST", "/notes/clear", JSONObject()) { _, _ -> poll() }
    }

    private fun openNote(n: Note) {
        when (n.kind) {
            "system" -> openChatKey("sys", "System")
            "group" -> openChatKey("g:" + n.groupId, n.groupName)
        }
    }

    private fun iconAvatar(res: Int, bg: Int, sizeDp: Int): ImageView {
        val iv = ImageView(this)
        iv.setImageResource(res)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        val p = dp(sizeDp) / 5
        iv.setPadding(p, p, p, p)
        iv.background = circleBg(bg)
        iv.layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        return iv
    }

    private fun bellAvatar(sizeDp: Int) = iconAvatar(R.drawable.ic_bell_white, cAccent, sizeDp)

    private fun groupAvatar(sizeDp: Int) = iconAvatar(R.drawable.ic_nav_people, Color.BLACK, sizeDp)

    private fun circleButton(icon: Int, color: Int, sizeDp: Int, onClick: () -> Unit): ImageView {
        val b = ImageView(this)
        b.setImageResource(icon)
        b.scaleType = ImageView.ScaleType.FIT_CENTER
        val p = dp(sizeDp) / 4
        b.setPadding(p, p, p, p)
        b.background = circleBg(color)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun buildNoteRow(index: Int, n: Note): FrameLayout {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.HORIZONTAL
        card.gravity = Gravity.CENTER_VERTICAL
        card.minimumHeight = dp(78)
        card.setPadding(dp(16), dp(12), dp(16), dp(12))

        fun timeView(): TextView {
            val t = TextView(this)
            t.text = timeLabel(n.ts)
            t.textSize = 15f
            t.typeface = fReg
            t.setTextColor(Color.WHITE)
            t.gravity = Gravity.END
            return t
        }

        when (n.kind) {
            "system" -> {
                val name = TextView(this)
                name.text = "System"
                name.textSize = 22f
                name.typeface = fBold
                name.setTextColor(Color.WHITE)
                val prev = TextView(this)
                prev.text = n.text.replace("\n", " ")
                prev.textSize = 15f
                prev.typeface = fBold
                prev.setTextColor(cPreview)
                prev.maxLines = 1
                prev.ellipsize = TextUtils.TruncateAt.END
                prev.setPadding(0, dp(3), 0, 0)
                val col = LinearLayout(this)
                col.orientation = LinearLayout.VERTICAL
                col.addView(name)
                col.addView(prev)
                card.addView(bellAvatar(52))
                card.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(14), 0, dp(8), 0) })
                if (n.ts > 0) card.addView(timeView(), LinearLayout.LayoutParams(-2, -2))
            }
            "request" -> {
                val t = TextView(this)
                t.text = n.who + " has sent you a friend request"
                t.textSize = 16f
                t.typeface = fBold
                t.setTextColor(Color.WHITE)
                t.maxLines = 3
                card.addView(avatarLink(n.who, 52))
                card.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(14), 0, dp(10), 0) })
                card.addView(circleButton(R.drawable.ic_close, Color.parseColor("#FF6B6B"), 42) { respond(n.who, false) },
                    LinearLayout.LayoutParams(dp(42), dp(42)))
                card.addView(circleButton(R.drawable.ic_check, cAccent, 42) { respond(n.who, true) },
                    LinearLayout.LayoutParams(dp(42), dp(42)).apply { setMargins(dp(8), 0, 0, 0) })
            }
            else -> {
                val t = TextView(this)
                t.text = "Hey " + me + ", you've been added to " + n.groupName + " by " + n.who
                t.textSize = 16f
                t.typeface = fBold
                t.setTextColor(Color.WHITE)
                t.maxLines = 3
                card.addView(groupAvatar(52))
                card.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(14), 0, dp(8), 0) })
                if (n.ts > 0) card.addView(timeView(), LinearLayout.LayoutParams(-2, -2))
            }
        }
        val outer = FrameLayout(this)
        outer.addView(card, FrameLayout.LayoutParams(-1, -2))
        return outer
    }

    private inner class NoteAdapter : BaseAdapter() {
        override fun getCount() = notes.size
        override fun getItem(position: Int): Any = notes[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
            buildNoteRow(position, notes[position])
    }

    private fun navIcon(res: Int): ImageView {
        val iv = ImageView(this)
        iv.setImageResource(res)
        return iv
    }

    private fun navSlot(content: View, sizeDp: Int, active: Boolean, onClick: () -> Unit): LinearLayout {
        val slot = LinearLayout(this)
        slot.orientation = LinearLayout.VERTICAL
        slot.gravity = Gravity.CENTER
        slot.addView(content, LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)))
        val ind = View(this)
        ind.background = roundBg(cAccent, 4)
        ind.visibility = if (active) View.VISIBLE else View.INVISIBLE
        slot.addView(ind, LinearLayout.LayoutParams(dp(18), dp(7)).apply { setMargins(0, dp(2), 0, 0) })
        slot.setOnClickListener { onClick() }
        return slot
    }

    private fun buildHome() {
        homeView = FrameLayout(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        // Top bar
        titleView = TextView(this)
        titleView.text = "Chats"
        titleView.textSize = 32f
        titleView.typeface = fBold
        titleView.setTextColor(cAccent)
        moreBtn = ImageButton(this)
        moreBtn.setImageResource(R.drawable.ic_more_round)
        moreBtn.scaleType = ImageView.ScaleType.CENTER
        moreBtn.background = null
        moreBtn.setOnClickListener { showMenu() }
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(cGray)
        bar.setPadding(dp(16), dp(6), dp(4), dp(6))
        searchBtn = ImageButton(this)
        searchBtn.setImageResource(R.drawable.ic_search)
        searchBtn.scaleType = ImageView.ScaleType.CENTER
        searchBtn.background = null
        searchBtn.setOnClickListener { if (token.isEmpty()) showSignup() else openSearch() }
        barSpacer = View(this)
        barSpacer.visibility = View.GONE
        bar.addView(barSpacer, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(searchBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(moreBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        col.addView(bar)

        banner1 = makeBanner()
        col.addView(banner1)

        // Chat list
        friendAdapter = FriendAdapter()
        groupAdapter = GroupAdapter()
        noteAdapter = NoteAdapter()
        friendList = ListView(this)
        friendList.adapter = friendAdapter
        friendList.divider = null
        friendList.setSelector(android.R.color.transparent)
        friendList.clipToPadding = false
        friendList.setPadding(0, dp(6), 0, dp(10))
        friendList.setOnItemClickListener { _, _, pos, _ ->
            when (tab) {
                0 -> visibleFriends.getOrNull(pos)?.let { openChat(it.name) }
                1 -> visibleGroups.getOrNull(pos)?.let { openGroup(it) }
                else -> notes.getOrNull(pos)?.let { openNote(it) }
            }
        }
        friendList.setOnItemLongClickListener { _, view, pos, _ ->
            if (tab == 0) {
                if (pos < visibleFriends.size) showFriendMenu(pos, view)
            } else if (tab == 1) {
                if (pos < visibleGroups.size) showGroupMenu(pos, view)
            }
            true
        }
        emptyText = TextView(this)
        emptyText.gravity = Gravity.CENTER
        emptyText.textSize = 16f
        emptyText.typeface = fSemi
        emptyText.setTextColor(Color.parseColor("#C9C9E8"))
        emptyText.setLineSpacing(0f, 1.3f)
        bodyView = FrameLayout(this)
        gradBg = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#3631AD"), Color.parseColor("#1F1A78"), Color.parseColor("#150F55")))
        whiteBg = GradientDrawable()
        whiteBg.setColor(Color.WHITE)
        bodyView.background = gradBg
        bodyView.addView(friendList, FrameLayout.LayoutParams(-1, -1))
        bodyView.addView(emptyText, FrameLayout.LayoutParams(-1, -1))
        buildProfile()
        bodyView.addView(profileScroll, FrameLayout.LayoutParams(-1, -1))
        col.addView(bodyView, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom navigation
        badge = TextView(this)
        badge.textSize = 10f
        badge.typeface = fBold
        badge.setTextColor(Color.WHITE)
        badge.gravity = Gravity.CENTER
        badge.minWidth = dp(16)
        badge.background = circleBg(Color.parseColor("#EF4444"))
        bellHolder = FrameLayout(this)
        bellHolder.addView(navIcon(R.drawable.ic_nav_bell), FrameLayout.LayoutParams(-1, -1))
        bellHolder.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, 0, 0, 0) })

        val add = ImageView(this)
        add.setImageResource(R.drawable.ic_plus)
        add.scaleType = ImageView.ScaleType.CENTER
        add.background = circleBg(cAccent)

        val nav = LinearLayout(this)
        nav.orientation = LinearLayout.HORIZONTAL
        nav.gravity = Gravity.CENTER
        nav.setBackgroundColor(cGray)
        val chatsSlot = navSlot(navIcon(R.drawable.ic_nav_chat), 30, true) { setTab(0) }
        val groupsSlot = navSlot(navIcon(R.drawable.ic_nav_people), 30, false) { setTab(1) }
        val bellSlot = navSlot(bellHolder, 30, false) { setTab(2) }
        val profileSlot = navSlot(navIcon(R.drawable.ic_nav_person), 30, false) { setTab(3) }
        navSlots = listOf(chatsSlot, groupsSlot, bellSlot, profileSlot)
        nav.addView(chatsSlot, LinearLayout.LayoutParams(0, dp(64), 1f))
        nav.addView(groupsSlot, LinearLayout.LayoutParams(0, dp(64), 1f))
        nav.addView(navSlot(add, 44, false) { onAddTapped() }, LinearLayout.LayoutParams(0, dp(64), 1f))
        nav.addView(bellSlot, LinearLayout.LayoutParams(0, dp(64), 1f))
        nav.addView(profileSlot, LinearLayout.LayoutParams(0, dp(64), 1f))
        col.addView(nav)

        homeView.addView(col, FrameLayout.LayoutParams(-1, -1))

    }

    private fun refreshHomeUi() {
        val loggedIn = token.isNotEmpty()
        visibleFriends = friends.filter { it.box.isEmpty() }
        visibleGroups = groups.filter { it.box.isEmpty() }
        rebuildNotes()
        if (tab == 2) markSeen()
        val unread = requests.size + groupNotes.count { it.id > seenNote } + (if (sysId > seenSys) 1 else 0)
        badge.visibility = if (unread == 0) View.GONE else View.VISIBLE
        badge.text = unread.toString()
        friendAdapter.notifyDataSetChanged()
        groupAdapter.notifyDataSetChanged()
        noteAdapter.notifyDataSetChanged()
        if (tab == 3) renderProfile()
        if (boxView.visibility == View.VISIBLE) rebuildBox()
        emptyText.text = when {
            !loggedIn -> "Welcome!\nTap + to create an account"
            tab == 0 && visibleFriends.isEmpty() -> "No chats yet\nTap the magnifier to find people"
            tab == 1 && visibleGroups.isEmpty() -> "No groups yet\nTap + to create one"
            tab == 2 && notes.isEmpty() -> "Nothing new"
            else -> ""
        }
    }

    private fun respond(name: String, accept: Boolean) {
        requests = requests.filter { it != name }
        refreshHomeUi()
        api("POST", "/requests/respond", JSONObject().put("username", name).put("accept", accept)) { _, _ -> poll() }
    }

    // ---------- long-press menu on a chat ----------

    private fun dismissMenu() {
        menuOverlay?.let { bodyView.removeView(it) }
        menuOverlay = null
    }

    private fun soon(what: String) = toast("$what is coming soon")

    private val cDialog = Color.parseColor("#38309A")

    private fun parsePrefs(o: JSONObject?): Prefs =
        if (o == null) Prefs() else Prefs(o.optBoolean("mentions", true), o.optBoolean("images", true),
            o.optBoolean("calls", true), o.optBoolean("voice", true))

    private fun Prefs.with(setting: String, on: Boolean): Prefs = when (setting) {
        "mentions" -> copy(mentions = on)
        "images" -> copy(images = on)
        "calls" -> copy(calls = on)
        "voice" -> copy(voice = on)
        else -> this
    }

    // A dark indigo card in the middle of the screen
    private fun showCard(content: LinearLayout): Dialog {
        content.background = roundBg(cDialog, 28)
        content.setPadding(dp(24), dp(22), dp(24), dp(22))
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setContentView(content)
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.show()
        dlg.window?.setLayout((resources.displayMetrics.widthPixels * 0.78f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        return dlg
    }

    // "Notifications settings" pop-up with the five switches
    private fun showNotifSettings(chatsOn: Boolean, prefs: Prefs, onChange: (String, Boolean) -> Unit) {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        val title = TextView(this)
        title.text = "Notifications settings"
        title.textSize = 22f
        title.typeface = fBold
        title.setTextColor(Color.WHITE)
        title.setPadding(0, 0, 0, dp(8))
        card.addView(title)
        val rows = listOf(
            Triple("Chats", "chats", chatsOn),
            Triple("Mentions", "mentions", prefs.mentions),
            Triple("Images", "images", prefs.images),
            Triple("Calls", "calls", prefs.calls),
            Triple("Voice notes", "voice", prefs.voice)
        )
        for ((label, key, on) in rows) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, dp(12), 0, dp(12))
            val t = TextView(this)
            t.text = label
            t.textSize = 22f
            t.typeface = fBold
            t.setTextColor(Color.WHITE)
            row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(SwitchView(this, on) { v -> onChange(key, v) }, LinearLayout.LayoutParams(dp(52), dp(26)))
            card.addView(row)
        }
        showCard(card)
    }

    // "Are you sure ...?" with No (red) and Yes (blue)
    private fun showConfirm(text: String, onYes: () -> Unit) {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        val t = TextView(this)
        t.text = text
        t.textSize = 22f
        t.typeface = fBold
        t.setTextColor(Color.WHITE)
        t.gravity = Gravity.CENTER
        t.setLineSpacing(0f, 1.15f)
        card.addView(t)
        val buttons = LinearLayout(this)
        buttons.orientation = LinearLayout.HORIZONTAL
        buttons.gravity = Gravity.CENTER
        buttons.setPadding(0, dp(26), 0, dp(4))
        card.addView(buttons)
        val dlg = showCard(card)
        fun button(label: String, fill: Int, textColor: Int, click: () -> Unit): TextView {
            val b = TextView(this)
            b.text = label
            b.textSize = 20f
            b.typeface = fBold
            b.setTextColor(textColor)
            b.gravity = Gravity.CENTER
            b.background = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(30).toFloat()
                setStroke(dp(2), Color.parseColor("#A9A9BE"))
            }
            b.setOnClickListener {
                dlg.dismiss()
                click()
            }
            return b
        }
        buttons.addView(button("No", Color.parseColor("#FF6B6B"), Color.WHITE) { }, LinearLayout.LayoutParams(0, dp(48), 1f))
        buttons.addView(View(this), LinearLayout.LayoutParams(dp(28), 1))
        buttons.addView(button("Yes", Color.parseColor("#38B6FF"), Color.BLACK, onYes), LinearLayout.LayoutParams(0, dp(48), 1f))
    }

    private fun showFriendNotif(f: Friend) {
        showNotifSettings(!f.muted, f.prefs) { setting, on ->
            friends = friends.map {
                if (it.name != f.name) it
                else if (setting == "chats") it.copy(muted = !on)
                else it.copy(prefs = it.prefs.with(setting, on))
            }
            refreshHomeUi()
            api("POST", "/notif", JSONObject().put("chat", f.name.lowercase()).put("setting", setting).put("on", on)) { _, _ -> }
        }
    }

    private fun showGroupNotif(g: Group) {
        showNotifSettings(!g.muted, g.prefs) { setting, on ->
            groups = groups.map {
                if (it.id != g.id) it
                else if (setting == "chats") it.copy(muted = !on)
                else it.copy(prefs = it.prefs.with(setting, on))
            }
            refreshHomeUi()
            api("POST", "/notif", JSONObject().put("chat", "g:" + g.id).put("setting", setting).put("on", on)) { _, _ -> }
        }
    }

    private fun confirmUnfriend(f: Friend) {
        showConfirm("Are you sure that you want to unfriend this person?") {
            friends = friends.filter { it.name != f.name }
            refreshHomeUi()
            toast("Unfriended " + f.name)
            api("POST", "/friends/remove", JSONObject().put("username", f.name)) { _, _ -> poll() }
        }
    }

    // kind: "archive", "ignore" or "none" (back to the main list)
    private fun moveFriend(f: Friend, kind: String) {
        val box = when (kind) { "archive" -> "archived"; "ignore" -> "ignored"; else -> "" }
        friends = friends.map { if (it.name == f.name) it.copy(box = box) else it }
        refreshHomeUi()
        toast(when (kind) { "archive" -> "Chat archived"; "ignore" -> "Chat ignored"; else -> "Moved back to your chats" })
        api("POST", "/archive", JSONObject().put("chat", f.name.lowercase()).put("kind", kind)) { _, _ -> poll() }
    }

    private fun moveGroup(g: Group, kind: String) {
        val box = if (kind == "archive") "archived" else ""
        groups = groups.map { if (it.id == g.id) it.copy(box = box) else it }
        refreshHomeUi()
        toast(if (kind == "archive") "Group archived" else "Moved back to your groups")
        api("POST", "/archive", JSONObject().put("chat", "g:" + g.id).put("kind", kind)) { _, _ -> poll() }
    }

    private fun toggleMuteFriend(f: Friend) {
        val now = !f.muted
        friends = friends.map { if (it.name == f.name) it.copy(muted = now) else it }
        refreshHomeUi()
        toast(if (now) "Notifications muted" else "Notifications on")
        api("POST", "/mute", JSONObject().put("chat", f.name.lowercase()).put("muted", now)) { _, _ -> poll() }
    }

    private fun toggleMuteGroup(g: Group) {
        val now = !g.muted
        groups = groups.map { if (it.id == g.id) it.copy(muted = now) else it }
        refreshHomeUi()
        toast(if (now) "Notifications muted" else "Notifications on")
        api("POST", "/mute", JSONObject().put("chat", "g:" + g.id).put("muted", now)) { _, _ -> poll() }
    }

    private fun showFriendMenu(pos: Int, row: View) {
        val f = visibleFriends[pos]
        showMenuCard(
            row, friendRow(f),
            listOf(
                MenuEntry("Unfriend", Color.parseColor("#FF6B6B")) { confirmUnfriend(f) },
                MenuEntry("Profile", Color.BLACK) { openProfile(f.name) },
                MenuEntry("Notifications", Color.BLACK) { showFriendNotif(f) },
                MenuEntry("Ignore", Color.BLACK) { moveFriend(f, "ignore") },
                MenuEntry("Archive", Color.BLACK) { moveFriend(f, "archive") },
                MenuEntry("Block", Color.parseColor("#FF0000")) { soon("Block") }
            ),
            f.name, false, 0.46f
        )
    }

    private fun showGroupMenu(pos: Int, row: View) {
        val g = visibleGroups[pos]
        showMenuCard(
            row, groupRow(g),
            listOf(
                MenuEntry("Leave", Color.parseColor("#FF6B6B")) { confirmLeave(g) },
                MenuEntry("Notifications", Color.WHITE) { showGroupNotif(g) },
                MenuEntry("Invite", Color.WHITE) { showInvite(g) },
                MenuEntry("Archive", Color.WHITE) { moveGroup(g, "archive") }
            ),
            null, true, 0.42f
        )
    }

    private fun confirmLeave(g: Group) {
        AlertDialog.Builder(this)
            .setTitle("Leave " + g.name + "?")
            .setPositiveButton("Leave") { _, _ ->
                groups = groups.filter { it.id != g.id }
                refreshHomeUi()
                api("POST", "/groups/leave", JSONObject().put("group", g.id)) { _, _ -> poll() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Dimmed list with the pressed row kept bright and a menu card beside it
    private fun showMenuCard(row: View, clone: View, entries: List<MenuEntry>, footer: String?, filled: Boolean, widthFrac: Float) {
        dismissMenu()
        val overlay = FrameLayout(this)
        overlay.setBackgroundColor(Color.parseColor("#B8000000"))
        overlay.isClickable = true
        overlay.setOnClickListener { dismissMenu() }

        val rl = IntArray(2)
        row.getLocationOnScreen(rl)
        val bl = IntArray(2)
        bodyView.getLocationOnScreen(bl)
        val rowTop = rl[1] - bl[1]
        clone.background = roundBg(Color.parseColor("#26FFFFFF"), 24)
        overlay.addView(clone, FrameLayout.LayoutParams(row.width, row.height).apply { topMargin = rowTop })

        val lineColor = if (filled) Color.WHITE else cAccent
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(14), dp(if (filled) 8 else 6), dp(14), dp(if (filled) 8 else 14))
        card.background = if (filled) roundBg(cAccent, 26) else GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(26).toFloat()
            setStroke(dp(4), cAccent)
        }
        for ((i, e) in entries.withIndex()) {
            val t = TextView(this)
            t.text = e.label
            t.textSize = 17f
            t.typeface = fBold
            t.setTextColor(e.color)
            t.gravity = Gravity.CENTER
            t.setPadding(0, dp(12), 0, dp(12))
            t.setOnClickListener {
                dismissMenu()
                e.action()
            }
            card.addView(t)
            if (footer != null || i < entries.size - 1) {
                val line = View(this)
                line.setBackgroundColor(lineColor)
                card.addView(line, LinearLayout.LayoutParams(-1, dp(3)))
            }
        }
        if (footer != null) {
            val nameT = TextView(this)
            nameT.text = footer
            nameT.textSize = 24f
            nameT.typeface = fBold
            nameT.setTextColor(Color.BLACK)
            nameT.gravity = Gravity.CENTER
            nameT.maxLines = 1
            nameT.ellipsize = TextUtils.TruncateAt.END
            nameT.setPadding(0, dp(14), 0, 0)
            card.addView(nameT)
        }

        val screenW = resources.displayMetrics.widthPixels
        val cardW = (screenW * widthFrac).toInt()
        card.measure(
            View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val ch = card.measuredHeight
        val rowCenter = rowTop + row.height / 2
        val cardTop = (rowCenter - ch / 2).coerceIn(dp(8), maxOf(dp(8), bodyView.height - ch - dp(8)))
        val cardLeft = screenW - cardW - dp(22)
        overlay.addView(card, FrameLayout.LayoutParams(cardW, ch).apply {
            leftMargin = cardLeft
            topMargin = cardTop
        })

        val aw = dp(26)
        val ah = dp(40)
        val lo = cardTop + dp(30)
        val hi = maxOf(lo, cardTop + ch - dp(30) - ah)
        val arrowTop = (rowCenter - ah / 2).coerceIn(lo, hi)
        overlay.addView(TriangleView(this, cAccent), FrameLayout.LayoutParams(aw, ah).apply {
            leftMargin = cardLeft - aw + dp(3)
            topMargin = arrowTop
        })

        bodyView.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        menuOverlay = overlay
    }

    // ---------- the "Add" popup above the + button (Groups tab) ----------

    private fun dismissAdd() {
        addOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        addOverlay = null
    }

    private fun showAddMenu() {
        dismissAdd()
        val overlay = FrameLayout(this)
        overlay.isClickable = true
        overlay.setOnClickListener { dismissAdd() }

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.minimumWidth = dp(200)
        card.setPadding(dp(18), dp(10), dp(18), dp(10))
        card.background = roundBg(cAccent, 26)
        val items = listOf(
            MenuEntry("Create a group", Color.WHITE) { showCreateGroup() },
            MenuEntry("Create a story", Color.WHITE) { soon("Stories") },
            MenuEntry("Camera", Color.WHITE) { soon("Camera") },
            MenuEntry("Invite", Color.WHITE) { soon("Invite") }
        )
        for ((i, e) in items.withIndex()) {
            if (i > 0) {
                val line = View(this)
                line.setBackgroundColor(Color.WHITE)
                card.addView(line, LinearLayout.LayoutParams(-1, dp(3)))
            }
            val t = TextView(this)
            t.text = e.label
            t.textSize = 17f
            t.typeface = fBold
            t.setTextColor(e.color)
            t.gravity = Gravity.CENTER
            t.setPadding(0, dp(12), 0, dp(12))
            t.setOnClickListener {
                dismissAdd()
                e.action()
            }
            card.addView(t)
        }
        overlay.addView(card, FrameLayout.LayoutParams(dp(190), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(80)
        })
        overlay.addView(TriangleView(this, cAccent, true), FrameLayout.LayoutParams(dp(30), dp(18), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(62)
        })
        homeView.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        addOverlay = overlay
    }

    // Dialog with an optional name box and a list of friends to tick
    private fun friendPicker(
        title: String, button: String, names: List<String>, askName: Boolean, minPick: Int,
        onSubmit: (String, List<String>, TextView, AlertDialog) -> Unit
    ) {
        val nameE = field("Group name")
        val hint = TextView(this)
        hint.text = if (minPick > 1) "Pick at least $minPick friends" else "Pick friends"
        hint.setPadding(0, dp(12), 0, dp(4))
        val boxes = ArrayList<CheckBox>()
        val listBox = LinearLayout(this)
        listBox.orientation = LinearLayout.VERTICAL
        for (n in names) {
            val cb = CheckBox(this)
            cb.text = n
            boxes.add(cb)
            listBox.addView(cb)
        }
        val scroll = ScrollView(this)
        scroll.addView(listBox)
        val errorT = errorView()
        val box = if (askName) form(nameE, hint) else form(hint)
        box.addView(scroll, LinearLayout.LayoutParams(-1, dp(48) * minOf(names.size, 5)))
        box.addView(errorT)
        val dlg = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(button, null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val picked = boxes.filter { it.isChecked }.map { it.text.toString() }
                if (picked.size < minPick) {
                    errorT.text = if (minPick > 1) "Pick at least $minPick friends" else "Pick at least one friend"
                } else {
                    onSubmit(nameE.text.toString().trim(), picked, errorT, dlg)
                }
            }
        }
        dlg.show()
    }

    private fun showCreateGroup() {
        if (friends.size < 2) {
            toast("You need at least 2 friends to make a group")
            return
        }
        friendPicker("Create a group", "Create", friends.map { it.name }, true, 2) { name, picked, errorT, dlg ->
            val body = JSONObject().put("name", name).put("members", JSONArray(picked))
            api("POST", "/groups/create", body) { code, j ->
                if (code == 200) {
                    toast("Group created")
                    dlg.dismiss()
                    poll()
                } else {
                    errorT.text = j.optString("error", "Can't reach the server")
                }
            }
        }
    }

    // Invite your friends to a group you picked
    private fun showInvite(g: Group) {
        val inGroup = g.members.map { it.lowercase() }.toSet()
        val candidates = friends.map { it.name }.filter { it.lowercase() !in inGroup }
        if (candidates.isEmpty()) {
            toast("All your friends are already in " + g.name)
            return
        }
        friendPicker("Invite to " + g.name, "Invite", candidates, false, 1) { _, picked, errorT, dlg ->
            val body = JSONObject().put("group", g.id).put("members", JSONArray(picked))
            api("POST", "/groups/invite", body) { code, j ->
                if (code == 200) {
                    toast("Invited " + j.optInt("added") + " people")
                    dlg.dismiss()
                    poll()
                } else {
                    errorT.text = j.optString("error", "Can't reach the server")
                }
            }
        }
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
        startNotifier()
    }

    // Makes sure we know where the server is before sending anything
    private fun withServer(errorT: TextView, run: () -> Unit) {
        if (server.isNotEmpty()) { run(); return }
        refreshServer(force = true) {
            if (server.isEmpty()) {
                errorT.text = if (auto) "Couldn't read the server address from GitHub.\nCheck this phone's internet and try again." else "Enter the server address"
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
                    else errorT.text = "Can't reach the server\n" + server + "  (code " + code + ")"
                }
            } else {
                errorT.text = j.optString("error", "Can't reach the server\n" + server + "  (code " + code + ")")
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
        val forgotT = TextView(this)
        forgotT.text = "Forgot password?"
        forgotT.textSize = 14f
        forgotT.setTextColor(cAccent)
        forgotT.setPadding(0, dp(10), 0, dp(4))
        views.add(userE)
        views.add(passE)
        views.add(forgotT)
        views.add(errorT)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Log in")
            .setView(form(*views.toTypedArray()))
            .setPositiveButton("Log in", null)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Create account") { _, _ -> showSignup() }
            .create()
        forgotT.setOnClickListener {
            dlg.dismiss()
            showForgot(userE.text.toString().trim())
        }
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

    // ---------- forgot password ----------

    // Step 1: where should we send the code?
    private fun showForgot(prefill: String) {
        val whoE = field("Email or username", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        whoE.setText(prefill)
        val note = TextView(this)
        note.text = "We'll email a 6-digit code to the address on your account."
        note.textSize = 13f
        note.setTextColor(cSub)
        note.setPadding(0, dp(8), 0, 0)
        val errorT = errorView()
        val dlg = AlertDialog.Builder(this)
            .setTitle("Reset password")
            .setView(form(whoE, note, errorT))
            .setPositiveButton("Send code", null)
            .setNegativeButton("Back") { _, _ -> showLogin() }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val who = whoE.text.toString().trim()
                if (who.isEmpty()) {
                    errorT.text = "Enter your email or username"
                } else {
                    errorT.text = ""
                    withServer(errorT) {
                        api("POST", "/password/forgot", JSONObject().put("who", who)) { code, j ->
                            if (code == 200) {
                                dlg.dismiss()
                                toast("Check your email for the code")
                                showEnterCode(who)
                            } else {
                                errorT.text = j.optString("error", "Can't reach the server")
                            }
                        }
                    }
                }
            }
        }
        dlg.show()
    }

    // Step 2: paste the code from the email
    private fun showEnterCode(who: String) {
        val codeE = field("6-digit code", InputType.TYPE_CLASS_NUMBER)
        val note = TextView(this)
        note.text = "Copy the code from the email and paste it here. It works for 15 minutes."
        note.textSize = 13f
        note.setTextColor(cSub)
        note.setPadding(0, dp(8), 0, 0)
        val errorT = errorView()
        val dlg = AlertDialog.Builder(this)
            .setTitle("Enter the code")
            .setView(form(codeE, note, errorT))
            .setPositiveButton("Continue", null)
            .setNeutralButton("Resend code", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = codeE.text.toString().filter { it.isDigit() }
                if (code.isEmpty()) {
                    errorT.text = "Paste the code from the email"
                } else {
                    errorT.text = ""
                    api("POST", "/password/verify", JSONObject().put("who", who).put("code", code)) { status, j ->
                        if (status == 200) {
                            dlg.dismiss()
                            showNewPassword(who, code)
                        } else {
                            errorT.text = j.optString("error", "Can't reach the server")
                        }
                    }
                }
            }
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                errorT.text = ""
                api("POST", "/password/forgot", JSONObject().put("who", who)) { status, j ->
                    if (status == 200) toast("A new code is on its way")
                    else errorT.text = j.optString("error", "Can't reach the server")
                }
            }
        }
        dlg.show()
    }

    // Step 3: choose a new password (you're logged in afterwards)
    private fun showNewPassword(who: String, code: String) {
        val passE = field("New password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val pass2E = field("Repeat new password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val errorT = errorView()
        val dlg = AlertDialog.Builder(this)
            .setTitle("New password")
            .setView(form(passE, pass2E, errorT))
            .setPositiveButton("Save password", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val p1 = passE.text.toString()
                val p2 = pass2E.text.toString()
                if (p1.length < 6) {
                    errorT.text = "Password must be at least 6 characters"
                } else if (p1 != p2) {
                    errorT.text = "The two passwords don't match"
                } else {
                    errorT.text = ""
                    val body = JSONObject().put("who", who).put("code", code).put("password", p1)
                    api("POST", "/password/reset", body) { status, j ->
                        if (status == 200) {
                            saveSession(j)
                            dlg.dismiss()
                            toast("Password changed. You're logged in.")
                        } else {
                            errorT.text = j.optString("error", "Can't reach the server")
                        }
                    }
                }
            }
        }
        dlg.show()
    }

    // The ••• menu: a gray card with a dashed border under the button. The options depend on the panel.
    private fun showMenu() {
        dismissAdd()
        val items = ArrayList<MenuEntry>()
        if (token.isEmpty()) {
            items.add(MenuEntry("Log in", cDialog) { showLogin() })
            items.add(MenuEntry("Settings", cDialog) { showSettings() })
        } else {
            val filter = MenuEntry("Filter", cDialog) { soon("Filter") }
            val logout = MenuEntry("Log out", Color.parseColor("#FF3B30")) { askLogout() }
            val archives = MenuEntry("Archives", cDialog) { openBox(if (tab == 1) "garchived" else "archived") }
            val ignored = MenuEntry("Ignored chats", cDialog) { openBox("ignored") }
            val stars = MenuEntry("Stars balance", cDialog) { soon("Stars balance") }
            val settings = MenuEntry("Settings", cDialog) { showSettings() }
            when (tab) {
                0 -> items.addAll(listOf(filter, logout, archives, ignored, stars))
                1 -> items.addAll(listOf(filter, logout, archives, stars))
                2 -> items.addAll(listOf(filter, logout, stars))
                else -> items.addAll(listOf(logout, settings, stars))
            }
        }
        showDropdown(items, homeView)
    }

    private fun showDropdown(items: List<MenuEntry>, host: FrameLayout) {
        val overlay = FrameLayout(this)
        overlay.isClickable = true
        overlay.setOnClickListener { dismissAdd() }
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.minimumWidth = dp(150)
        card.setPadding(dp(14), dp(8), dp(14), dp(8))
        card.background = GradientDrawable().apply {
            setColor(cDark)
            cornerRadius = dp(24).toFloat()
            setStroke(dp(2), cDialog, dp(6).toFloat(), dp(4).toFloat())
        }
        for (e in items) {
            val t = TextView(this)
            t.text = e.label
            t.textSize = 16f
            t.typeface = fBold
            t.setTextColor(e.color)
            t.setPadding(0, dp(9), 0, dp(9))
            t.setOnClickListener {
                dismissAdd()
                e.action()
            }
            card.addView(t)
        }
        overlay.addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(10)
            rightMargin = dp(10)
        })
        host.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        addOverlay = overlay
    }

    private fun askLogout() = showConfirm("Are you sure that you want to log out?") { logout() }

    // Only the server address for now; more settings come later
    private fun showSettings() {
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setItems(arrayOf("Server address")) { _, _ -> showServerDialog() }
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
        if (callId.isNotEmpty()) hangUp()
        val ft = prefs.getString("fcm_token", "") ?: ""
        if (token.isNotEmpty() && ft.isNotEmpty()) {
            api("POST", "/fcm/unregister", JSONObject().put("token", ft)) { _, _ -> }
        }
        token = ""
        me = ""
        friends = listOf()
        groups = listOf()
        requests = listOf()
        groupNotes = listOf()
        sysText = ""
        sysId = 0
        myBio = ""
        myStatus = ""
        myAvatarV = 0
        nameWait = 0
        avatarVers.clear()
        prefs.edit().remove("token").remove("me").apply()
        dismissMenu()
        dismissAdd()
        otherView.visibility = View.GONE
        boxView.visibility = View.GONE
        if (searchView.visibility == View.VISIBLE) closeSearch()
        closeChat()
        refreshHomeUi()
        if (tab == 3) setTab(0)
    }

    // ---------- chat screen (unchanged for now) ----------

    private inner class ChatAdapter : BaseAdapter() {
        override fun getCount() = msgs.size
        override fun getItem(position: Int): Any = msgs[position]
        override fun getItemId(position: Int) = msgs[position].id.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val m = msgs[position]
            val prev = msgs.getOrNull(position - 1)
            val next = msgs.getOrNull(position + 1)
            val mine = m.from.equals(me, ignoreCase = true)
            val sameAsPrev = prev != null && prev.from.equals(m.from, ignoreCase = true)
            val sameAsNext = next != null && next.from.equals(m.from, ignoreCase = true)
            val isGroup = chatWith?.startsWith("g:") == true

            // round bubble; the last one in a run gets a squarer corner on its own side
            val r = dp(18).toFloat()
            val s = dp(4).toFloat()
            val last = if (sameAsNext) r else s
            val radii = if (mine) floatArrayOf(r, r, r, r, last, last, r, r)
            else floatArrayOf(r, r, r, r, r, r, last, last)

            val tv = TextView(this@MainActivity)
            tv.autoLinkMask = android.text.util.Linkify.WEB_URLS
            tv.movementMethod = android.text.method.LinkMovementMethod.getInstance()
            tv.setLinkTextColor(if (mine) Color.WHITE else cAccent)
            tv.text = m.text
            tv.textSize = 16f
            tv.typeface = fReg
            tv.setTextColor(if (mine) Color.WHITE else cText)
            tv.maxWidth = (resources.displayMetrics.widthPixels * 0.5f).toInt()
            tv.setPadding(dp(13), dp(8), dp(13), dp(8))
            tv.background = GradientDrawable().apply {
                setColor(if (mine) cAccent else Color.parseColor("#ECECF2"))
                cornerRadii = radii
            }

            val row = LinearLayout(this@MainActivity)
            row.orientation = LinearLayout.VERTICAL
            row.gravity = if (mine) Gravity.END else Gravity.START
            row.setPadding(dp(10), if (sameAsPrev) dp(1) else dp(7), dp(10), dp(1))
            if (!mine && isGroup && !sameAsPrev) {
                val n = TextView(this@MainActivity)
                n.text = m.from
                n.textSize = 12f
                n.typeface = fBold
                n.setTextColor(cSub)
                n.setPadding(dp(12), 0, dp(6), dp(2))
                row.addView(n, LinearLayout.LayoutParams(-2, -2))
            }
            val photo = m.image
            if (photo != null) row.addView(imageBubble(photo, mine))
            else row.addView(tv, LinearLayout.LayoutParams(-2, -2))
            if (!sameAsNext && m.ts > 0) {
                val t = TextView(this@MainActivity)
                t.text = timeFmt.format(Date(m.ts * 1000))
                t.textSize = 11f
                t.typeface = fReg
                t.setTextColor(cSub)
                t.setPadding(dp(8), dp(2), dp(8), 0)
                row.addView(t, LinearLayout.LayoutParams(-2, -2))
            }
            return row
        }
    }

    // ---------- profile ----------

    private fun setChatAvatar(key: String, title: String) {
        chatAvatarHolder.removeAllViews()
        val v: View = when {
            key == "sys" -> bellAvatar(46)
            key.startsWith("g:") -> defaultAvatar(46)
            else -> avatarLink(title, 46)
        }
        chatAvatarHolder.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    // Crops a picture into a circle with see-through corners
    private fun circleBitmap(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height)
        val sq = Bitmap.createBitmap(src, (src.width - size) / 2, (src.height - size) / 2, size, size)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = BitmapShader(sq, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        Canvas(out).drawCircle(size / 2f, size / 2f, size / 2f, paint)
        return out
    }

    // Returns the photo if we already have it, otherwise starts downloading it
    private fun avatarBitmap(name: String, v: Int): Bitmap? {
        val key = name.lowercase() + ":" + v
        val have = avatarCache[key]
        if (have != null) return have
        val failedAt = avatarFail[key] ?: 0L
        if (avatarLoading.contains(key) || System.currentTimeMillis() - failedAt < 30000) return null
        if (server.isEmpty() || token.isEmpty()) return null
        avatarLoading.add(key)
        val base = if (server.startsWith("http")) server else "http://$server"
        val tok = token
        Thread {
            var result: Bitmap? = null
            try {
                val c = URL(base + "/avatar?user=" + Uri.encode(name) + "&v=" + v).openConnection() as HttpURLConnection
                c.connectTimeout = 5000
                c.readTimeout = 8000
                c.setRequestProperty("Authorization", "Bearer $tok")
                if (c.responseCode == 200) {
                    val raw = BitmapFactory.decodeStream(c.inputStream)
                    if (raw != null) result = circleBitmap(raw)
                }
                c.disconnect()
            } catch (e: Exception) {
            }
            val done = result
            ui.post {
                avatarLoading.remove(key)
                if (done != null) {
                    avatarCache[key] = done
                    avatarsChanged()
                } else {
                    avatarFail[key] = System.currentTimeMillis()
                }
            }
        }.start()
        return null
    }

    private fun avatarsChanged() {
        friendAdapter.notifyDataSetChanged()
        groupAdapter.notifyDataSetChanged()
        noteAdapter.notifyDataSetChanged()
        searchAdapter.notifyDataSetChanged()
        chatAdapter.notifyDataSetChanged()
        if (tab == 3) renderProfile()
        if (otherView.visibility == View.VISIBLE) renderOther()
        val cw = chatWith
        if (cw != null && !cw.startsWith("g:") && cw != "sys") setChatAvatar(cw, cw)
    }

    private fun penBadge(sizeDp: Int, onClick: () -> Unit): ImageView {
        val b = ImageView(this)
        b.setImageResource(R.drawable.ic_edit)
        b.scaleType = ImageView.ScaleType.FIT_CENTER
        val p = dp(sizeDp) / 5
        b.setPadding(p, p, p, p)
        b.background = circleBg(cAccent)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun buildProfile() {
        profileScroll = ScrollView(this)
        profileScroll.visibility = View.GONE
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(20), dp(8), dp(20), dp(24))

        // photo, status bubble and the pen
        val box = FrameLayout(this)
        pAvatarHolder = FrameLayout(this)
        box.addView(pAvatarHolder, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        box.addView(penBadge(26) { pickImage() }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(55)
            leftMargin = dp(51)
        })
        pBubble = TextView(this)
        pBubble.textSize = 18f
        pBubble.typeface = fBold
        pBubble.setTextColor(Color.BLACK)
        pBubble.maxLines = 1
        pBubble.maxWidth = dp(200)
        pBubble.ellipsize = TextUtils.TruncateAt.END
        pBubble.setPadding(dp(18), dp(10), dp(18), dp(10))
        val r = dp(22).toFloat()
        val t = dp(3).toFloat()
        pBubble.background = GradientDrawable().apply {
            setColor(cAccent)
            cornerRadii = floatArrayOf(r, r, r, r, t, t, r, r)
        }
        pBubble.setOnClickListener { showStatusEdit() }
        box.addView(pBubble, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })
        col.addView(box, LinearLayout.LayoutParams(-1, dp(190)))

        // @username with its pen
        pName = TextView(this)
        pName.textSize = 28f
        pName.typeface = fBold
        pName.setTextColor(Color.BLACK)
        val namePen = penBadge(22) { showChangeName() }
        namePen.translationY = -dp(12).toFloat()
        val nameRow = LinearLayout(this)
        nameRow.orientation = LinearLayout.HORIZONTAL
        nameRow.gravity = Gravity.CENTER
        nameRow.addView(pName)
        nameRow.addView(namePen, LinearLayout.LayoutParams(dp(22), dp(22)))
        col.addView(nameRow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })

        // friends and stars
        val stats = LinearLayout(this)
        stats.orientation = LinearLayout.HORIZONTAL
        stats.gravity = Gravity.CENTER
        fun stat(label: String): TextView {
            val num = TextView(this)
            num.textSize = 22f
            num.typeface = fBold
            num.setTextColor(Color.BLACK)
            num.gravity = Gravity.CENTER
            val lab = TextView(this)
            lab.text = label
            lab.textSize = 20f
            lab.typeface = fBold
            lab.setTextColor(Color.BLACK)
            lab.gravity = Gravity.CENTER
            val c = LinearLayout(this)
            c.orientation = LinearLayout.VERTICAL
            c.gravity = Gravity.CENTER
            c.addView(num)
            c.addView(lab)
            stats.addView(c, LinearLayout.LayoutParams(dp(114), -2))
            return num
        }
        pFriends = stat("Friends")
        stat("Stars").text = "0"
        col.addView(stats, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) })

        // description
        pBio = TextView(this)
        pBio.textSize = 17f
        pBio.typeface = fReg
        pBio.setTextColor(Color.WHITE)
        pBio.minHeight = dp(190)
        pBio.gravity = Gravity.TOP or Gravity.START
        pBio.setPadding(dp(18), dp(16), dp(18), dp(16))
        pBio.background = GradientDrawable().apply {
            setColor(cDark)
            cornerRadius = dp(28).toFloat()
            setStroke(dp(4), cAccent)
        }
        pBio.setOnClickListener { showBioEdit() }
        col.addView(pBio, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })

        profileScroll.addView(col)
    }

    private fun renderProfile() {
        pName.text = "@" + me
        pFriends.text = friends.size.toString()
        pBio.text = if (myBio.isEmpty()) "Description\u2026" else myBio
        pBio.alpha = if (myBio.isEmpty()) 0.7f else 1f
        pBubble.text = if (myStatus.isEmpty()) "Add status" else myStatus
        pBubble.alpha = if (myStatus.isEmpty()) 0.6f else 1f
        pBubble.post { pBubble.translationX = -(dp(46) + pBubble.width / 2f) }
        val bmp = if (myAvatarV > 0) avatarBitmap(me, myAvatarV) else null
        val key = me + ":" + myAvatarV + ":" + (bmp != null)
        if (key != shownAvatar) {
            shownAvatar = key
            pAvatarHolder.removeAllViews()
            val view: ImageView
            if (bmp != null) {
                view = ImageView(this)
                view.setImageBitmap(bmp)
                view.scaleType = ImageView.ScaleType.FIT_CENTER
            } else {
                view = defaultAvatar(150)
            }
            pAvatarHolder.addView(view, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun waitText(sec: Long): String {
        val d = sec / 86400
        val h = (sec % 86400) / 3600
        return when {
            d >= 1 -> d.toString() + (if (d == 1L) " day" else " days") +
                (if (h > 0) " and " + h + (if (h == 1L) " hour" else " hours") else "")
            h >= 1 -> h.toString() + (if (h == 1L) " hour" else " hours")
            else -> "less than an hour"
        }
    }

    private fun showChangeName() {
        if (nameWait > 0) {
            AlertDialog.Builder(this)
                .setTitle("Change username")
                .setMessage("You can change your username again in " + waitText(nameWait) + ".")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val e = field("New username")
        e.setText(me)
        val note = TextView(this)
        note.text = "You can only change your username once every 14 days."
        note.textSize = 13f
        note.setTextColor(cSub)
        note.setPadding(0, dp(8), 0, 0)
        val errorT = errorView()
        val dlg = AlertDialog.Builder(this)
            .setTitle("Change username")
            .setView(form(e, note, errorT))
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                api("POST", "/me/username", JSONObject().put("username", e.text.toString().trim())) { code, j ->
                    if (code == 200) {
                        val v = avatarVers.remove(me.lowercase()) ?: 0
                        me = j.optString("username", me)
                        if (v > 0) avatarVers[me.lowercase()] = v
                        prefs.edit().putString("me", me).apply()
                        nameWait = 14L * 24 * 3600
                        dlg.dismiss()
                        renderProfile()
                        poll()
                    } else {
                        errorT.text = j.optString("error", "Can't reach the server")
                    }
                }
            }
        }
        dlg.show()
    }

    // Edit box for the status bubble and the description
    private fun showFieldEdit(title: String, current: String, max: Int, multiline: Boolean, key: String, onDone: (String) -> Unit) {
        val e = EditText(this)
        e.setText(current)
        e.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(max))
        if (multiline) {
            e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            e.minLines = 4
            e.gravity = Gravity.TOP or Gravity.START
        } else {
            e.inputType = InputType.TYPE_CLASS_TEXT
        }
        val errorT = errorView()
        val dlg = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(form(e, errorT))
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = e.text.toString().trim()
                api("POST", "/me/profile", JSONObject().put(key, text)) { code, j ->
                    if (code == 200) {
                        onDone(text)
                        dlg.dismiss()
                    } else {
                        errorT.text = j.optString("error", "Can't reach the server")
                    }
                }
            }
        }
        dlg.show()
    }

    private fun showStatusEdit() = showFieldEdit("Status", myStatus, 40, false, "status") {
        myStatus = it
        renderProfile()
    }

    private fun showBioEdit() = showFieldEdit("Description", myBio, 200, true, "bio") {
        myBio = it
        renderProfile()
    }

    // ----- choosing a profile photo (cropped to a circle automatically) -----

    private fun pickImage() {
        val i = Intent(Intent.ACTION_GET_CONTENT)
        i.type = "image/*"
        startActivityForResult(Intent.createChooser(i, "Choose a photo"), 77)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 77 && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) uploadAvatar(uri)
        }
        if (requestCode == 78 && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) sendPhoto(uri)
        }
    }

    // Reads the photo, crops the middle square and shrinks it to 256x256
    private fun loadSquare(uri: Uri, size: Int): Bitmap {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= size * 2 && bounds.outHeight / (sample * 2) >= size * 2) sample *= 2
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        var bmp = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opts) }!!
        var orient = 1
        try {
            contentResolver.openInputStream(uri)!!.use {
                orient = android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
            }
        } catch (e: Exception) {
        }
        val m = Matrix()
        when (orient) {
            6 -> m.postRotate(90f)
            3 -> m.postRotate(180f)
            8 -> m.postRotate(270f)
        }
        if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val side = minOf(bmp.width, bmp.height)
        val sq = Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
        return Bitmap.createScaledBitmap(sq, size, size, true)
    }

    private fun uploadAvatar(uri: Uri) {
        toast("Uploading\u2026")
        Thread {
            try {
                val bmp = loadSquare(uri, 256)
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                val b64 = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                ui.post {
                    api("POST", "/me/avatar", JSONObject().put("image", b64)) { code, j ->
                        if (code == 200) {
                            val v = j.optInt("v", myAvatarV + 1)
                            avatarCache[me.lowercase() + ":" + v] = circleBitmap(bmp)
                            avatarVers[me.lowercase()] = v
                            myAvatarV = v
                            avatarsChanged()
                            toast("Photo updated")
                        } else {
                            toast(j.optString("error", "Couldn't upload the photo"))
                        }
                    }
                }
            } catch (e: Exception) {
                ui.post { toast("Couldn't read that photo") }
            }
        }.start()
    }

    // ---------- someone else's profile ----------

    private fun buildOther() {
        otherView = LinearLayout(this)
        otherView.orientation = LinearLayout.VERTICAL
        otherView.setBackgroundColor(Color.WHITE)
        otherView.isClickable = true

        val back = ImageButton(this)
        back.setImageResource(R.drawable.ic_chevron)
        back.scaleType = ImageView.ScaleType.CENTER
        back.background = null
        back.setOnClickListener { closeOther() }
        val title = TextView(this)
        title.text = "Profile"
        title.textSize = 32f
        title.typeface = fBold
        title.setTextColor(cAccent)
        title.gravity = Gravity.CENTER
        val more = ImageButton(this)
        more.setImageResource(R.drawable.ic_more)
        more.scaleType = ImageView.ScaleType.CENTER
        more.background = null
        more.setOnClickListener { soon("This menu") }
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(cGray)
        bar.setPadding(dp(4), dp(6), dp(4), dp(6))
        bar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(more, LinearLayout.LayoutParams(dp(48), dp(48)))
        otherView.addView(bar)

        val scroll = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(20), dp(8), dp(20), dp(24))

        val box = FrameLayout(this)
        oAvatarHolder = FrameLayout(this)
        box.addView(oAvatarHolder, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        oBubble = TextView(this)
        oBubble.textSize = 18f
        oBubble.typeface = fBold
        oBubble.setTextColor(Color.BLACK)
        oBubble.maxLines = 1
        oBubble.maxWidth = dp(200)
        oBubble.ellipsize = TextUtils.TruncateAt.END
        oBubble.setPadding(dp(18), dp(10), dp(18), dp(10))
        val r = dp(22).toFloat()
        val t = dp(3).toFloat()
        oBubble.background = GradientDrawable().apply {
            setColor(cAccent)
            cornerRadii = floatArrayOf(r, r, r, r, t, t, r, r)
        }
        box.addView(oBubble, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })
        // the + for adding them as a friend sits to the right of the picture
        oAction = FrameLayout(this)
        box.addView(oAction, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(90)
            leftMargin = dp(114)
        })
        col.addView(box, LinearLayout.LayoutParams(-1, dp(190)))

        oName = TextView(this)
        oName.textSize = 28f
        oName.typeface = fBold
        oName.setTextColor(Color.BLACK)
        col.addView(oName, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })

        val stats = LinearLayout(this)
        stats.orientation = LinearLayout.HORIZONTAL
        stats.gravity = Gravity.CENTER
        fun stat(label: String): TextView {
            val num = TextView(this)
            num.textSize = 22f
            num.typeface = fBold
            num.setTextColor(Color.BLACK)
            num.gravity = Gravity.CENTER
            val lab = TextView(this)
            lab.text = label
            lab.textSize = 20f
            lab.typeface = fBold
            lab.setTextColor(Color.BLACK)
            lab.gravity = Gravity.CENTER
            val c = LinearLayout(this)
            c.orientation = LinearLayout.VERTICAL
            c.gravity = Gravity.CENTER
            c.addView(num)
            c.addView(lab)
            stats.addView(c, LinearLayout.LayoutParams(dp(114), -2))
            return num
        }
        oFriends = stat("Friends")
        stat("Stars").text = "0"
        col.addView(stats, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) })

        oBio = TextView(this)
        oBio.textSize = 17f
        oBio.typeface = fReg
        oBio.setTextColor(Color.WHITE)
        oBio.minHeight = dp(190)
        oBio.gravity = Gravity.TOP or Gravity.START
        oBio.setPadding(dp(18), dp(16), dp(18), dp(16))
        oBio.background = GradientDrawable().apply {
            setColor(cDark)
            cornerRadius = dp(28).toFloat()
            setStroke(dp(4), cAccent)
        }
        col.addView(oBio, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })

        scroll.addView(col)
        otherView.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun openProfile(name: String) {
        if (token.isEmpty()) return
        dismissMenu()
        dismissAdd()
        otherUser = name
        otherName = name
        otherRel = "loading"
        otherBioText = ""
        otherStatusText = ""
        otherAvatarV = avatarVers[name.lowercase()] ?: 0
        otherFriendCount = 0
        shownOther = ""
        renderOther()
        otherView.visibility = View.VISIBLE
        setBars(cGray, Color.WHITE)
        api("GET", "/users/profile?user=" + Uri.encode(name)) { code, j ->
            if (otherView.visibility == View.VISIBLE && otherUser == name) {
                if (code == 200) {
                    otherName = j.optString("username", name)
                    otherBioText = j.optString("bio", "")
                    otherStatusText = j.optString("status", "")
                    otherAvatarV = j.optInt("avatar_v", 0)
                    otherFriendCount = j.optInt("friends", 0)
                    otherRel = j.optString("relation", "none")
                    avatarVers[name.lowercase()] = otherAvatarV
                    renderOther()
                } else {
                    toast("Can't load this profile")
                    closeOther()
                }
            }
        }
    }

    private fun closeOther() {
        otherView.visibility = View.GONE
        if (chatView.visibility == View.VISIBLE || searchView.visibility == View.VISIBLE) setBars(cGray, Color.WHITE)
        else setBars(cGray, cGray)
    }

    private fun renderOther() {
        oName.text = "@" + otherName
        oFriends.text = otherFriendCount.toString()
        oBio.text = if (otherBioText.isEmpty()) "No description" else otherBioText
        oBio.alpha = if (otherBioText.isEmpty()) 0.7f else 1f
        oBubble.visibility = if (otherStatusText.isEmpty()) View.GONE else View.VISIBLE
        oBubble.text = otherStatusText
        oBubble.post { oBubble.translationX = -(dp(46) + oBubble.width / 2f) }

        val bmp = if (otherAvatarV > 0) avatarBitmap(otherUser, otherAvatarV) else null
        val key = otherUser + ":" + otherAvatarV + ":" + (bmp != null)
        if (key != shownOther) {
            shownOther = key
            oAvatarHolder.removeAllViews()
            val view: ImageView
            if (bmp != null) {
                view = ImageView(this)
                view.setImageBitmap(bmp)
                view.scaleType = ImageView.ScaleType.FIT_CENTER
            } else {
                view = defaultAvatar(150)
            }
            oAvatarHolder.addView(view, FrameLayout.LayoutParams(-1, -1))
        }

        oAction.removeAllViews()
        when (otherRel) {
            "none", "incoming" -> {
                val add = ImageView(this)
                add.setImageResource(R.drawable.ic_plus)
                add.scaleType = ImageView.ScaleType.CENTER
                add.background = circleBg(cAccent)
                add.setOnClickListener { addFromProfile() }
                oAction.addView(add, FrameLayout.LayoutParams(dp(50), dp(50)))
            }
            "sent" -> oAction.addView(pill("Request sent", false) { }, FrameLayout.LayoutParams(-2, -2))
        }
    }

    private fun addFromProfile() {
        val who = otherUser
        api("POST", "/friends/add", JSONObject().put("username", who)) { code, j ->
            if (code == 200) {
                val msg = j.optString("message", "Done")
                toast(msg)
                if (otherUser == who) {
                    otherRel = if (msg.contains("now friends")) "friend" else "sent"
                    renderOther()
                }
                poll()
            } else {
                toast(j.optString("error", "Can't reach the server"))
            }
        }
    }

    // ---------- voice calls ----------

    private var callId = ""
    private var lastEndedCall = ""
    private var callPeer = ""
    private var callRole = ""
    private var callState = ""
    private var callFails = 0
    private var callStartMs = 0L
    private var engine: CallEngine? = null
    private var ringtone: android.media.Ringtone? = null
    private var micMuted = false
    private var speakerOn = false
    private var pendingMic: (() -> Unit)? = null
    private lateinit var callView: FrameLayout
    private lateinit var callAvatarHolder: FrameLayout
    private lateinit var callNameT: TextView
    private lateinit var callStatusT: TextView
    private lateinit var callButtons: LinearLayout
    private lateinit var callBtn: ImageButton
    private lateinit var videoBtn: ImageButton

    private fun buildCall() {
        callView = FrameLayout(this)
        callView.isClickable = true
        callView.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#3631AD"), Color.parseColor("#150F55")))
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(dp(24), dp(90), dp(24), dp(56))
        callAvatarHolder = FrameLayout(this)
        col.addView(callAvatarHolder, LinearLayout.LayoutParams(dp(150), dp(150)))
        callNameT = TextView(this)
        callNameT.textSize = 30f
        callNameT.typeface = fBold
        callNameT.setTextColor(Color.WHITE)
        callNameT.gravity = Gravity.CENTER
        callNameT.maxLines = 1
        callNameT.ellipsize = TextUtils.TruncateAt.END
        col.addView(callNameT, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
        callStatusT = TextView(this)
        callStatusT.textSize = 18f
        callStatusT.typeface = fSemi
        callStatusT.setTextColor(Color.parseColor("#C9C9E8"))
        callStatusT.gravity = Gravity.CENTER
        col.addView(callStatusT, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        callButtons = LinearLayout(this)
        callButtons.orientation = LinearLayout.HORIZONTAL
        callButtons.gravity = Gravity.CENTER
        col.addView(callButtons, LinearLayout.LayoutParams(-1, -2))
        callView.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun renderCallButtons() {
        callButtons.removeAllViews()
        val red = Color.parseColor("#FF4D4D")
        val green = Color.parseColor("#2ECC71")
        val off = Color.parseColor("#33FFFFFF")
        fun add(icon: Int, bg: Int, onClick: () -> Unit) {
            val b = ImageView(this)
            b.setImageResource(icon)
            b.scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp(20)
            b.setPadding(pad, pad, pad, pad)
            b.background = circleBg(bg)
            b.setOnClickListener { onClick() }
            callButtons.addView(b, LinearLayout.LayoutParams(dp(70), dp(70)).apply { setMargins(dp(14), 0, dp(14), 0) })
        }
        if (callRole == "callee" && callState == "ringing") {
            add(R.drawable.ic_call_end, red) { declineCall() }
            add(R.drawable.ic_call, green) { answerCall() }
        } else if (callState == "active") {
            add(if (micMuted) R.drawable.ic_mic_off else R.drawable.ic_mic, if (micMuted) cAccent else off) { toggleMute() }
            add(R.drawable.ic_volume, if (speakerOn) cAccent else off) { toggleSpeaker() }
            add(R.drawable.ic_call_end, red) { hangUp() }
        } else if (callState == "ringing") {
            add(R.drawable.ic_call_end, red) { hangUp() }
        }
    }

    private fun onCallButton() {
        val who = chatWith ?: return
        if (who == "sys") return
        if (who.startsWith("g:")) {
            toast("Group calls are coming soon")
            return
        }
        startCall(who)
    }

    // Calls need the microphone: ask first if we don't have it yet
    private fun needMic(action: () -> Unit) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingMic = action
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 88)
        } else {
            action()
        }
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 88) {
            val action = pendingMic
            pendingMic = null
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) action?.invoke()
            else toast("Calls need permission to use the microphone")
        }
    }

    private fun startCall(name: String) {
        if (callId.isNotEmpty()) {
            toast("You're already on a call")
            return
        }
        needMic {
            api("POST", "/call/start", JSONObject().put("to", name)) { code, j ->
                if (code == 200) beginCall(j.getString("id"), name, "caller")
                else toast(j.optString("error", "Couldn't start the call"))
            }
        }
    }

    private fun beginCall(id: String, peer: String, role: String) {
        callId = id
        callPeer = peer
        callRole = role
        callState = "ringing"
        callFails = 0
        micMuted = false
        speakerOn = false
        callNameT.text = peer
        callAvatarHolder.removeAllViews()
        callAvatarHolder.addView(avatar(peer, 150), FrameLayout.LayoutParams(-1, -1))
        callStatusT.text = if (role == "caller") "Calling\u2026" else "Incoming call"
        renderCallButtons()
        callView.visibility = View.VISIBLE
        setBars(Color.parseColor("#3631AD"), Color.parseColor("#150F55"))
        if (role == "callee") {
            getSystemService(android.app.NotificationManager::class.java).cancel("call".hashCode())
            startRinging()
        }
        ui.removeCallbacks(callTicker)
        ui.postDelayed(callTicker, 800)
    }

    // While a call exists, ask the server how it's going (answered? hung up?)
    private val callTicker = object : Runnable {
        override fun run() {
            if (callId.isEmpty()) return
            val id = callId
            api("GET", "/call/current?id=$id") { code, j ->
                if (callId == id) {
                    if (code == 200) {
                        callFails = 0
                        handleCallInfo(j.optJSONObject("call"))
                    } else if (code == 401 || ++callFails > 12) {
                        endCallUi("lost")
                    }
                }
            }
            ui.postDelayed(this, 800)
        }
    }

    private fun handleCallInfo(c: JSONObject?) {
        if (callId.isEmpty()) {
            if (c != null && c.optString("role") == "callee" && c.optString("state") == "ringing" &&
                c.optString("id") != lastEndedCall
            ) {
                beginCall(c.getString("id"), c.optString("with"), "callee")
            }
            return
        }
        if (c == null || c.optString("id") != callId) {
            endCallUi("ended")
            return
        }
        val st = c.optString("state")
        if (st == "active" && callState != "active") onCallActive()
        else if (st == "ended") endCallUi(c.optString("reason", "hangup"))
    }

    private fun onCallActive() {
        callState = "active"
        stopRinging()
        callStartMs = System.currentTimeMillis()
        val id = callId
        val base = if (server.startsWith("http")) server else "http://$server"
        val eng = CallEngine(base, token, id) { ui.post { if (callId == id) endCallUi("ended") } }
        engine = eng
        eng.muted = micMuted
        val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        am.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
        am.isSpeakerphoneOn = speakerOn
        try {
            startForegroundService(Intent(this, CallService::class.java).putExtra("name", callPeer))
        } catch (e: Exception) {
        }
        eng.start()
        renderCallButtons()
        ui.removeCallbacks(timerTick)
        ui.post(timerTick)
    }

    private val timerTick = object : Runnable {
        override fun run() {
            if (callState != "active") return
            val sec = (System.currentTimeMillis() - callStartMs) / 1000
            callStatusT.text = String.format("%02d:%02d", sec / 60, sec % 60)
            ui.postDelayed(this, 1000)
        }
    }

    private fun answerCall() {
        needMic {
            api("POST", "/call/answer", JSONObject().put("id", callId)) { code, j ->
                if (code == 200) {
                    stopRinging()
                    onCallActive()
                } else {
                    toast(j.optString("error", "Couldn't answer"))
                    endCallUi("ended")
                }
            }
        }
    }

    private fun declineCall() {
        val id = callId
        if (id.isEmpty()) return
        api("POST", "/call/end", JSONObject().put("id", id)) { _, _ -> }
        endCallUi("declined")
    }

    private fun hangUp() {
        val id = callId
        if (id.isEmpty()) return
        api("POST", "/call/end", JSONObject().put("id", id)) { _, _ -> }
        endCallUi(if (callState == "ringing") "cancelled" else "hangup")
    }

    private fun toggleMute() {
        micMuted = !micMuted
        engine?.muted = micMuted
        renderCallButtons()
    }

    private fun toggleSpeaker() {
        speakerOn = !speakerOn
        (getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).isSpeakerphoneOn = speakerOn
        renderCallButtons()
    }

    private fun endCallUi(reason: String) {
        if (callId.isEmpty()) return
        lastEndedCall = callId
        val role = callRole
        engine?.stop()
        engine = null
        stopRinging()
        ui.removeCallbacks(callTicker)
        ui.removeCallbacks(timerTick)
        try {
            stopService(Intent(this, CallService::class.java))
        } catch (e: Exception) {
        }
        val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        am.mode = android.media.AudioManager.MODE_NORMAL
        am.isSpeakerphoneOn = false
        callState = "ended"
        callId = ""
        callStatusT.text = when (reason) {
            "declined" -> if (role == "caller") "Call declined" else "Call ended"
            "cancelled" -> "Call cancelled"
            "missed" -> if (role == "caller") "No answer" else "Missed call"
            "lost" -> "Call lost"
            else -> "Call ended"
        }
        callButtons.removeAllViews()
        ui.postDelayed({
            if (callId.isEmpty()) {
                callView.visibility = View.GONE
                if (chatView.visibility == View.VISIBLE || searchView.visibility == View.VISIBLE) setBars(cGray, Color.WHITE)
                else setBars(cGray, cGray)
            }
        }, 1300)
    }

    private fun startRinging() {
        try {
            val r = android.media.RingtoneManager.getRingtone(this,
                android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE))
            if (Build.VERSION.SDK_INT >= 28) r.isLooping = true
            r.play()
            ringtone = r
        } catch (e: Exception) {
        }
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            v.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 700, 700), 0))
        } catch (e: Exception) {
        }
    }

    private fun stopRinging() {
        try {
            ringtone?.stop()
        } catch (e: Exception) {
        }
        ringtone = null
        try {
            (getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator).cancel()
        } catch (e: Exception) {
        }
    }

    // ---------- photos in chats ----------

    private lateinit var chatTray: LinearLayout
    private val downloading = HashSet<String>()
    private val imgBitmaps = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean = size > 12
    }

    // Photos live in the app's own temporary files (never in the phone's gallery)
    private fun imageDir(): File {
        val d = File(cacheDir, "chat_images")
        d.mkdirs()
        return d
    }

    private fun imageFile(id: String) = File(imageDir(), "$id.jpg")

    // Old downloaded photos are cleared out after a week
    private fun pruneImageCache() {
        try {
            val cutoff = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
            imageDir().listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        } catch (e: Exception) {
        }
    }

    private fun toggleTray() {
        if (chatTray.visibility == View.VISIBLE) {
            chatTray.visibility = View.GONE
        } else {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(chatView.windowToken, 0)
            chatTray.visibility = View.VISIBLE
        }
    }

    private fun pickPhoto() {
        chatTray.visibility = View.GONE
        val i = Intent(Intent.ACTION_GET_CONTENT)
        i.type = "image/*"
        startActivityForResult(Intent.createChooser(i, "Choose a photo"), 78)
    }

    // Reads a photo, turns it the right way up and shrinks it so its longest side is maxSide
    private fun loadScaled(uri: Uri, maxSide: Int): Bitmap {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        var bmp = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opts) }!!
        var orient = 1
        try {
            contentResolver.openInputStream(uri)!!.use {
                orient = android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
            }
        } catch (e: Exception) {
        }
        val m = Matrix()
        when (orient) {
            6 -> m.postRotate(90f)
            3 -> m.postRotate(180f)
            8 -> m.postRotate(270f)
        }
        if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val longest = maxOf(bmp.width, bmp.height)
        if (longest > maxSide) {
            val f = maxSide.toFloat() / longest
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt(), (bmp.height * f).toInt(), true)
        }
        return bmp
    }

    private fun sendPhoto(uri: Uri) {
        val who = chatWith ?: return
        if (who == "sys") return
        toast("Sending photo\u2026")
        val base = if (server.startsWith("http")) server else "http://$server"
        val tok = token
        Thread {
            var error = ""
            try {
                val bmp = loadScaled(uri, 1280)
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                val bytes = out.toByteArray()
                val target = if (who.startsWith("g:")) "group=" + who.substring(2) else "to=" + Uri.encode(who)
                val c = URL(base + "/media/send?" + target + "&w=" + bmp.width + "&h=" + bmp.height).openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 40000
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.setRequestProperty("Authorization", "Bearer $tok")
                c.setRequestProperty("Content-Type", "image/jpeg")
                c.outputStream.use { it.write(bytes) }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "{}"
                c.disconnect()
                val j = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
                if (code == 200) {
                    // keep our own copy so it shows right away (the sender never needs to download it)
                    imageFile(j.getString("media")).writeBytes(bytes)
                } else {
                    error = j.optString("error", "Couldn't send the photo")
                }
            } catch (e: Exception) {
                error = "Couldn't send the photo"
            }
            ui.post {
                if (error.isNotEmpty()) toast(error)
                poll()
            }
        }.start()
    }

    private fun sizeText(bytes: Int): String =
        if (bytes >= 1000000) String.format("%.1f MB", bytes / 1000000.0) else (bytes / 1000).toString() + " KB"

    private fun cachedBitmap(id: String, file: File): Bitmap? {
        imgBitmaps[id]?.let { return it }
        return try {
            val b = BitmapFactory.Options()
            b.inJustDecodeBounds = true
            BitmapFactory.decodeFile(file.path, b)
            var sample = 1
            while (b.outWidth / (sample * 2) >= 900) sample *= 2
            val o = BitmapFactory.Options()
            o.inSampleSize = sample
            val bmp = BitmapFactory.decodeFile(file.path, o)
            if (bmp != null) imgBitmaps[id] = bmp
            bmp
        } catch (e: Exception) {
            null
        }
    }

    // A photo in the chat: the picture once it's on this phone, otherwise a download button
    private fun imageBubble(img: ImgInfo, mine: Boolean): View {
        val maxW = (resources.displayMetrics.widthPixels * 0.6f).toInt()
        val ratio = if (img.w > 0 && img.h > 0) img.h.toFloat() / img.w else 0.75f
        val h = (maxW * ratio).toInt().coerceIn(dp(100), (resources.displayMetrics.heightPixels * 0.45f).toInt())
        val r = dp(18).toFloat()
        val box = FrameLayout(this)
        box.layoutParams = LinearLayout.LayoutParams(maxW, h)
        box.background = GradientDrawable().apply {
            setColor(if (mine) cAccent else Color.parseColor("#ECECF2"))
            cornerRadius = r
        }
        box.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        box.clipToOutline = true

        val file = imageFile(img.id)
        val bmp = if (file.exists()) cachedBitmap(img.id, file) else null
        if (bmp != null) {
            val iv = ImageView(this)
            iv.setImageBitmap(bmp)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            box.addView(iv, FrameLayout.LayoutParams(-1, -1))
        } else if (downloading.contains(img.id)) {
            box.addView(ProgressBar(this), FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
        } else {
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.gravity = Gravity.CENTER
            val btn = ImageView(this)
            btn.setImageResource(R.drawable.ic_download)
            btn.scaleType = ImageView.ScaleType.FIT_CENTER
            btn.setPadding(dp(14), dp(14), dp(14), dp(14))
            btn.background = circleBg(cDialog)
            btn.setOnClickListener { downloadImage(img) }
            col.addView(btn, LinearLayout.LayoutParams(dp(56), dp(56)))
            val label = TextView(this)
            label.text = sizeText(img.size)
            label.textSize = 12f
            label.typeface = fSemi
            label.setTextColor(if (mine) Color.WHITE else cSub)
            label.setPadding(0, dp(6), 0, 0)
            col.addView(label)
            box.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        return box
    }

    private fun downloadImage(img: ImgInfo) {
        if (downloading.contains(img.id)) return
        downloading.add(img.id)
        chatAdapter.notifyDataSetChanged()
        val base = if (server.startsWith("http")) server else "http://$server"
        val tok = token
        Thread {
            var ok = false
            try {
                val c = URL(base + "/media?id=" + img.id).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 20000
                c.setRequestProperty("Authorization", "Bearer $tok")
                if (c.responseCode == 200) {
                    val tmp = File(imageDir(), img.id + ".part")
                    c.inputStream.use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
                    ok = tmp.renameTo(imageFile(img.id))
                }
                c.disconnect()
            } catch (e: Exception) {
            }
            ui.post {
                downloading.remove(img.id)
                if (!ok) toast("Couldn't download the photo")
                chatAdapter.notifyDataSetChanged()
            }
        }.start()
    }

    // ---------- Archived chats / Ignored chats / Archived groups ----------

    private inner class BoxAdapter : BaseAdapter() {
        override fun getCount() = boxItems.size
        override fun getItem(position: Int): Any = boxItems[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
            buildBoxRow(boxItems[position])
    }

    private fun buildBoxRow(b: BoxItem): FrameLayout {
        val name = TextView(this)
        name.text = b.title
        name.textSize = 22f
        name.typeface = fBold
        name.setTextColor(Color.WHITE)
        name.maxLines = 1
        name.ellipsize = TextUtils.TruncateAt.END
        val preview = when {
            b.last.isEmpty() -> "No messages yet"
            b.lastFrom.isEmpty() -> b.last
            b.lastFrom.equals(me, ignoreCase = true) -> "You: " + b.last
            else -> b.lastFrom + ": " + b.last
        }
        val prev = TextView(this)
        prev.text = preview.replace("\n", " ")
        prev.textSize = 15f
        prev.typeface = fBold
        prev.setTextColor(Color.WHITE)
        prev.maxLines = 1
        prev.ellipsize = TextUtils.TruncateAt.END
        prev.setPadding(0, dp(3), 0, 0)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.addView(name)
        col.addView(prev)

        // the big yellow button puts the chat back in the main list
        val back = ImageView(this)
        back.setImageResource(R.drawable.ic_restore)
        back.scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = dp(11)
        back.setPadding(pad, pad, pad, pad)
        back.background = circleBg(cYellow)
        back.setOnClickListener { restoreFromBox(b) }

        val card = LinearLayout(this)
        card.orientation = LinearLayout.HORIZONTAL
        card.gravity = Gravity.CENTER_VERTICAL
        card.minimumHeight = dp(78)
        card.setPadding(dp(16), dp(12), dp(16), dp(12))
        card.addView(if (b.isGroup) defaultAvatar(52) else avatarLink(b.title, 52))
        card.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(14), 0, dp(8), 0) })
        card.addView(back, LinearLayout.LayoutParams(dp(50), dp(50)))
        val outer = FrameLayout(this)
        outer.addView(card, FrameLayout.LayoutParams(-1, -2))
        return outer
    }

    private fun restoreFromBox(b: BoxItem) {
        if (b.isGroup) groups.firstOrNull { "g:" + it.id == b.key }?.let { moveGroup(it, "none") }
        else friends.firstOrNull { it.name == b.key }?.let { moveFriend(it, "none") }
    }

    private fun buildBox() {
        boxView = FrameLayout(this)
        boxView.isClickable = true
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        val back = ImageButton(this)
        back.setImageResource(R.drawable.ic_chevron)
        back.scaleType = ImageView.ScaleType.CENTER
        back.background = null
        back.setOnClickListener { closeBox() }
        boxTitle = TextView(this)
        boxTitle.textSize = 24f
        boxTitle.typeface = fBold
        boxTitle.setTextColor(Color.BLACK)
        boxTitle.gravity = Gravity.CENTER
        boxTitle.maxLines = 1
        val more = ImageButton(this)
        more.setImageResource(R.drawable.ic_more_round)
        more.scaleType = ImageView.ScaleType.CENTER
        more.background = null
        more.setOnClickListener { showBoxMenu() }
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(cGray)
        bar.setPadding(dp(4), dp(6), dp(4), dp(6))
        bar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(boxTitle, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(more, LinearLayout.LayoutParams(dp(48), dp(48)))
        col.addView(bar)

        boxAdapter = BoxAdapter()
        val list = ListView(this)
        list.adapter = boxAdapter
        list.divider = null
        list.setSelector(android.R.color.transparent)
        list.clipToPadding = false
        list.setPadding(0, dp(6), 0, dp(10))
        list.setOnItemClickListener { _, _, pos, _ -> boxItems.getOrNull(pos)?.let { openBoxItem(it) } }
        boxEmpty = TextView(this)
        boxEmpty.gravity = Gravity.CENTER
        boxEmpty.textSize = 16f
        boxEmpty.typeface = fSemi
        boxEmpty.setTextColor(Color.parseColor("#C9C9E8"))
        val body = FrameLayout(this)
        body.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#3631AD"), Color.parseColor("#1F1A78"), Color.parseColor("#150F55")))
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        body.addView(boxEmpty, FrameLayout.LayoutParams(-1, -1))
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = View(this)
        bottom.setBackgroundColor(cGray)
        col.addView(bottom, LinearLayout.LayoutParams(-1, dp(64)))
        boxView.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun rebuildBox() {
        boxItems = if (boxKind == "garchived") {
            groups.filter { it.box == "archived" }.map { BoxItem("g:" + it.id, it.name, it.last, it.lastFrom, true) }
        } else {
            friends.filter { it.box == boxKind }.map { BoxItem(it.name, it.name, it.last, it.lastFrom, false) }
        }
        boxAdapter.notifyDataSetChanged()
        boxEmpty.text = if (boxItems.isEmpty()) "Nothing here" else ""
    }

    private fun openBox(kind: String) {
        dismissMenu()
        dismissAdd()
        boxKind = kind
        boxTitle.text = when (kind) { "ignored" -> "Ignored chats"; "garchived" -> "Archived groups"; else -> "Archived chats" }
        rebuildBox()
        boxView.visibility = View.VISIBLE
        setBars(cGray, cGray)
    }

    private fun closeBox() {
        dismissAdd()
        boxView.visibility = View.GONE
        poll()
    }

    // You can read these chats, but not write in them until they are back in the main list
    private fun openBoxItem(b: BoxItem) {
        if (b.isGroup) groups.firstOrNull { "g:" + it.id == b.key }?.let { openGroup(it) }
        else openChat(b.key)
    }

    private fun showBoxMenu() {
        val red = Color.parseColor("#FF3B30")
        val items = ArrayList<MenuEntry>()
        items.add(MenuEntry("Filter", cDialog) { soon("Filter") })
        if (boxKind == "garchived") {
            items.add(MenuEntry("Leave all", red) { confirmAll(true) })
        } else {
            items.add(MenuEntry("Unfriend all", red) { confirmAll(false) })
            items.add(MenuEntry("Block all", cDialog) { soon("Block all") })
        }
        showDropdown(items, boxView)
    }

    private fun confirmAll(groupsMode: Boolean) {
        showConfirm(
            if (groupsMode) "Are you sure that you want to leave all these groups?"
            else "Are you sure that you want to unfriend everyone in this list?"
        ) {
            if (groupsMode) {
                val list = groups.filter { it.box == "archived" }
                groups = groups.filter { it.box != "archived" }
                refreshHomeUi()
                toast("Left " + list.size + " groups")
                var left = list.size
                for (g in list) api("POST", "/groups/leave", JSONObject().put("group", g.id)) { _, _ ->
                    left--
                    if (left == 0) poll()
                }
            } else {
                val list = friends.filter { it.box == boxKind }
                friends = friends.filter { it.box != boxKind }
                refreshHomeUi()
                toast("Unfriended " + list.size + " people")
                var left = list.size
                for (f in list) api("POST", "/friends/remove", JSONObject().put("username", f.name)) { _, _ ->
                    left--
                    if (left == 0) poll()
                }
            }
        }
    }

    // ---------- search screen ----------

    private inner class SearchAdapter : BaseAdapter() {
        override fun getCount() = found.size
        override fun getItem(position: Int): Any = found[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val f = found[position]
            val name = TextView(this@MainActivity)
            name.text = f.name
            name.textSize = 19f
            name.typeface = fBold
            name.setTextColor(Color.BLACK)
            name.maxLines = 1
            name.ellipsize = TextUtils.TruncateAt.END

            val card = LinearLayout(this@MainActivity)
            card.orientation = LinearLayout.HORIZONTAL
            card.gravity = Gravity.CENTER_VERTICAL
            card.minimumHeight = dp(60)
            card.setPadding(dp(14), dp(8), dp(14), dp(8))
            card.background = roundBg(cGray, 40)
            card.addView(avatarLink(f.name, 36))
            card.addView(name, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(12), 0, dp(8), 0) })
            if (f.status == "friend" || f.status == "sent") {
                val st = TextView(this@MainActivity)
                st.text = if (f.status == "friend") "Friends" else "Sent"
                st.textSize = 14f
                st.typeface = fSemi
                st.setTextColor(cDark)
                card.addView(st)
            } else {
                val plus = ImageView(this@MainActivity)
                plus.setImageResource(R.drawable.ic_plus)
                plus.scaleType = ImageView.ScaleType.CENTER
                plus.background = circleBg(cAccent)
                plus.setOnClickListener { addPerson(f) }
                card.addView(plus, LinearLayout.LayoutParams(dp(38), dp(38)))
            }
            val outer = FrameLayout(this@MainActivity)
            outer.setPadding(dp(20), dp(5), dp(20), dp(5))
            outer.addView(card, FrameLayout.LayoutParams(-1, -2))
            return outer
        }
    }

    private fun buildSearch() {
        searchView = LinearLayout(this)
        searchView.orientation = LinearLayout.VERTICAL
        searchView.setBackgroundColor(Color.WHITE)

        val back = ImageButton(this)
        back.setImageResource(R.drawable.ic_chevron)
        back.scaleType = ImageView.ScaleType.CENTER
        back.background = null
        back.setOnClickListener { closeSearch() }

        searchInput = EditText(this)
        searchInput.hint = "Search people"
        searchInput.textSize = 19f
        searchInput.typeface = fBold
        searchInput.setTextColor(Color.BLACK)
        searchInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        searchInput.imeOptions = EditorInfo.IME_ACTION_SEARCH
        searchInput.setPadding(dp(20), dp(10), dp(20), dp(10))
        searchInput.background = roundBg(Color.WHITE, 30)
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                ui.removeCallbacks(searchRunnable)
                ui.postDelayed(searchRunnable, 300)
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        searchInput.setOnEditorActionListener { _, _, _ ->
            runSearch()
            true
        }

        val go = ImageButton(this)
        go.setImageResource(R.drawable.ic_search_black)
        go.scaleType = ImageView.ScaleType.CENTER
        go.background = null
        go.setOnClickListener { runSearch() }

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(cGray)
        bar.setPadding(dp(6), dp(10), dp(8), dp(10))
        bar.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
        bar.addView(searchInput, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(go, LinearLayout.LayoutParams(dp(44), dp(44)))
        searchView.addView(bar)

        searchAdapter = SearchAdapter()
        val list = ListView(this)
        list.adapter = searchAdapter
        list.divider = null
        list.setSelector(android.R.color.transparent)
        list.clipToPadding = false
        list.setPadding(0, dp(16), 0, dp(16))
        searchEmpty = TextView(this)
        searchEmpty.gravity = Gravity.CENTER
        searchEmpty.textSize = 16f
        searchEmpty.typeface = fSemi
        searchEmpty.setTextColor(cSub)
        val body = FrameLayout(this)
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        body.addView(searchEmpty, FrameLayout.LayoutParams(-1, -1))
        searchView.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun runSearch() {
        val q = searchInput.text.toString().trim()
        if (q.length < 2) {
            found = listOf()
            searchAdapter.notifyDataSetChanged()
            searchEmpty.text = "Type at least 2 letters"
            return
        }
        api("GET", "/users/search?q=" + Uri.encode(q)) { code, j ->
            if (searchInput.text.toString().trim() == q) {
                if (code == 200) {
                    val arr = j.getJSONArray("users")
                    found = (0 until arr.length()).map {
                        val o = arr.getJSONObject(it)
                        val av = o.optInt("avatar_v", 0)
                        avatarVers[o.getString("username").lowercase()] = av
                        Found(o.getString("username"), o.optString("status", "none"), av)
                    }
                    searchAdapter.notifyDataSetChanged()
                    searchEmpty.text = if (found.isEmpty()) "No one found" else ""
                } else {
                    searchEmpty.text = "Can't reach the server"
                }
            }
        }
    }

    // The + next to a person: sends a friend request (or accepts theirs)
    private fun addPerson(f: Found) {
        api("POST", "/friends/add", JSONObject().put("username", f.name)) { code, j ->
            if (code == 200) {
                val msg = j.optString("message", "Done")
                toast(msg)
                val st = if (msg.contains("now friends")) "friend" else "sent"
                found = found.map { if (it.name == f.name) Found(it.name, st, it.avatarV) else it }
                searchAdapter.notifyDataSetChanged()
                poll()
            } else {
                toast(j.optString("error", "Can't reach the server"))
            }
        }
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchView.windowToken, 0)
    }

    private fun openSearch() {
        dismissMenu()
        dismissAdd()
        homeView.visibility = View.GONE
        searchView.visibility = View.VISIBLE
        setBars(cGray, Color.WHITE)
        searchInput.setText("")
        found = listOf()
        searchAdapter.notifyDataSetChanged()
        searchEmpty.text = "Type at least 2 letters"
        searchInput.requestFocus()
        ui.postDelayed({
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    private fun closeSearch() {
        ui.removeCallbacks(searchRunnable)
        hideKeyboard()
        searchView.visibility = View.GONE
        homeView.visibility = View.VISIBLE
        setBars(cGray, cGray)
        poll()
    }

    private fun buildChat() {
        chatView = LinearLayout(this)
        chatView.orientation = LinearLayout.VERTICAL
        chatView.setBackgroundColor(Color.WHITE)

        // top bar: picture, name, three dots
        chatAvatarHolder = FrameLayout(this)
        chatTitle = TextView(this)
        chatTitle.textSize = 26f
        chatTitle.typeface = fBold
        chatTitle.setTextColor(Color.BLACK)
        chatTitle.maxLines = 1
        chatTitle.ellipsize = TextUtils.TruncateAt.END
        val more = ImageButton(this)
        more.setImageResource(R.drawable.ic_more)
        more.scaleType = ImageView.ScaleType.CENTER
        more.background = null
        more.setOnClickListener { soon("This menu") }
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(cGray)
        bar.setPadding(dp(2), dp(10), dp(4), dp(10))
        val back = ImageButton(this)
        back.setImageResource(R.drawable.ic_chevron)
        back.scaleType = ImageView.ScaleType.CENTER
        back.background = null
        back.setOnClickListener { closeChat() }
        bar.addView(back, LinearLayout.LayoutParams(dp(44), dp(46)))
        bar.addView(chatAvatarHolder, LinearLayout.LayoutParams(dp(46), dp(46)))
        bar.addView(chatTitle, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(12), 0, 0, 0) })
        callBtn = ImageButton(this)
        callBtn.setImageResource(R.drawable.ic_call_indigo)
        callBtn.scaleType = ImageView.ScaleType.CENTER
        callBtn.background = null
        callBtn.setOnClickListener { onCallButton() }
        videoBtn = ImageButton(this)
        videoBtn.setImageResource(R.drawable.ic_videocam_indigo)
        videoBtn.scaleType = ImageView.ScaleType.CENTER
        videoBtn.background = null
        videoBtn.setOnClickListener { toast("Video calls are coming soon") }
        bar.addView(callBtn, LinearLayout.LayoutParams(dp(44), dp(48)))
        bar.addView(videoBtn, LinearLayout.LayoutParams(dp(44), dp(48)))
        bar.addView(more, LinearLayout.LayoutParams(dp(48), dp(48)))
        chatView.addView(bar)

        banner2 = makeBanner()
        chatView.addView(banner2)

        chatAdapter = ChatAdapter()
        chatList = ListView(this)
        chatList.adapter = chatAdapter
        chatList.divider = null
        chatList.setSelector(android.R.color.transparent)
        chatList.clipToPadding = false
        chatList.isStackFromBottom = true
        chatList.setPadding(0, dp(8), 0, dp(8))
        chatView.addView(chatList, LinearLayout.LayoutParams(-1, 0, 1f))

        // bottom: + button, message box, send button
        val plus = ImageView(this)
        plus.setImageResource(R.drawable.ic_plus)
        plus.scaleType = ImageView.ScaleType.CENTER
        plus.background = circleBg(cAccent)
        plus.setOnClickListener { toggleTray() }

        val input = EditText(this)
        input.hint = "Message"
        input.textSize = 16f
        input.typeface = fBold
        input.setTextColor(Color.BLACK)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.maxLines = 4
        input.setOnClickListener { chatTray.visibility = View.GONE }
        input.setPadding(dp(18), dp(10), dp(18), dp(10))
        input.background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(26).toFloat()
            setStroke(dp(3), cAccent)
        }

        val send = ImageButton(this)
        send.setImageResource(R.drawable.ic_send)
        send.scaleType = ImageView.ScaleType.CENTER
        send.background = circleBg(cAccent)
        send.setOnClickListener {
            val text = input.text.toString().trim()
            val who = chatWith
            if (text.isNotEmpty() && who != null) {
                input.text.clear()
                val isGroup = who.startsWith("g:")
                val body = if (isGroup) JSONObject().put("group", who.substring(2).toInt()).put("text", text)
                else JSONObject().put("to", who).put("text", text)
                api("POST", if (isGroup) "/groups/send" else "/send", body) { code, j ->
                    if (code != 200) toast(j.optString("error", "Send failed"))
                    poll()
                }
            }
        }

        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.HORIZONTAL
        bottom.gravity = Gravity.CENTER_VERTICAL
        bottom.setPadding(dp(8), dp(8), dp(8), dp(8))
        bottom.setBackgroundColor(Color.WHITE)
        bottom.addView(plus, LinearLayout.LayoutParams(dp(46), dp(46)))
        bottom.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(8), 0, dp(8), 0) })
        bottom.addView(send, LinearLayout.LayoutParams(dp(46), dp(46)))
        chatBottom = bottom
        chatView.addView(bottom)

        // the attachment tray under the message box (opened with the + button)
        chatTray = LinearLayout(this)
        chatTray.orientation = LinearLayout.VERTICAL
        chatTray.setBackgroundColor(cDialog)
        chatTray.setPadding(dp(8), dp(12), dp(8), dp(10))
        chatTray.visibility = View.GONE
        val trayItems = listOf<Triple<String, Int, () -> Unit>>(
            Triple("Gallery", R.drawable.ic_att_gallery) { pickPhoto() },
            Triple("Camera", R.drawable.ic_att_camera) { soon("Camera") },
            Triple("File", R.drawable.ic_att_file) { soon("Files") },
            Triple("Gift", R.drawable.ic_att_gift) { soon("Gifts") },
            Triple("Poll", R.drawable.ic_att_poll) { soon("Polls") },
            Triple("Text effects", R.drawable.ic_att_text) { soon("Text effects") },
            Triple("Voice note", R.drawable.ic_att_mic) { soon("Voice notes") },
            Triple("Stickers", R.drawable.ic_att_sticker) { soon("Stickers") }
        )
        for (rowNo in 0 until 2) {
            val trayRow = LinearLayout(this)
            trayRow.orientation = LinearLayout.HORIZONTAL
            for (colNo in 0 until 4) {
                val (label, icon, action) = trayItems[rowNo * 4 + colNo]
                val cell = LinearLayout(this)
                cell.orientation = LinearLayout.VERTICAL
                cell.gravity = Gravity.CENTER_HORIZONTAL
                cell.setPadding(0, dp(4), 0, dp(4))
                val circle = ImageView(this)
                circle.setImageResource(icon)
                circle.scaleType = ImageView.ScaleType.FIT_CENTER
                circle.setPadding(dp(16), dp(16), dp(16), dp(16))
                circle.background = circleBg(cGray)
                circle.setOnClickListener { action() }
                cell.addView(circle, LinearLayout.LayoutParams(dp(62), dp(62)))
                val name = TextView(this)
                name.text = label
                name.textSize = 14f
                name.typeface = fBold
                name.setTextColor(cGray)
                name.gravity = Gravity.CENTER
                name.setPadding(0, dp(4), 0, 0)
                cell.addView(name)
                trayRow.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            }
            chatTray.addView(trayRow)
        }
        chatView.addView(chatTray)

        chatReadOnly = TextView(this)
        chatReadOnly.text = "Only System can post here"
        chatReadOnly.textSize = 14f
        chatReadOnly.typeface = fSemi
        chatReadOnly.setTextColor(cSub)
        chatReadOnly.gravity = Gravity.CENTER
        chatReadOnly.setPadding(dp(16), dp(16), dp(16), dp(16))
        chatReadOnly.setBackgroundColor(Color.WHITE)
        chatReadOnly.visibility = View.GONE
        chatView.addView(chatReadOnly)
    }

    private fun openGroup(g: Group) = openChatKey("g:" + g.id, g.name)

    private fun openChat(name: String) = openChatKey(name, name)

    private fun openChatKey(key: String, title: String) {
        dismissMenu()
        dismissAdd()
        searchView.visibility = View.GONE
        otherView.visibility = View.GONE
        chatWith = key
        lastId = 0
        msgs.clear()
        chatAdapter.notifyDataSetChanged()
        chatTitle.text = title
        chatAvatarHolder.removeAllViews()
        setChatAvatar(key, title)
        callBtn.visibility = if (key == "sys") View.GONE else View.VISIBLE
        chatTray.visibility = View.GONE
        videoBtn.visibility = if (key == "sys") View.GONE else View.VISIBLE
        val box = when {
            key == "sys" -> ""
            key.startsWith("g:") -> groups.firstOrNull { "g:" + it.id == key }?.box ?: ""
            else -> friends.firstOrNull { it.name.equals(key, ignoreCase = true) }?.box ?: ""
        }
        val readOnly = key == "sys" || box.isNotEmpty()
        chatBottom.visibility = if (readOnly) View.GONE else View.VISIBLE
        chatReadOnly.visibility = if (readOnly) View.VISIBLE else View.GONE
        chatReadOnly.text = when {
            key == "sys" -> "Only System can post here"
            box == "ignored" -> "Remove this chat from Ignored chats to send messages"
            else -> "Remove this chat from Archives to send messages"
        }
        homeView.visibility = View.GONE
        chatView.visibility = View.VISIBLE
        setBars(cGray, Color.WHITE)
        poll()
    }

    private fun closeChat() {
        chatWith = null
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(chatView.windowToken, 0)
        chatView.visibility = View.GONE
        homeView.visibility = View.VISIBLE
        setBars(cGray, cGray)
        poll()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when {
            callView.visibility == View.VISIBLE -> moveTaskToBack(true)
            otherView.visibility == View.VISIBLE -> closeOther()
            menuOverlay != null -> dismissMenu()
            addOverlay != null -> dismissAdd()
            searchView.visibility == View.VISIBLE -> closeSearch()
            chatWith != null -> closeChat()
            boxView.visibility == View.VISIBLE -> closeBox()
            else -> super.onBackPressed()
        }
    }
}
