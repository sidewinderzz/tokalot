package com.tokalot.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * The Words tab: Dictionary, Snippets and Style together, since all three shape how Tokalot writes, whether you
 * dictate or type, and most people set them once. Chips at the top switch between them.
 */
class WordsScreen(private val a: MainActivity) {
    fun build(): View = with(a) {
        val chips = FlowRow(this, dp(8)).apply { setPadding(dp(20), dp(4), dp(20), 0) }
        MainActivity.WordsPage.values().forEach { p ->
            chips.addView(tagChip(p.label, selected = wordsPage == p) {
                if (wordsPage != p) { wordsPage = p; render() }
            }.apply { contentDescription = if (wordsPage == p) "${p.label}, selected" else p.label })
        }
        val page = when (wordsPage) {
            MainActivity.WordsPage.DICTIONARY -> DictionaryScreen(this).build()
            MainActivity.WordsPage.SNIPPETS -> SnippetsScreen(this).build()
            MainActivity.WordsPage.STYLE -> StyleScreen(this).build()
        }
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(chips, lp())
            addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }
}

/**
 * The Keyboard tab, for people who use Tokalot Keyboard: whether it's on, a box to try it, the switches people
 * change most, and its looks drawn as real keyboards to pick from. Every other keyboard setting is one tap
 * further, in Settings › Keyboard.
 */
class KeyboardTab(private val a: MainActivity) {
    fun build(): View = with(a) {
        val col = column()
        col.addView(heading("Keyboard"), lp().margins(this, t = 8, b = 12))

        // Is it on, and is it the keyboard in use?
        val status = card()
        fun statusRow(title: String, done: Boolean, doneText: String, action: String, onClick: () -> Unit) {
            if (status.childCount > 0) status.addView(divider())
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(title, 17f))
                addView(text(if (done) doneText else "Not yet", 14f, if (done) C.GOOD else C.SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            status.addView(row(texts, if (done) spacer() else pill(action) { onClick() }).apply {
                setPadding(dp(20), dp(14), dp(16), dp(14))
            })
        }
        statusRow("Turn on Tokalot Keyboard", TokalotKeyboard.isEnabled(this), "On", "Turn on") {
            startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        statusRow("Use it as your keyboard", TokalotKeyboard.isCurrent(this), "In use", "Switch") {
            if (!TokalotKeyboard.isEnabled(this)) startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
            else getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showInputMethodPicker()
        }
        col.addView(status)

        // Try it right here.
        col.addView(text("Try it", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
        col.addView(field("Type or tap the mic to talk…", multiLine = true).apply { minLines = 2 }, lp())

        // The switches people change most.
        val sw = card()
        fun add(title: String, note: String, on: Boolean, set: (Boolean) -> Unit) {
            if (sw.childCount > 0) sw.addView(divider())
            sw.addView(switchRow(title, note, on, onChange = set))
        }
        add("Autocorrect", "Fixes a mistyped word when you type a space", prefs.kbAutocorrect) { prefs.kbAutocorrect = it }
        add("Swipe typing", "Slide your finger from letter to letter", prefs.kbSwipe) { prefs.kbSwipe = it }
        add("Number row", "Digits above the letters, always showing", prefs.kbNumberRow) { prefs.kbNumberRow = it }
        col.addView(sw, lp().margins(this, t = 16))

        keyboardLooks(col)

        val more = card()
        more.addView(row(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("All keyboard settings", 17f))
                addView(text("Colour, clipboard, codes, learning, sounds, calibration", 14f, C.SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            icon(R.drawable.ic_expand, 20, C.SUB).apply { rotation = -90f },
        ).apply {
            setPadding(dp(20), dp(14), dp(16), dp(14))
            minimumHeight = dp(TOUCH_DP + 8)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), null, null)
            setOnClickListener { openSettings(SettingsScreen.KEYBOARD) }
        })
        col.addView(more, lp().margins(this, t = 16))
        scroll(col)
    }
}

/**
 * How the keyboard looks: light, dark or matching the phone, then every key style drawn as a real keyboard (the same
 * drawing the keyboard itself uses), so you see it before you pick it, like Gboard's themes. On the Keyboard tab and
 * in Settings › Keyboard.
 */
internal fun MainActivity.keyboardLooks(col: LinearLayout) {
    col.addView(text("Look", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
    val modes = FlowRow(this, dp(8))
    listOf("auto" to "Match phone", "light" to "Light", "dark" to "Dark").forEach { (id, label) ->
        modes.addView(tagChip(label, selected = prefs.kbTheme == id) {
            if (prefs.kbTheme != id) { prefs.kbTheme = id; render() }
        })
    }
    col.addView(modes, lp())
    val dark = when (prefs.kbTheme) {
        "dark" -> true
        "light" -> false
        else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
    val accent = Accents.keyboard(this, prefs, dark, KeyboardTheme.MATERIAL)
    val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    var line: LinearLayout? = null
    KeyboardTheme.STYLE_NAMES.forEachIndexed { i, (id, names) ->
        if (i % 2 == 0) line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }.also { grid.addView(it, lp().margins(this, t = 10)) }
        val picked = prefs.kbStyle == id
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(6), dp(6), dp(8))
            background = rounded(C.CARD, 14, if (picked) C.visible(prefs.accent) else C.CARD, if (picked) 2 else 1)
            contentDescription = if (picked) "${names.first} keyboard look, selected" else "${names.first} keyboard look"
            isClickable = true
            setOnClickListener { if (prefs.kbStyle != id) { prefs.kbStyle = id; render() } }
            val tint = if (id == KeyboardTheme.MATERIAL_GRADIENT) Accents.keyboard(this@keyboardLooks, prefs, dark, id) else accent
            addView(KeyboardPreview.image(this@keyboardLooks, KeyboardTheme.make(dark, id, tint), "$id/$dark/$tint"), lp())
            addView(text(names.first, 14f, if (picked) C.TEXT else C.SUB, bold = picked).apply { setPadding(0, dp(6), 0, 0) })
        }
        line?.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (i % 2 == 0) rightMargin = dp(5) else leftMargin = dp(5)
        })
    }
    // An odd number of styles: an empty half keeps the last tile the same size as the others.
    if (KeyboardTheme.STYLE_NAMES.size % 2 == 1) line?.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(5) })
    col.addView(grid, lp())
}

/** Small pictures of the keyboard in a given look, drawn by a real [KeyboardView] off screen and kept while the app runs. */
object KeyboardPreview {
    private val cache = HashMap<String, Bitmap>()

    fun image(ctx: Context, theme: KeyboardTheme, key: String): View {
        val img = ImageView(ctx).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        runCatching { draw(ctx, theme, key) }.getOrNull()?.let { img.setImageBitmap(it) }
        return FrameLayout(ctx).apply {
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, ctx.dpf(8))
            }
            addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun draw(ctx: Context, theme: KeyboardTheme, key: String): Bitmap {
        cache[key]?.let { return it }
        val w = ctx.resources.displayMetrics.widthPixels
        val v = KeyboardView(ctx, Quiet)
        v.keyPopups = false
        v.theme = theme
        v.suggestions = listOf("Hello", "Hi", "Hey")
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val full = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(full))
        // Half size is plenty for a tile half the screen wide.
        val small = Bitmap.createScaledBitmap(full, full.width / 2, full.height / 2, true)
        if (small !== full) full.recycle()
        cache[key] = small
        return small
    }

    /** A preview doesn't take touches, so nothing listens. */
    private object Quiet : KeyboardView.Listener {
        override fun onKey(code: Int, x: Float, y: Float) {}
        override fun onText(text: String) {}
        override fun onLongPress(code: Int) = false
        override fun onGlideStart(x: Float, y: Float) {}
        override fun onGlideMove(x: Float, y: Float) {}
        override fun onGlideEnd() {}
        override fun onCursorSlide(steps: Int) {}
        override fun onDeleteSlide(words: Int, done: Boolean) {}
        override fun onSlideEnd(cancelled: Boolean) {}
        override fun onDeleteHoldEnd() {}
        override fun onStrip(slot: Int) {}
        override fun onTool(item: String) {}
        override fun onPress(code: Int) {}
        override fun onLayoutChanged() {}
    }
}
