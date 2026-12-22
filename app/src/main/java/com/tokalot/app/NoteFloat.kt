package com.tokalot.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Float a note (beta): a small panel that floats over whatever app is open, to read a note, a shared voice message's
 * transcript, its summary or its points while recording a reply somewhere else (WhatsApp's hold-to-record, say).
 *
 * It never takes the keyboard or the touches beside it, so the app underneath keeps working. It sizes itself to what
 * it shows, up to about half the screen, and can be dragged by its top bar, resized from its corner, shrunk to a pill
 * and scrolled by hand or on its own (like a teleprompter).
 *
 * Shown through the accessibility service when its switch is on (no extra permission), otherwise as an app overlay,
 * which needs Android's "Display over other apps" for Tokalot. Opened from the keyboard (top bar button or its menu),
 * the floating mic's flick menu, a Quick Settings tile, the app icon's long-press menu, or a note's ⋮ menu.
 */
object NoteFloat {
    private val main = Handler(Looper.getMainLooper())
    private var panel: Panel? = null

    val isShowing get() = panel != null

    /** Shows the panel (on [noteId], else the list), or closes it when it's already up and no note was asked for. */
    fun toggle(ctx: Context, noteId: Long? = null) = main.post {
        val p = panel
        if (p != null && noteId == null) hide() else show(ctx, noteId)
    }

    /**
     * Shows the panel, on note [noteId] or else on the list. False when it can't be shown yet: Tokalot needs
     * "Display over other apps" first (that settings page is opened, with a toast saying what to turn on).
     */
    fun show(ctx: Context, noteId: Long? = null): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { show(ctx, noteId) }; return true }
        panel?.let { p -> if (noteId != null) p.openNote(noteId) else p.expand(); return true }
        val service = OfflineFlowService.instance
        val host: Context
        val type: Int
        when {
            service != null -> { host = service; type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY }
            Settings.canDrawOverlays(ctx) -> { host = ctx.applicationContext; type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY }
            else -> { askPermission(ctx); return false }
        }
        return try {
            val p = Panel(host, type)
            panel = p
            p.attach(noteId)
            true
        } catch (e: Exception) {
            panel = null
            toast(ctx, "Couldn't float the note: ${e.message}")
            false
        }
    }

    fun hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { hide() }; return }
        panel?.detach()
        panel = null
    }

    /** The accessibility service is going: a panel it was holding goes with it. */
    fun hostGone(host: Context) {
        val p = panel ?: return
        if (p.host === host) { p.detach(); panel = null }
    }

    /** Opens Android's "Display over other apps" page for Tokalot, saying what to turn on. */
    fun askPermission(ctx: Context) {
        toast(ctx, "To float notes, turn on \"Display over other apps\" for Tokalot (or the Tokalot accessibility switch), then try again.")
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun toast(ctx: Context, s: String) = main.post { Toast.makeText(ctx.applicationContext, s, Toast.LENGTH_LONG).show() }

    // ------------------------------------------------------------------ what it lists

    /** One thing that can be floated: a note, or something shared in (a voice message, a WhatsApp chat). */
    class Item(val id: Long, val time: Long, val title: String, val meta: String, val shared: Boolean)

    /** Shared in (on Home) or the user's own notes, newest first. Titles come from the media's info, else the first line. */
    fun items(ctx: Context, shared: Boolean): List<Item> = Notes.all(ctx).filter { it.home == shared }.sortedByDescending { it.time }.take(200).map { n ->
        val info = NoteImport.info(ctx, n.id)
        val first = n.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val title = info?.title ?: first.take(80).ifEmpty { "Untitled" }
        val bits = ArrayList<String>()
        bits += when {
            info?.chat != null -> "Chat"
            info?.audio != null -> "Voice" + (info.duration.takeIf { it > 0 }?.let { " " + NoteMedia.clock(it) } ?: "")
            else -> "Text"
        }
        info?.source?.let { bits += it }
        bits += ago(n.time)
        Item(n.id, n.time, title, bits.joinToString(" · "), shared)
    }

    private fun ago(t: Long): String {
        val now = System.currentTimeMillis()
        val day = 24 * 3600_000L
        return when {
            now - t < 60_000 -> "just now"
            now - t < 3600_000 -> "${(now - t) / 60_000} min ago"
            now - t < day -> SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(t))
            now - t < 6 * day -> SimpleDateFormat("EEE h:mm a", Locale.getDefault()).format(Date(t))
            else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(t))
        }
    }

    /** The points (index) as text: a topic line whenever the topic changes, then its points as bullets. */
    fun pointsText(points: List<NoteMedia.Point>): CharSequence {
        val b = SpannableStringBuilder()
        var last: String? = null
        for (p in points) {
            if (!p.topic.equals(last, ignoreCase = true)) {
                if (b.isNotEmpty()) b.append("\n")
                val s = b.length
                b.append(p.topic).append("\n")
                b.setSpan(StyleSpan(Typeface.BOLD), s, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                last = p.topic
            }
            b.append("• ").append(p.text).append("\n")
        }
        return b.trimEnd()
    }

    private fun SpannableStringBuilder.trimEnd(): CharSequence {
        var e = length
        while (e > 0 && this[e - 1].isWhitespace()) e--
        return subSequence(0, e)
    }

    // ------------------------------------------------------------------ the panel

    /** The panel's own colours: it shows over other apps, so it follows the phone's dark mode rather than Tokalot's screens. */
    private class Look(dark: Boolean) {
        val bg = if (dark) 0xF21C1C1E.toInt() else 0xF7FFFFFF.toInt()
        val text = if (dark) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt()
        val sub = if (dark) 0xFF98989F.toInt() else 0xFF6B6B70.toInt()
        val line = if (dark) 0xFF3A3A3C.toInt() else 0xFFE4E4E7.toInt()
        val chip = if (dark) 0xFF2C2C2E.toInt() else 0xFFEFEFF1.toInt()
        val chipOn = if (dark) 0xFFF2F2F7.toInt() else 0xFF1C1C1E.toInt()
        val chipOnText = if (dark) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt()
    }

    /** A frame that never grows past [maxH], so the panel wraps short text and scrolls long text. */
    private class MaxBox(ctx: Context) : FrameLayout(ctx) {
        var maxH = Int.MAX_VALUE
            set(v) { field = v; requestLayout() }
        override fun onMeasure(w: Int, h: Int) {
            val size = MeasureSpec.getSize(h)
            val cap = if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED) maxH else minOf(maxH, size)
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
        }
    }

    @SuppressLint("ClickableViewAccessibility", "ViewConstructor")
    private class Panel(val host: Context, private val type: Int) {
        private val ctx: Context = ContextThemeWrapper(host, android.R.style.Theme_DeviceDefault)
        private val wm = host.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private val sp = host.getSharedPreferences("note_float", Context.MODE_PRIVATE) // this phone only, never synced
        private val prefs = Prefs(host)
        private val look = Look((host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
        private val dm = host.resources.displayMetrics
        private fun dp(v: Int) = (v * dm.density).toInt()

        private val root = MaxBox(ctx)
        private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        private val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            // Never the keyboard's focus, and touches beside it go to the app underneath.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }

        private var attached = false
        private var minimized = false
        private var noteId: Long? = null
        private var tab = Tab.FULL
        private var shared = sp.getBoolean("shared", true)
        private var textSp = sp.getFloat("text_sp", 17f)
        private var scrollSpeed = sp.getInt("scroll_speed", 2)
        private var autoScroll = false
        private var busy = false
        private var body: ScrollView? = null
        private var bodyText: TextView? = null
        private var playButton: TextView? = null

        enum class Tab(val label: String) { FULL("Full"), SUMMARY("Summary"), POINTS("Points") }

        private val screenW get() = dm.widthPixels
        private val screenH get() = dm.heightPixels
        private fun defaultW() = minOf(screenW - dp(16), dp(440))

        fun attach(id: Long?) {
            root.background = GradientDrawable().apply { setColor(look.bg); cornerRadius = dp(18).toFloat(); setStroke(dp(1), look.line) }
            root.elevation = dp(8).toFloat()
            root.clipToOutline = true
            root.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            root.addView(grip(), FrameLayout.LayoutParams(dp(28), dp(28), Gravity.BOTTOM or Gravity.END))
            params.width = sp.getInt("w", 0).takeIf { it > dp(160) }?.coerceAtMost(screenW) ?: defaultW()
            root.maxH = sp.getInt("h", 0).takeIf { it > dp(120) }?.coerceAtMost(screenH - dp(48)) ?: (screenH * 0.45).toInt()
            params.x = sp.getInt("x", (screenW - params.width) / 2).coerceIn(0, maxOf(0, screenW - params.width))
            params.y = sp.getInt("y", dp(56)).coerceIn(0, maxOf(0, screenH - dp(80)))
            if (id != null) { noteId = id; tab = Tab.FULL }
            build()
            wm.addView(root, params)
            attached = true
        }

        fun detach() {
            stopScroll()
            if (!attached) return
            attached = false
            runCatching { wm.removeView(root) }
        }

        fun openNote(id: Long) { minimized = false; noteId = id; tab = Tab.FULL; build() }
        fun expand() { if (minimized) { minimized = false; build() } }

        private fun update() { if (attached) runCatching { wm.updateViewLayout(root, params) } }

        private fun savePlace() = sp.edit().putInt("x", params.x).putInt("y", params.y).apply()

        // --------------------------------------------------------- building

        private fun build() {
            stopScroll()
            col.removeAllViews()
            body = null; bodyText = null; playButton = null
            root.getChildAt(1)?.visibility = if (minimized) View.GONE else View.VISIBLE
            if (minimized) {
                buildPill()
                params.width = WindowManager.LayoutParams.WRAP_CONTENT
                update()
                return
            }
            params.width = sp.getInt("w", 0).takeIf { it > dp(160) }?.coerceAtMost(screenW) ?: defaultW()
            params.x = params.x.coerceIn(0, maxOf(0, screenW - params.width))
            val id = noteId
            val note = id?.let { i -> Notes.all(host).firstOrNull { it.id == i } }
            if (note == null) buildList() else buildNote(note)
            update()
        }

        private fun buildPill() {
            val title = noteId?.let { id -> NoteImport.info(host, id)?.title ?: Notes.all(host).firstOrNull { it.id == id }?.text?.take(40) }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(6), dp(4), dp(6))
            }
            row.addView(icon(R.drawable.ic_float, look.text), LinearLayout.LayoutParams(dp(20), dp(20)))
            row.addView(label(title ?: "Notes", 14f, look.text, bold = true).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(180); setPadding(dp(8), 0, dp(4), 0)
            })
            row.addView(iconBtn(R.drawable.ic_close, "Close") { hide() })
            dragWith(row) { minimized = false; build() }
            row.contentDescription = "Floating note, shrunk. Tap to open."
            col.addView(row)
        }

        private fun header(title: String, back: Boolean): LinearLayout {
            val bar = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(if (back) 0 else 14), 0, 0, 0)
                minimumHeight = dp(44)
            }
            if (back) bar.addView(iconBtn(R.drawable.ic_back, "Back to the list") { noteId = null; build() })
            bar.addView(label(title, 15f, look.text, bold = true).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            bar.addView(label("–", 22f, look.sub, bold = true).apply {
                gravity = Gravity.CENTER
                contentDescription = "Shrink to a small button"
                setOnClickListener { minimized = true; build() }
            }, LinearLayout.LayoutParams(dp(40), dp(44)))
            bar.addView(iconBtn(R.drawable.ic_close, "Close") { hide() })
            dragWith(bar, null)
            return bar
        }

        private fun buildList() {
            col.addView(header("Float a note", back = false))
            val chips = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), 0, dp(10), dp(6)) }
            chips.addView(chip("Shared & imported", shared) { setShared(true) })
            chips.addView(chip("My notes", !shared) { setShared(false) }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
            col.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            col.addView(divider())
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(2), 0, dp(10)) }
            val items = runCatching { items(host, shared) }.getOrDefault(emptyList())
            if (items.isEmpty()) {
                list.addView(label(if (shared) "Nothing shared in yet. Share a voice message or a chat to Tokalot and it shows here."
                    else "No notes yet.", 14f, look.sub).apply { setPadding(dp(14), dp(12), dp(14), dp(12)) })
            }
            for (it in items) list.addView(row(it))
            val sv = ScrollView(ctx).apply { isVerticalScrollBarEnabled = true; addView(list) }
            col.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        private fun setShared(v: Boolean) { if (shared != v) { shared = v; sp.edit().putBoolean("shared", v).apply(); build() } }

        private fun row(item: Item): View = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = pressable()
            addView(label(item.title, 15f, look.text, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(label(item.meta, 12.5f, look.sub).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            isClickable = true
            contentDescription = "${item.title}, ${item.meta}"
            setOnClickListener { noteId = item.id; tab = Tab.FULL; build() }
        }

        private fun buildNote(note: Notes.Note) {
            val info = NoteImport.info(host, note.id)
            val title = info?.title ?: note.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(80) ?: "Note"
            col.addView(header(title, back = true))
            val segments = info?.segments.orEmpty()
            val hasPoints = info?.index != null || segments.size >= 2
            if (tab == Tab.POINTS && !hasPoints) tab = Tab.FULL

            // Tabs on the left, text size and auto-scroll on the right.
            val tools = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(4), dp(6)) }
            val tabs = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (t in Tab.values()) {
                if (t == Tab.POINTS && !hasPoints) continue
                tabs.addView(chip(t.label, t == tab) { if (tab != t) { tab = t; build() } }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
            }
            tools.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(tabs) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tools.addView(textBtn("A−", "Smaller text") { setSize(textSp - 1.5f) })
            tools.addView(textBtn("A+", "Bigger text") { setSize(textSp + 1.5f) })
            val play = textBtn("▶", "Scroll by itself") { if (autoScroll) stopScroll() else startScroll() }
            play.setOnLongClickListener { cycleSpeed(); true }
            playButton = play
            tools.addView(play)
            col.addView(tools)
            col.addView(divider())

            val tv = label("", textSp, look.text).apply {
                setLineSpacing(0f, 1.25f)
                setPadding(dp(14), dp(10), dp(14), dp(28)) // room at the end for the resize corner
            }
            bodyText = tv
            val sv = ScrollView(ctx).apply { isVerticalScrollBarEnabled = true; addView(tv) }
            // A finger on the text is the reader taking over: auto-scroll stops.
            sv.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN && autoScroll) stopScroll(); false }
            body = sv
            col.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            when (tab) {
                Tab.FULL -> tv.text = note.text.ifBlank { "This note is empty." }
                Tab.SUMMARY -> {
                    val level = prefs.noteSummaryLevel
                    val s = info?.summary(level) ?: info?.let { i -> (5 downTo 1).firstNotNullOfOrNull { i.summary(it) } }
                    if (s != null) tv.text = s
                    else make(tv, "summary") {
                        val voice = info?.audio != null
                        val sum = NoteImport.ask(prefs, NoteMedia.summarySystem(level, voice), NoteMedia.summaryUser(note.text), NoteMedia.summaryMaxTokens(level)).trim()
                        if (sum.isEmpty()) throw IllegalStateException("the AI sent nothing back")
                        NoteImport.update(host, note.id) { o -> (o.optJSONObject("summaries") ?: org.json.JSONObject().also { o.put("summaries", it) }).put("$level", sum) }
                    }
                }
                Tab.POINTS -> {
                    val pts = info?.index
                    if (pts != null) tv.text = if (pts.isEmpty()) "Nothing to list." else pointsText(pts)
                    else make(tv, "points") {
                        val points = NoteMedia.parseIndex(NoteImport.ask(prefs, NoteMedia.INDEX_SYSTEM, NoteMedia.indexUser(segments), 2400), segments)
                        NoteImport.update(host, note.id) { o ->
                            o.put("index", org.json.JSONArray().also { arr -> points.forEach { arr.put(org.json.JSONArray().put(it.time).put(it.topic).put(it.text)) } })
                        }
                    }
                }
            }
        }

        /** Asks the AI for this note's [what] (saved with the note, as its page would), then shows it. */
        private fun make(tv: TextView, what: String, work: () -> Unit) {
            if (!NoteImport.canAsk(prefs)) {
                tv.text = "Making the $what needs an AI key (Settings › AI cleanup). The full text is on the Full tab."
                return
            }
            if (busy) { tv.text = "Making the $what…"; return }
            busy = true
            tv.text = "Making the $what…"
            val id = noteId
            Thread {
                val r = runCatching { work() }
                main.post {
                    busy = false
                    if (!attached) return@post
                    if (r.isFailure) { if (noteId == id) tv.text = "Couldn't make the $what: ${r.exceptionOrNull()?.message}" }
                    else if (noteId == id && !minimized) build()
                }
            }.start()
        }

        private fun setSize(v: Float) {
            textSp = v.coerceIn(12f, 34f)
            sp.edit().putFloat("text_sp", textSp).apply()
            bodyText?.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
        }

        // --------------------------------------------------------- auto-scroll

        /** Pixels a second at each speed (long-press ▶ to change). */
        private val speeds = intArrayOf(12, 22, 34, 50, 72)
        private var lastFrame = 0L
        private var carry = 0f
        private val tick = object : Runnable {
            override fun run() {
                val sv = body ?: return stopScroll()
                val now = System.nanoTime()
                val dt = if (lastFrame == 0L) 0f else (now - lastFrame) / 1e9f
                lastFrame = now
                carry += speeds[scrollSpeed.coerceIn(0, speeds.size - 1)] * dm.density * dt
                val step = carry.toInt()
                if (step > 0) { carry -= step; sv.scrollBy(0, step) }
                if (!sv.canScrollVertically(1)) { stopScroll(); return }
                main.postDelayed(this, 16)
            }
        }

        private fun startScroll() {
            val sv = body ?: return
            if (!sv.canScrollVertically(1)) { toastHere("It all fits, nothing to scroll."); return }
            autoScroll = true; lastFrame = 0L; carry = 0f
            playButton?.text = "❚❚"
            playButton?.contentDescription = "Stop scrolling"
            main.post(tick)
        }

        private fun stopScroll() {
            autoScroll = false
            main.removeCallbacks(tick)
            playButton?.text = "▶"
            playButton?.contentDescription = "Scroll by itself"
        }

        private fun cycleSpeed() {
            scrollSpeed = (scrollSpeed + 1) % speeds.size
            sp.edit().putInt("scroll_speed", scrollSpeed).apply()
            toastHere("Scroll speed ${scrollSpeed + 1} of ${speeds.size}")
        }

        private fun toastHere(s: String) = Toast.makeText(host.applicationContext, s, Toast.LENGTH_SHORT).show()

        // --------------------------------------------------------- moving and resizing

        /** Dragging [v] moves the panel; a tap (no drag) runs [onTap]. */
        private fun dragWith(v: View, onTap: (() -> Unit)?) {
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
            val slop = dp(6)
            v.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; moved = false; true }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                        if (moved) {
                            val w = if (root.width > 0) root.width else params.width
                            params.x = (startX + dx.toInt()).coerceIn(0, maxOf(0, screenW - w))
                            params.y = (startY + dy.toInt()).coerceIn(0, maxOf(0, screenH - dp(40)))
                            update()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> { if (moved) savePlace() else onTap?.invoke(); true }
                    MotionEvent.ACTION_CANCEL -> { if (moved) savePlace(); true }
                    else -> false
                }
            }
        }

        /** The corner that resizes the panel: wider or narrower, and how tall it may grow. */
        private fun grip(): View = object : View(ctx) {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = look.sub; strokeWidth = dp(2).toFloat(); strokeCap = android.graphics.Paint.Cap.ROUND
            }
            override fun onDraw(c: android.graphics.Canvas) {
                val w = width.toFloat(); val h = height.toFloat(); val g = dp(6).toFloat()
                c.drawLine(w - g, h - g * 3, w - g * 3, h - g, paint)
                c.drawLine(w - g, h - g * 1.8f, w - g * 1.8f, h - g, paint)
            }
        }.apply {
            contentDescription = "Resize"
            var downX = 0f; var downY = 0f; var startW = 0; var startH = 0
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startW = root.width; startH = root.height; true }
                    MotionEvent.ACTION_MOVE -> {
                        params.width = (startW + (e.rawX - downX).toInt()).coerceIn(dp(180), screenW - params.x)
                        root.maxH = (startH + (e.rawY - downY).toInt()).coerceIn(dp(120), screenH - params.y)
                        update()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        sp.edit().putInt("w", params.width).putInt("h", root.maxH).apply(); true
                    }
                    else -> false
                }
            }
        }

        // --------------------------------------------------------- small parts

        private fun label(s: CharSequence, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

        private fun icon(res: Int, tint: Int) = ImageView(ctx).apply { setImageResource(res); setColorFilter(tint) }

        private fun iconBtn(res: Int, desc: String, onClick: () -> Unit) = ImageView(ctx).apply {
            setImageResource(res); setColorFilter(look.sub)
            setPadding(dp(11), dp(11), dp(11), dp(11))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(44))
            contentDescription = desc
            background = pressable()
            setOnClickListener { onClick() }
        }

        private fun textBtn(s: String, desc: String, onClick: () -> Unit) = label(s, 15f, look.text, bold = true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(36))
            contentDescription = desc
            background = pressable()
            setOnClickListener { onClick() }
        }

        private fun chip(s: String, on: Boolean, onClick: () -> Unit) = label(s, 13.5f, if (on) look.chipOnText else look.text, bold = on).apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply { setColor(if (on) look.chipOn else look.chip); cornerRadius = dp(100).toFloat() }
            isClickable = true
            setOnClickListener { onClick() }
        }

        private fun divider() = View(ctx).apply {
            setBackgroundColor(look.line)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1).coerceAtLeast(1))
        }

        private fun pressable() = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(if (look.text == 0xFFF2F2F7.toInt()) 0x33FFFFFF else 0x22000000), null,
            android.graphics.drawable.ColorDrawable(Color.WHITE))
    }
}
