package com.tokalot.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The GIF and sticker page, opened from the emoji page's GIF button or the bar's GIF button. Across the top:
 * back to the letters, tabs for Emoji, GIFs and Stickers, and KLIPY's name (its terms ask for it to be shown).
 * Under them a search bar, then what's showing: what was sent recently and what's trending, or a search's
 * results, in a grid that loads more as it's scrolled. Tap one to send it. It takes the keyboard's height, as
 * the emoji and clipboard pages do.
 */
@SuppressLint("ViewConstructor")
class GifPanel(context: Context, private val listener: Listener, private val images: GifImages) : LinearLayout(context) {

    interface Listener {
        fun onGifPick(item: GifItem)
        fun onGifTab(kind: GifKind)
        fun onGifEmoji()
        /** The search bar was tapped. */
        fun onGifSearch()
        /** The ✕ in the search bar: back to trending. */
        fun onGifClearSearch()
        /** Scrolled near the end: the next page, if there is one. */
        fun onGifMore()
        fun onGifRetry()
        /** "Set up" on the note that GIFs need a KLIPY key. */
        fun onGifSetup()
        fun onGifClose()
        fun onPress(code: Int)
    }

    /** What the page shows under the search bar. */
    sealed class State {
        object NeedsKey : State()
        object Loading : State()
        class Failed(val message: String, val retry: Boolean) : State()
        /** [recent]: sent lately (only without a search). [more]: another page is on its way. */
        class Items(val recent: List<GifItem>, val items: List<GifItem>, val more: Boolean) : State()
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    var theme = KeyboardTheme.light(Accents.DEFAULT)
        set(v) { field = v; build() }

    /** The panel's height: the keyboard's, so opening it doesn't make the screen jump. */
    var panelHeight = 0
        set(v) { if (field != v) { field = v; requestLayout() } }

    var kind = GifKind.GIFS
        private set
    private var query = ""
    private var state: State = State.Loading
    /** The items already in the grid, so a new page adds rows instead of redrawing them all. */
    private var shown = 0

    private val grid = LinearLayout(context).apply { orientation = VERTICAL; setPadding(dp(4f), 0, dp(4f), dp(6f)) }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        addView(grid)
        setOnScrollChangeListener { v, _, y, _, _ ->
            val s = state
            val child = (v as ScrollView).getChildAt(0) ?: return@setOnScrollChangeListener
            if (s is State.Items && s.more && y + v.height >= child.height - dp(240f)) listener.onGifMore()
        }
    }

    init {
        orientation = VERTICAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = maxOf(panelHeight, dp(260f))
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }

    /** Shows [state] for [kind] and [query] (empty: trending). The same kind and query keep the scroll and add new rows. */
    fun show(kind: GifKind, query: String, state: State) {
        val same = kind == this.kind && query == this.query
        val old = this.state
        this.kind = kind
        this.query = query
        this.state = state
        if (same && old is State.Items && state is State.Items && state.recent == old.recent && state.items.size >= shown &&
            state.items.take(shown) == old.items.take(shown)) {
            appendItems(state)
            return
        }
        build()
        scroll.scrollTo(0, 0)
    }

    /** Stops every moving picture and drops them (the page closed). */
    fun clear() {
        images.cancel()
        stopAll(grid)
        grid.removeAllViews()
        shown = 0
    }

    private fun stopAll(v: View) {
        if (v is ImageView) (v.drawable as? Animatable)?.stop()
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) stopAll(v.getChildAt(i))
    }

    private fun build() {
        val t = theme
        clear()
        removeAllViews()
        setBackgroundColor(t.background)

        // Back, the three tabs, and KLIPY's name.
        val header = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = ColorStateList.valueOf(t.text)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            contentDescription = "Back to the keyboard"
            setOnClickListener { listener.onPress(KeyCode.LETTERS); listener.onGifClose() }
        }, LayoutParams(dp(48f), dp(44f)))
        header.addView(tab("Emoji", false) { listener.onGifEmoji() })
        for (k in GifKind.values()) header.addView(tab(k.label, k == kind) { if (k != kind) listener.onGifTab(k) })
        header.addView(View(context), LayoutParams(0, 1, 1f))
        header.addView(label("Powered by KLIPY", 11f, t.hint).apply { setPadding(dp(6f), 0, dp(12f), 0) })
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(44f)))

        // The search bar: tapping it types the search on the letter keys below.
        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(t.key) }
            setPadding(dp(12f), 0, dp(4f), 0)
            contentDescription = "Search ${kind.label}"
            setOnClickListener { listener.onPress(0); listener.onGifSearch() }
        }
        bar.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_kb_search)
            imageTintList = ColorStateList.valueOf(t.hint)
        }, LayoutParams(dp(18f), dp(18f)))
        bar.addView(label(query.ifEmpty { "Search KLIPY ${kind.label.lowercase()}" }, 15f, if (query.isEmpty()) t.hint else t.text).apply {
            setPadding(dp(10f), 0, dp(6f), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (query.isNotEmpty()) bar.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(t.hint)
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            contentDescription = "Clear the search"
            setOnClickListener { listener.onPress(0); listener.onGifClearSearch() }
        }, LayoutParams(dp(36f), dp(36f)))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(36f)).apply { setMargins(dp(8f), dp(2f), dp(8f), dp(6f)) })

        when (val s = state) {
            is State.NeedsKey -> grid.addView(note(
                "GIFs and stickers come from KLIPY, which is free. Paste a KLIPY key in Tokalot › Settings › Keyboard to turn them on.",
                "Set up") { listener.onGifSetup() })
            is State.Loading -> grid.addView(note("Loading…", null) {})
            is State.Failed -> grid.addView(note(s.message, if (s.retry) "Try again" else null) { listener.onGifRetry() })
            is State.Items -> {
                if (s.recent.isNotEmpty()) {
                    grid.addView(heading("Recently sent"))
                    addRows(s.recent)
                    grid.addView(heading(if (query.isEmpty()) "Trending" else "Results"))
                }
                shown = 0
                appendItems(s)
            }
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** Adds the rows for items not in the grid yet, and the line at the end. */
    private fun appendItems(s: State.Items) {
        // The old end line ("Loading more…" or "That's all") goes; a fresh one follows the new rows.
        val last = grid.getChildAt(grid.childCount - 1)
        if (last?.tag == END_TAG) grid.removeView(last)
        if (s.items.isEmpty() && s.recent.isEmpty()) {
            grid.addView(note(if (query.isEmpty()) "Nothing trending right now." else "No ${kind.label.lowercase()} found for \"$query\".", null) {}.apply { tag = END_TAG })
            shown = 0
            return
        }
        addRows(s.items.drop(shown))
        shown = s.items.size
        if (s.more) grid.addView(label("Loading more…", 13f, theme.hint).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, dp(10f))
            tag = END_TAG
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** GIFs two to a row (three on a wide screen), stickers four (or five), each tile the same height. */
    private fun addRows(items: List<GifItem>) {
        val wide = resources.displayMetrics.widthPixels / density > 600
        val cols = if (kind == GifKind.STICKERS) (if (wide) 6 else 4) else (if (wide) 3 else 2)
        val tileH = if (kind == GifKind.STICKERS) dp(84f) else dp(112f)
        val tileW = (resources.displayMetrics.widthPixels - dp(8f)) / cols
        for (row in items.chunked(cols)) {
            val r = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (i in 0 until cols) {
                val item = row.getOrNull(i)
                val lp = LayoutParams(0, tileH, 1f).apply { setMargins(dp(2f), dp(2f), dp(2f), dp(2f)) }
                r.addView(if (item != null) tile(item, tileW) else View(context), lp)
            }
            grid.addView(r, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun tile(item: GifItem, widthPx: Int): View {
        val t = theme
        val sticker = item.kind == GifKind.STICKERS
        val box = FrameLayout(context).apply {
            // Stickers sit on the page's own colour (they're see-through); GIFs get a key-coloured box while they load.
            if (!sticker) background = GradientDrawable().apply { cornerRadius = dp(8f).toFloat(); setColor(if (t.borderless) t.keyPressed else t.key) }
            contentDescription = item.title.ifEmpty { if (sticker) "Sticker" else "GIF" }
            setOnClickListener { listener.onPress(0); listener.onGifPick(item) }
        }
        val img = ImageView(context).apply {
            scaleType = if (sticker) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, dp(8f).toFloat())
            }
        }
        box.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val file = Klipy.preview(item, animatedWebp = android.os.Build.VERSION.SDK_INT >= 28)
        if (file != null) {
            img.tag = file.url
            images.load(file.url, widthPx) { d -> if (img.tag == file.url && d != null) img.setImageDrawable(d) }
        }
        return box
    }

    private fun tab(text: String, on: Boolean, onClick: () -> Unit) = label(text, 14f, if (on) theme.accentText else theme.text, bold = on).apply {
        setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
        if (on) contentDescription = "$text, selected"
        setOnClickListener { listener.onPress(0); onClick() }
    }

    private fun heading(s: String) = label(s, 13f, theme.hint, bold = true).apply { setPadding(dp(6f), dp(6f), dp(6f), dp(4f)) }

    private fun note(message: String, action: String?, onAction: () -> Unit): View {
        val box = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24f), dp(28f), dp(24f), dp(12f)) }
        box.addView(label(message, 14f, theme.hint).apply { gravity = Gravity.CENTER })
        if (action != null) box.addView(label(action, 15f, theme.accentText, bold = true).apply {
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            setOnClickListener { listener.onPress(0); onAction() }
        })
        return box
    }

    private fun label(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private companion object {
        const val END_TAG = "end"
    }
}
