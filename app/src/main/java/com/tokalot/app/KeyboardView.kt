package com.tokalot.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The keyboard on screen: the bar along the top (the menu button, then the user's toolbar, or three
 * suggestions with the mic beside them while there's something to suggest) and the keys below it, drawn straight onto a canvas. It reports what the finger did to
 * [listener] and keeps no typing state of its own: [TokalotKeyboard] decides what each touch means for
 * the text.
 *
 * Touches: a tap types on release (so a long press or a swipe can still become something else); a long
 * press opens the key's extra characters; a finger dragged across letters is swipe typing; dragged along
 * the space bar it moves the cursor; dragged left from delete it selects whole words to delete; delete
 * held down repeats.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        /** A key was tapped; ([x], [y]) is where, in the page's pixels, for autocorrect's touch model. */
        fun onKey(code: Int, x: Float, y: Float)
        /** Text from a long-press menu. */
        fun onText(text: String)
        /** A long press on a key without a menu (space, comma). True if it did something. */
        fun onLongPress(code: Int): Boolean
        fun onGlideStart(x: Float, y: Float)
        fun onGlideMove(x: Float, y: Float)
        fun onGlideEnd()
        /** Space bar slide: move the cursor [steps] more characters (negative: left). */
        fun onCursorSlide(steps: Int)
        /**
         * Delete slide: select [words] words back from the cursor, or the whole text box for [DELETE_ALL];
         * [done]: the finger lifted, so delete them.
         */
        fun onDeleteSlide(words: Int, done: Boolean)
        /**
         * A cursor slide ended ([cancelled] false), or either slide was abandoned (the finger strayed off
         * the row, or the touch was taken away): the cursor and selection go back to where they were.
         */
        fun onSlideEnd(cancelled: Boolean)
        /** The finger came off a backspace that was held down and repeating: the bar can catch up now. */
        fun onDeleteHoldEnd()
        /** The bar: a suggestion's slot (0-2), [SLOT_MENU], [SLOT_MESSAGE] or [SLOT_CANCEL]. */
        fun onStrip(slot: Int)
        /** A suggestion on the bar was held. */
        fun onStripLong(slot: Int) {}
        /** A toolbar button on the bar (one of [KeyboardToolbar]'s). */
        fun onTool(item: String)
        /** A key went down: for the click and buzz. */
        fun onPress(code: Int)
        /** The keys moved (new page or size): key centres for autocorrect and swipe changed. */
        fun onLayoutChanged()
        /** A button beside the one-handed keys: the side to go to, or off for full width. */
        fun onHand(hand: Hand) {}
    }

    companion object {
        const val SLOT_MENU = -1
        const val SLOT_MESSAGE = -3
        const val SLOT_CANCEL = -4
        private const val TOOL = -10
        /** A chip that pastes a picture: drawn as just its [chipThumb], always the same width. */
        const val IMAGE_CHIP = "\u0001image"
        /** A backspace slide that reached the keyboard's left edge: everything in the text box. */
        const val DELETE_ALL = Int.MAX_VALUE
        private const val LONG_PRESS_MS = 380L
        private const val STRIP_LONG_MS = 500L
        private const val REPEAT_START_MS = 400L
        /** A slide along space or from backspace only starts this long after the touch, so a quick tap stays a tap. */
        private const val SLIDE_DELAY_MS = 200L
        /** How far above backspace, in rows, the finger goes before a slide up picks everything. */
        private const val DELETE_UP = 0.6f
    }

    // ------------------------------------------------------------------ what's shown

    var page: KeyboardPage = Layouts.letters(numberRow = false, symbolHints = true)
        set(v) { field = v; requestLayout(); invalidate() }

    enum class Shift { OFF, ON, LOCKED }
    var shift = Shift.OFF
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The enter key's look: 0 enter, 1 search, 2 send, 3 next, 4 done, 5 go. */
    var enterKind = 0
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The three suggestions and which one space would put in (drawn bold), or -1. */
    var suggestions: List<String> = emptyList()
        set(v) { field = v; invalidate() }
    var boldSlot = -1
        set(v) { field = v; invalidate() }
    /** The first suggestion is an offer to tap ("Save …", "Learned … · undo"), not a word: wider, in the accent colour. */
    var offer = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** A message in place of the suggestions ("Listening…"), with a cancel button when [cancelable]. */
    var message: String? = null
        set(v) { field = v; invalidate() }
    var cancelable = false
        set(v) { field = v; invalidate() }
    /** The suggestions are things to paste (copied, a texted code, a new screenshot), drawn as chips. */
    var chips = false
        set(v) { field = v; invalidate() }
    /** The picture an [IMAGE_CHIP] shows. */
    var chipThumb: android.graphics.Bitmap? = null
        set(v) { field = v; invalidate() }
    /** What an [IMAGE_CHIP] is ("Screenshot", or "Image" for a copied picture); no longer drawn, only the picture shows. */
    var chipImageLabel = "Screenshot"
        set(v) { field = v; invalidate() }
    /** The toolbar's buttons in the user's order (see [KeyboardToolbar]). */
    var toolbar: List<String> = KeyboardToolbar.DEFAULT
        set(v) { if (field != v) { field = v; invalidate() } }

    /**
     * The mic is Tokalot's logo, five bars. Recording, it lights up and the bars follow the voice ([level],
     * 0-1) as the floating button's do; while the words are worked on ([working]) they ripple.
     */
    var recording = false
        set(v) { field = v; micFrom = System.nanoTime(); invalidate() }
    var working = false
        set(v) { field = v; micFrom = System.nanoTime(); invalidate() }
    var level = 0f
        set(v) { field = v; if (recording) invalidate() }
    var swipeTrail = true
    var keyPopups = true

    var theme = KeyboardTheme.light(Accents.DEFAULT)
        set(v) { field = v; shades.clear(); invalidate() }

    // ------------------------------------------------------------------ sizes

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private fun pt(v: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_PT, v, resources.displayMetrics)
    private fun mm(v: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_MM, v, resources.displayMetrics)

    // Slide distances in physical units, so they feel the same on every screen: how far the finger must go
    // before a slide starts, how far per character, how far for the first, second and each further word,
    // and how far above or below the key it may stray before the slide is abandoned.
    private val slideStart by lazy { pt(8f) }
    private val cursorStep by lazy { pt(8f) }
    private val deleteFirst by lazy { pt(23f) }
    private val deleteSecond by lazy { pt(41f) }
    private val deleteStep by lazy { pt(16f) }
    private val slideSlack by lazy { mm(4f) }
    val stripHeight get() = dp(48f)
    /** Space between keys across, and between rows: as on Gboard, rows sit further apart than keys do. */
    private val gap get() = dp(5f)
    private val rowGap get() = dp(9f)
    private val sidePad get() = dp(3f)
    /** The left edge of the part of the keyboard the keys are in (0 unless they're against the right side). */
    private var keysLeft = 0f
    private val landscape get() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    /** The keys' top edge in this view. */
    val keysTop get() = stripHeight
    private val rowHeight: Float
        get() {
            // 49 dp a row as on Gboard (54 before 1.67, which felt a little tall); Settings' keyboard height scales it.
            val base = if (landscape) 37f else 49f
            // The number pad's keys are a little taller; the number row's are shorter (see Layouts.NUMBER_ROW).
            return dp(heightScale * if (page.kind == PageKind.NUMBERS || page.kind == PageKind.PHONE) base * 1.1f else base)
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (stripHeight + page.heightFor(rowHeight) + dp(6f)).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = relayout()

    fun relayout() {
        if (width == 0) return
        val (left, room) = handNow.place(width.toFloat())
        keysLeft = left
        page.layout(room - 2 * sidePad, rowHeight, gap, rowGap)
        listener.onLayoutChanged()
    }

    /** Converts a page position to this view's coordinates. */
    private fun pageX(x: Float) = x + keysLeft + sidePad
    private fun pageY(y: Float) = y + keysTop + dp(3f)
    private fun toPageX(x: Float) = x - keysLeft - sidePad
    private fun toPageY(y: Float) = y - keysTop - dp(3f)

    // ------------------------------------------------------------------ drawing

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val icons = HashMap<Int, Drawable>()

    private fun icon(res: Int): Drawable = icons.getOrPut(res) { context.getDrawable(res)!!.mutate() }

    override fun onDraw(canvas: Canvas) {
        val t = theme
        if (t.depth) {
            // A faint light from above: the background is a touch lighter at the top.
            fill.color = 0xFF000000.toInt() // opaque, so the shade is drawn at full strength
            fill.shader = shade(t.background, height.toFloat(), lift = if (t.dark) 0.035f else 0.30f, sink = 0f)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
            fill.shader = null
        } else if (t.backgroundStops != null) {
            fill.shader = across(t.backgroundStops)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
            fill.shader = null
        } else canvas.drawColor(t.background)
        drawStrip(canvas)
        drawRail(canvas)
        val corner = dp(6f)
        for (k in page.keys) {
            // ?123 / ABC and the action key are pills, as on Gboard.
            val radius = if (k.code == KeyCode.ENTER || k.code == KeyCode.SYMBOLS || k.code == KeyCode.LETTERS) k.h / 2 else corner
            val pressed = pointers.values.any { it.key === k && !it.gliding }
            if (t.borderless && !pressed && k.code != KeyCode.ENTER) {
                drawLabel(canvas, k, t.text)
                continue
            }
            val bg = when {
                k.code == KeyCode.ENTER -> t.accent
                k.code == KeyCode.SYMBOLS || k.code == KeyCode.LETTERS -> if (pressed) t.keyPressed else t.switchKey
                k.isFunction -> if (pressed) t.keyPressed else t.functionKey
                else -> if (pressed) t.keyPressed else t.key
            }
            rect.set(pageX(k.x) + ox(k), pageY(k.y) + oy(k), pageX(k.x + k.w) + ox(k), pageY(k.y + k.h) + oy(k))
            if (t.depth) drawRaised(canvas, rect, radius, bg, pressed)
            else {
                // Flat keys, no shadow (as Gboard).
                fill.color = bg
                canvas.drawRoundRect(rect, radius, radius, fill)
            }
            drawLabel(canvas, k, if (k.code == KeyCode.ENTER) t.onAccent else t.text)
        }
        drawTrail(canvas)
        drawPreview(canvas)
        drawMenu(canvas)
    }

    /** Gradient looks: [colors] left to right across the keyboard, made once per width. */
    private var acrossFor: IntArray? = null
    private var acrossW = 0
    private var acrossShader: android.graphics.Shader? = null
    private fun across(colors: IntArray): android.graphics.Shader {
        if (acrossFor !== colors || acrossW != width || acrossShader == null) {
            acrossShader = android.graphics.LinearGradient(0f, 0f, width.toFloat().coerceAtLeast(1f), 0f, colors, null, android.graphics.Shader.TileMode.CLAMP)
            acrossFor = colors; acrossW = width
        }
        return acrossShader!!
    }
    private var lettersFor: IntArray? = null
    private var lettersW = 0
    private var lettersShader: android.graphics.Shader? = null
    private fun lettersAcross(colors: IntArray): android.graphics.Shader {
        if (lettersFor !== colors || lettersW != width || lettersShader == null) {
            lettersShader = android.graphics.LinearGradient(0f, 0f, width.toFloat().coerceAtLeast(1f), 0f, colors, null, android.graphics.Shader.TileMode.CLAMP)
            lettersFor = colors; lettersW = width
        }
        return lettersShader!!
    }

    /** Top-to-bottom shades, one per colour and height, so a frame makes no new ones. */
    private val shades = HashMap<Long, android.graphics.Shader>()

    /**
     * [c] a little lighter at the top ([lift]: how far toward white) and a little darker at the bottom ([sink]:
     * how far toward black), over [h] pixels from y = 0.
     */
    private fun shade(c: Int, h: Float, lift: Float, sink: Float): android.graphics.Shader =
        shades.getOrPut((c.toLong() shl 32) or ((h.toInt().toLong() and 0x7FFFFFFFL) shl 1) or (if (sink == 0f) 1L else 0L)) {
            android.graphics.LinearGradient(0f, 0f, 0f, h,
                KeyboardTheme.mix(0xFFFFFFFF.toInt(), c, lift), KeyboardTheme.mix(0xFF000000.toInt(), c, sink),
                android.graphics.Shader.TileMode.CLAMP)
        }

    /**
     * A softly raised key: a soft shadow under it, a thin light edge along the top, and a gentle shade from
     * top to bottom. Pressed, it sits flat and a hair lower, as if pushed in.
     */
    private fun drawRaised(canvas: Canvas, r: RectF, radius: Float, color: Int, pressed: Boolean) {
        val t = theme
        if (pressed) {
            fill.color = color
            canvas.drawRoundRect(r.left, r.top + dp(1f), r.right, r.bottom + dp(1f), radius, radius, fill)
            return
        }
        // Two layers of shadow: a faint wide one and a tighter one, so the edge is soft instead of a hard line.
        fill.color = (t.shadow and 0x00FFFFFF) or (((t.shadow ushr 24) / 2) shl 24)
        canvas.drawRoundRect(r.left - dp(0.5f), r.top + dp(0.5f), r.right + dp(0.5f), r.bottom + dp(2f), radius + dp(0.5f), radius + dp(0.5f), fill)
        fill.color = t.shadow
        canvas.drawRoundRect(r.left, r.top + dp(1f), r.right, r.bottom + dp(1.2f), radius, radius, fill)
        // The light top edge: the key's top, lighter, showing as a hairline above the key's face.
        fill.color = KeyboardTheme.mix(0xFFFFFFFF.toInt(), color, if (t.dark) 0.16f else 0.6f)
        canvas.drawRoundRect(r, radius, radius, fill)
        // The face, shaded top to bottom.
        val h = r.height() - dp(0.8f)
        canvas.save()
        canvas.translate(r.left, r.top + dp(0.8f))
        fill.shader = shade(color, h, lift = if (t.dark) 0.06f else 0.12f, sink = if (t.dark) 0.10f else 0.045f)
        canvas.drawRoundRect(0f, 0f, r.width(), h, radius, radius, fill)
        fill.shader = null
        canvas.restore()
    }

    private fun drawLabel(canvas: Canvas, k: Key, color: Int) {
        val cx = pageX(k.cx) + ox(k)
        val cy = pageY(k.cy) + oy(k)
        val iconRes = when (k.code) {
            KeyCode.SHIFT -> when (shift) { Shift.OFF -> R.drawable.ic_kb_shift; Shift.ON -> R.drawable.ic_kb_shift_on; Shift.LOCKED -> R.drawable.ic_kb_caps }
            KeyCode.DELETE -> R.drawable.ic_kb_delete
            KeyCode.EMOJI -> R.drawable.ic_kb_emoji
            KeyCode.ENTER -> when (enterKind) { 1 -> R.drawable.ic_kb_search; 2 -> R.drawable.ic_kb_send; 3, 5 -> R.drawable.ic_kb_next; 4 -> R.drawable.ic_kb_done; else -> R.drawable.ic_kb_enter }
            else -> 0
        }
        if (iconRes != 0) {
            val s = (dp(24f)).toInt() / 2
            val d = icon(iconRes)
            d.setTint(color)
            d.setBounds((cx - s).toInt(), (cy - s).toInt(), (cx + s).toInt(), (cy + s).toInt())
            d.draw(canvas)
            return
        }
        if (k.code == KeyCode.SPACE) return
        var label = k.label
        if (k.isLetter && shift != Shift.OFF) label = label.uppercase()
        val big = k.isLetter || label.length == 1 && (page.kind != PageKind.LETTERS || label[0].isDigit()) || k.width > 2f && label.length == 1
        text.color = color
        text.typeface = Typeface.DEFAULT
        // Gboard's sizes: big letters and digits, a plain smaller "?123".
        text.textSize = when {
            k.isFunction -> dp(16f)
            big -> dp(if (page.kind == PageKind.NUMBERS || page.kind == PageKind.PHONE) 26f else 25f)
            else -> dp(22f)
        }
        // Gradient looks: the letters take the colours across the keyboard.
        val stops = theme.textStops
        if (stops != null && color == theme.text) text.shader = lettersAcross(stops)
        canvas.drawText(label, cx, cy - (text.descent() + text.ascent()) / 2, text)
        text.shader = null
        val hint = k.hint
        if (hint != null && symbolHints) {
            text.color = theme.hint
            text.typeface = Typeface.DEFAULT
            text.textSize = dp(10f)
            canvas.drawText(hint, pageX(k.x + k.w) + ox(k) - dp(6f), pageY(k.y) + oy(k) + dp(11f), text)
        }
    }

    var symbolHints = true

    /** Draw each letter where its calibrated touch spot is (see [KeyboardPage.calibration]), not in its plain place. */
    var showCalibration = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private fun ox(k: Key) = if (showCalibration) (page.calibration[k.code.toChar()]?.get(0) ?: 0f) * page.unit else 0f
    private fun oy(k: Key) = if (showCalibration) (page.calibration[k.code.toChar()]?.get(1) ?: 0f) * page.rowHeight else 0f

    /** The keys' height against the usual (Settings' keyboard height, 0.8-1.3). */
    /** True while a word is being typed (space is then the likely next key, see [KeyboardPage.keyAt]). */
    var wordInProgress: () -> Boolean = { false }
    /** True right after a space typed on the space bar (or put in by the keyboard): a letter comes next, never a space. */
    var afterSpace: () -> Boolean = { false }
    private fun spaceReach() = if (wordInProgress()) Layouts.SPACE_REACH else if (afterSpace()) 0f else Layouts.SPACE_REACH_IDLE
    /**
     * Whether this letter, touched low enough to be in the space bar's reach, is what was meant after all: it
     * carries the word being typed on into a common word, and the word so far isn't one ("sou" + n is "sounds").
     */
    var letterMeant: (Char) -> Boolean = { false }

    /** The key for a touch down: the space bar's reach over c v b n, unless the letter there is clearly the one meant. */
    private fun keyDown(x: Float, y: Float): Key? {
        val key = page.keyAt(x, y, spaceReach())
        if (key?.code != KeyCode.SPACE) return key
        val under = page.keyAt(x, y)
        reachedOver = null
        if (under == null || under === key || !under.isLetter) return key
        if (letterMeant(under.code.toChar())) return under
        reachedOver = under.code.toChar()
        return key
    }

    /**
     * The letter the last touch down was on when the space bar's reach took it for a space, or null. What comes
     * next can still show the letter was meant (see [TokalotKeyboard]), so the keyboard remembers it.
     */
    var reachedOver: Char? = null

    /** One-handed mode: which side the keys sit on (upright only; on its side the phone takes two hands). */
    var hand = Hand.OFF
        set(v) { if (field != v) { field = v; reset(); relayout(); invalidate() } }
    /** [hand], or off while the phone is on its side. */
    val handNow get() = if (landscape) Hand.OFF else hand

    var heightScale = 1f
        set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }

    // ---- the suggestion bar

    /** A part of the bar: [kind] is a SLOT_ constant, a suggestion's index, or [TOOL] with its [item]. */
    private class Part(val left: Float, val right: Float, val kind: Int, val item: String? = null)

    /**
     * The bar's parts, left to right. The menu (cancel while something runs) always comes first. With nothing
     * to suggest or say, the toolbar's buttons share the rest; otherwise the suggestions (or the message) take
     * the middle and the mic stays on its side.
     */
    private fun stripParts(): List<Part> {
        val side = stripHeight * 1.15f
        val w = width.toFloat()
        val out = ArrayList<Part>()
        out += Part(0f, side, if (cancelable) SLOT_CANCEL else SLOT_MENU)
        if (message == null && suggestions.isEmpty()) {
            // As on Gboard: the menu and the buttons spread evenly across the bar, the first and last near the edges.
            val n = toolbar.size + 1
            val each = (w - side) / (n - 1).coerceAtLeast(1)
            out.clear()
            out += Part(0f, side, if (cancelable) SLOT_CANCEL else SLOT_MENU)
            toolbar.forEachIndexed { i, item ->
                val c = side / 2 + (i + 1) * (w - side) / (n - 1)
                out += Part(c - each / 2, minOf(w, c + each / 2), TOOL, item)
            }
            return out
        }
        val micLeft = KeyboardToolbar.micOnLeft(toolbar)
        var from = if (micLeft) 2 * side else side
        val to = if (micLeft) w else w - side
        if (micLeft) out += Part(side, 2 * side, TOOL, KeyboardToolbar.MIC)
        // The clipboard stays one tap away while suggestions fill the bar (if it's on the toolbar at all).
        if (message == null && KeyboardToolbar.CLIPBOARD in toolbar) {
            val clip = stripHeight
            out += Part(from, from + clip, TOOL, KeyboardToolbar.CLIPBOARD)
            from += clip
        }
        when {
            message != null -> out += Part(from, to, SLOT_MESSAGE)
            chips -> {
                // A picture's chip is always the same width; copied things and codes share the rest.
                val fixed = minOf(dp(72f), (to - from) / 2)
                val pictures = suggestions.count { it == IMAGE_CHIP }
                val others = suggestions.size - pictures
                val each = if (others > 0) (to - from - pictures * fixed) / others else 0f
                // Only pictures: they sit in the middle of the bar instead of hugging its left side.
                var x = if (others == 0) (w / 2 - pictures * fixed / 2).coerceIn(from, maxOf(from, to - pictures * fixed)) else from
                suggestions.forEachIndexed { i, s ->
                    val w = if (s == IMAGE_CHIP) fixed else each
                    out += Part(x, x + w, i)
                    x += w
                }
            }
            else -> {
                // An offer needs room for its words: it takes half the bar, the two suggestions a quarter each.
                val first = if (offer) (to - from) / 2 else (to - from) / 3
                val each = (to - from - first) / 2
                out += Part(from, from + first, 0)
                for (i in 1 until 3) out += Part(from + first + (i - 1) * each, from + first + i * each, i)
            }
        }
        if (!micLeft) out += Part(w - side, w, TOOL, KeyboardToolbar.MIC)
        return out
    }

    private fun toolIcon(item: String) = when (item) {
        KeyboardToolbar.FIX -> R.drawable.ic_kb_sparkle
        KeyboardToolbar.CLIPBOARD -> R.drawable.ic_kb_clipboard
        KeyboardToolbar.EMOJI -> R.drawable.ic_kb_emoji
        KeyboardToolbar.GIF -> R.drawable.ic_kb_gif
        KeyboardToolbar.THEME -> R.drawable.ic_kb_theme
        KeyboardToolbar.NUMBERS -> R.drawable.ic_kb_numbers
        KeyboardToolbar.ONE_HAND -> R.drawable.ic_kb_one_hand
        KeyboardToolbar.SETTINGS -> R.drawable.ic_kb_settings
        KeyboardToolbar.FLOAT -> R.drawable.ic_float
        else -> 0
    }

    private fun drawStrip(canvas: Canvas) {
        val t = theme
        val cy = stripHeight / 2
        val baseline = { cy - (text.descent() + text.ascent()) / 2 }
        for (p in stripParts()) {
            val mid = (p.left + p.right) / 2
            when (p.kind) {
                SLOT_MENU -> drawIcon(canvas, R.drawable.ic_kb_grid, mid, cy, dp(19f), t.hint)
                SLOT_CANCEL -> drawIcon(canvas, R.drawable.ic_close, mid, cy, dp(22f), t.text)
                SLOT_MESSAGE -> {
                    // While recording just a quiet word: the moving mic says the rest.
                    text.color = if (recording) t.hint else t.text
                    text.typeface = Typeface.DEFAULT
                    text.textSize = dp(if (recording) 13f else 15f)
                    canvas.drawText(ellipsize(message ?: "", p.right - p.left - dp(16f)), mid, baseline(), text)
                }
                TOOL -> when (p.item) {
                    KeyboardToolbar.MIC -> drawMic(canvas, mid, cy)
                    KeyboardToolbar.FIX -> drawIcon(canvas, R.drawable.ic_kb_sparkle, mid, cy, dp(22f), t.accentText)
                    else -> drawIcon(canvas, toolIcon(p.item ?: ""), mid, cy, dp(21f), t.text)
                }
                else -> {
                    val i = p.kind
                    val word = suggestions.getOrNull(i) ?: continue
                    text.color = t.text
                    text.textSize = dp(if (chips) 14f else 16f)
                    text.typeface = if (i == boldSlot) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    if (chips) {
                        // A copied thing: a pill with the clipboard mark, tap to paste.
                        rect.set(p.left + dp(3f), cy - dp(15f), p.right - dp(3f), cy + dp(15f))
                        fill.color = if (t.borderless) t.keyPressed else t.key
                        canvas.drawRoundRect(rect, dp(15f), dp(15f), fill)
                        if (word == IMAGE_CHIP) {
                            drawPictureChip(canvas, rect, cy, baseline())
                            continue
                        }
                        drawIcon(canvas, R.drawable.ic_kb_clipboard, rect.left + dp(14f), cy, dp(14f), t.accentText)
                        val room = rect.width() - dp(32f)
                        canvas.drawText(ellipsize(word.replace('\n', ' '), room), rect.left + dp(26f) + room / 2, baseline(), text)
                        continue
                    }
                    if (offer && i == 0) { text.color = t.accentText; text.textSize = dp(14f); text.typeface = Typeface.DEFAULT }
                    canvas.drawText(ellipsize(word, p.right - p.left - dp(8f)), mid, baseline(), text)
                    if (i > 0 && suggestions.getOrNull(i - 1) != null) {
                        fill.color = t.divider
                        canvas.drawRect(p.left - dp(0.5f), cy - dp(10f), p.left + dp(0.5f), cy + dp(10f), fill)
                    }
                }
            }
        }
    }

    // ---- the mic: Tokalot's five bars, as on the app icon and the floating button

    private val barBase = floatArrayOf(16f, 36f, 22f, 44f, 16f)
    private val barGain = floatArrayOf(0.55f, 0.85f, 0.7f, 1f, 0.5f)
    private val barNow = barBase.copyOf()
    private var micFrom = System.nanoTime()
    private var micLevel = 0f

    private fun drawMic(canvas: Canvas, cx: Float, cy: Float) {
        val t = theme
        val active = recording || working
        val size = dp(34f)
        rect.set(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2)
        // The floating button's graphite square while it works; quiet the rest of the time.
        if (active) {
            fill.color = 0xFF2C2C2E.toInt()
            canvas.drawRoundRect(rect, dp(10f), dp(10f), fill)
        } else {
            // Idle, it sits in a round button the colour of a key, as Gboard's mic does.
            fill.color = if (t.borderless) t.keyPressed else t.key
            canvas.drawCircle(cx, cy, dp(19f), fill)
        }
        val time = (System.nanoTime() - micFrom) / 1e9f
        if (recording) {
            val raw = kotlin.math.sqrt((level * 6f).coerceIn(0f, 1f))
            micLevel += (raw - micLevel) * 0.4f
        }
        val unit = size / 108f * 1.55f // the icon's 108-unit grid, its bars larger here to match the bar's other buttons
        var moving = false
        for (i in 0 until 5) {
            val target = when {
                recording -> 10f + micLevel * 52f * barGain[i] + 3f * kotlin.math.sin(time * 9f + i * 1.7f)
                working -> 12f + 34f * (0.5f + 0.5f * kotlin.math.sin((time * 1.6f - i * 0.18f) * 2f * Math.PI.toFloat()))
                else -> barBase[i]
            }
            barNow[i] += (target - barNow[i]) * 0.3f
            if (abs(target - barNow[i]) > 0.3f) moving = true
            val bh = barNow[i].coerceIn(6f, 64f) * unit
            val bx = cx + (i - 2) * 11f * unit
            fill.color = when {
                recording -> t.accent
                working -> 0xFFFFFFFF.toInt()
                i == 3 -> t.accent
                else -> t.text
            }
            canvas.drawRoundRect(bx - 3f * unit, cy - bh / 2, bx + 3f * unit, cy + bh / 2, 3f * unit, 3f * unit, fill)
        }
        if (active || moving) postInvalidateOnAnimation()
    }

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val thumbPath = android.graphics.Path()

    /**
     * A picture to paste: a tiny copy of it, whole (shrunk to fit a small square, keeping its shape, so a
     * screenshot is a narrow upright sliver), and "Screenshot" or "Image" beside it, centred in the chip.
     */
    private fun drawPictureChip(canvas: Canvas, chip: RectF, cy: Float, baseline: Float) {
        val t = theme
        // Just the picture, no word beside it: a square thumbnail says what it is.
        val box = dp(26f)
        val left = chip.centerX() - box / 2
        val thumb = chipThumb
        val dst = RectF()
        if (thumb != null && thumb.width > 0 && thumb.height > 0) {
            // A square cut from the middle of the picture, filling the box.
            val side = minOf(thumb.width, thumb.height)
            val src = android.graphics.Rect((thumb.width - side) / 2, (thumb.height - side) / 2,
                (thumb.width + side) / 2, (thumb.height + side) / 2)
            dst.set(left, cy - box / 2, left + box, cy + box / 2)
            canvas.save()
            thumbPath.reset()
            thumbPath.addRoundRect(dst, dp(5f), dp(5f), android.graphics.Path.Direction.CW)
            canvas.clipPath(thumbPath)
            canvas.drawBitmap(thumb, src, dst, bitmapPaint)
            canvas.restore()
        } else {
            // No preview yet (still being read): a small picture-shaped frame in its place.
            dst.set(left, cy - box / 2, left + box, cy + box / 2)
            fill.color = t.hint
            canvas.drawRoundRect(dst, dp(5f), dp(5f), fill)
        }
    }

    private fun ellipsize(s: String, maxW: Float): String {
        if (text.measureText(s) <= maxW) return s
        var n = s.length
        while (n > 1 && text.measureText(s, 0, n) + text.measureText("…") > maxW) n--
        return s.substring(0, n) + "…"
    }

    private fun drawIcon(canvas: Canvas, res: Int, cx: Float, cy: Float, size: Float, color: Int) {
        val d = icon(res)
        d.setTint(color)
        val s = size / 2
        d.setBounds((cx - s).toInt(), (cy - s).toInt(), (cx + s).toInt(), (cy + s).toInt())
        d.draw(canvas)
    }

    // ---- the key bubble, the long-press menu and the swipe trail

    private fun drawPreview(canvas: Canvas) {
        if (!keyPopups || menu != null) return
        val p = pointers.values.firstOrNull { !it.gliding && !it.sliding && it.key?.let { k -> !k.isFunction && k.code != KeyCode.SPACE } == true } ?: return
        val k = p.key ?: return
        val w = max(k.w * 1.1f, dp(44f))
        val h = k.h * 1.25f
        val cx = pageX(k.cx) + ox(k)
        val top = pageY(k.y) + oy(k) - h - dp(4f)
        rect.set(cx - w / 2, top, cx + w / 2, top + h)
        fill.color = theme.shadow
        canvas.drawRoundRect(rect.left, rect.top + dp(2f), rect.right, rect.bottom + dp(2f), dp(8f), dp(8f), fill)
        fill.color = theme.preview
        canvas.drawRoundRect(rect, dp(8f), dp(8f), fill)
        var label = k.label
        if (k.isLetter && shift != Shift.OFF) label = label.uppercase()
        text.color = theme.text
        text.typeface = Typeface.DEFAULT
        text.textSize = dp(28f)
        canvas.drawText(label, cx, rect.centerY() - (text.descent() + text.ascent()) / 2, text)
    }

    private class Menu(val key: Key, val items: List<String>, val left: Float, val top: Float, val cell: Float, val h: Float) {
        var selected = 0
    }
    private var menu: Menu? = null

    private fun drawMenu(canvas: Canvas) {
        val m = menu ?: return
        rect.set(m.left, m.top, m.left + m.cell * m.items.size, m.top + m.h)
        fill.color = theme.shadow
        canvas.drawRoundRect(rect.left, rect.top + dp(2f), rect.right, rect.bottom + dp(2f), dp(8f), dp(8f), fill)
        fill.color = theme.preview
        canvas.drawRoundRect(rect, dp(8f), dp(8f), fill)
        m.items.forEachIndexed { i, s ->
            val l = m.left + i * m.cell
            if (i == m.selected) {
                fill.color = theme.accent
                canvas.drawRoundRect(l + dp(3f), m.top + dp(3f), l + m.cell - dp(3f), m.top + m.h - dp(3f), dp(6f), dp(6f), fill)
            }
            text.color = if (i == m.selected) theme.onAccent else theme.text
            text.typeface = Typeface.DEFAULT
            text.textSize = dp(22f)
            val label = if (m.key.isLetter && shift != Shift.OFF) s.uppercase() else s
            canvas.drawText(label, l + m.cell / 2, m.top + m.h / 2 - (text.descent() + text.ascent()) / 2, text)
        }
    }

    // ---- one-handed mode's rail: full width above, the other side below

    /** The rail's left and right edges, or null when the keys take the full width. */
    private fun rail(): Pair<Float, Float>? = when (handNow) {
        Hand.OFF -> null
        Hand.LEFT -> handNow.place(width.toFloat()).second to width.toFloat()
        Hand.RIGHT -> 0f to keysLeft
    }

    /** What a touch at ([x], [y]) on the rail asks for, or null off it. Right beside the keys it still means the key. */
    private fun railAt(x: Float, y: Float): Hand? {
        val (l, r) = rail() ?: return null
        val slack = dp(8f)
        val on = if (handNow == Hand.LEFT) x >= l + slack else x < r - slack
        if (!on || y < keysTop) return null
        return if (y < (keysTop + height) / 2) Hand.OFF else handNow.other
    }

    private fun drawRail(canvas: Canvas) {
        val (l, r) = rail() ?: return
        val t = theme
        val cx = (l + r) / 2
        val room = height - keysTop
        for ((target, res, at) in listOf(
            Triple(Hand.OFF, R.drawable.ic_kb_full_width, 0.27f),
            Triple(handNow.other, if (handNow == Hand.LEFT) R.drawable.ic_kb_to_right else R.drawable.ic_kb_to_left, 0.73f),
        )) {
            val cy = keysTop + room * at
            fill.color = if (railDown == target || t.borderless) t.keyPressed else t.functionKey
            canvas.drawCircle(cx, cy, minOf(dp(22f), (r - l) / 2 - dp(4f)), fill)
            drawIcon(canvas, res, cx, cy, dp(22f), t.text)
        }
    }

    /** The rail's button under the finger, until it lifts. */
    private var railDown: Hand? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    private val trailPath = Path()

    private fun drawTrail(canvas: Canvas) {
        if (!swipeTrail) return
        val p = pointers.values.firstOrNull { it.gliding } ?: return
        if (p.trail.size < 4) return
        trailPath.reset()
        trailPath.moveTo(p.trail[0], p.trail[1])
        var i = 2
        while (i + 1 < p.trail.size) { trailPath.lineTo(p.trail[i], p.trail[i + 1]); i += 2 }
        trail.color = theme.accent
        trail.alpha = 200
        trail.strokeWidth = dp(5f)
        canvas.drawPath(trailPath, trail)
    }

    // ------------------------------------------------------------------ touch

    private class Pointer(val id: Int, var key: Key?, val downX: Float, val downY: Float, val downAt: Long) {
        var x = downX; var y = downY
        var longDone = false
        var gliding = false
        var sliding = false   // space bar cursor slide
        var slideSteps = 0
        var deleting = false  // delete key word slide
        var deleteUp = false  // delete key slid up: everything goes
        var deleteWords = 0
        var repeating = false
        var fired = false
        var dead = false      // a slide was abandoned: lifting the finger does nothing
        val trail = ArrayList<Float>()
    }

    private val pointers = LinkedHashMap<Int, Pointer>()
    private val handler = Handler(Looper.getMainLooper())
    private var lastShiftTap = 0L
    /** Swipe typing is allowed now (letters page, a text field that takes suggestions). */
    var glideEnabled = true

    private val longPress = Runnable { onLongPressTimeout() }
    /** Backspace is held down and repeating: the bar stays quiet until the finger comes off. */
    var deleteHeld = false
        private set

    private val repeat = object : Runnable {
        override fun run() {
            val p = pointers.values.firstOrNull { it.key?.code == KeyCode.DELETE && !it.deleting && !it.dead } ?: return
            p.repeating = true
            p.fired = true
            deleteHeld = true
            listener.onKey(KeyCode.DELETE, 0f, 0f)
            // The longer it's held, the faster it goes.
            handler.postDelayed(this, TextSteps.repeatDelay(SystemClock.uptimeMillis() - p.downAt))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val x = e.getX(i); val y = e.getY(i)
                if (y < keysTop) {
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                        stripDown = x
                        handler.removeCallbacks(stripLong)
                        handler.postDelayed(stripLong, STRIP_LONG_MS)
                    }
                    return true
                }
                val side = railAt(x, y)
                if (side != null) {
                    // Only a tap of its own: a hand brushing the rail while typing does nothing.
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) { railDown = side; listener.onPress(KeyCode.SHIFT) }
                    return true
                }
                railDown = null
                // A second finger down: the first one's key is typed now (fast two-thumb typing).
                for (p in pointers.values) if (!p.fired && !p.gliding && !p.sliding && !p.deleting && menu == null) fire(p)
                val key = keyDown(toPageX(x), toPageY(y))
                val p = Pointer(e.getPointerId(i), key, x, y, SystemClock.uptimeMillis())
                pointers[p.id] = p
                if (key != null) {
                    listener.onPress(key.code)
                    handler.removeCallbacks(longPress)
                    handler.postDelayed(longPress, LONG_PRESS_MS)
                    if (key.code == KeyCode.DELETE) handler.postDelayed(repeat, REPEAT_START_MS)
                    // A finger that moved before the slide delay and then stopped still gets its slide.
                    if (key.code == KeyCode.DELETE || key.code == KeyCode.SPACE) handler.postDelayed(slideCheck, SLIDE_DELAY_MS + 1)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (stripDown >= 0f && kotlin.math.abs(e.x - stripDown) > page.unit * 0.5f) handler.removeCallbacks(stripLong)
                for (i in 0 until e.pointerCount) {
                    val p = pointers[e.getPointerId(i)] ?: continue
                    move(p, e.getX(i), e.getY(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                val id = e.getPointerId(i)
                handler.removeCallbacks(stripLong)
                if (pointers.isEmpty() && stripDown >= 0f && e.actionMasked == MotionEvent.ACTION_UP) {
                    stripTap(e.getX(i), e.getY(i))
                    stripDown = -1f
                    return true
                }
                railDown?.let { side ->
                    val lifted = railAt(e.getX(i), e.getY(i))
                    railDown = null
                    if (e.actionMasked == MotionEvent.ACTION_UP && lifted == side) listener.onHand(side)
                    return true
                }
                val p = pointers.remove(id) ?: return true
                up(p)
                if (pointers.isEmpty()) {
                    handler.removeCallbacks(longPress)
                    handler.removeCallbacks(repeat)
                    handler.removeCallbacks(slideCheck)
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                pointers.values.forEach {
                    if (it.gliding) listener.onGlideEnd()
                    if (it.sliding || it.deleting) listener.onSlideEnd(cancelled = true)
                }
                if (deleteHeld) { deleteHeld = false; listener.onDeleteHoldEnd() }
                handler.removeCallbacks(slideCheck)
                pointers.clear()
                menu = null
                railDown = null
                stripDown = -1f
                handler.removeCallbacks(stripLong)
                handler.removeCallbacks(longPress)
                handler.removeCallbacks(repeat)
                invalidate()
            }
        }
        return true
    }

    private var stripDown = -1f

    /** A finger held on a suggestion: the word can be forgotten. The tap that would follow is dropped. */
    private val stripLong = Runnable {
        val x = stripDown
        if (x < 0f || message != null || chips) return@Runnable
        val part = stripParts().firstOrNull { x >= it.left && x < it.right } ?: return@Runnable
        if (part.kind < 0 || suggestions.getOrNull(part.kind) == null) return@Runnable
        stripDown = -1f
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        listener.onStripLong(part.kind)
    }

    private fun stripTap(x: Float, y: Float) {
        if (y > keysTop) return
        val part = stripParts().firstOrNull { x >= it.left && x < it.right } ?: return
        when {
            part.kind == TOOL -> listener.onTool(part.item ?: return)
            part.kind >= 0 && suggestions.getOrNull(part.kind) == null -> {}
            else -> listener.onStrip(part.kind)
        }
    }

    private fun move(p: Pointer, x: Float, y: Float) {
        p.x = x; p.y = y
        val key = p.key ?: return
        val unit = page.unit
        val m = menu
        if (m != null && m.key === key) {
            val i = ((x - m.left) / m.cell).toInt().coerceIn(0, m.items.size - 1)
            if (i != m.selected) { m.selected = i; invalidate() }
            return
        }
        if (p.dead) return
        val dx = x - p.downX
        val dy = y - p.downY
        val ready = SystemClock.uptimeMillis() - p.downAt >= SLIDE_DELAY_MS && abs(dx) >= slideStart && abs(dy) <= abs(dx)
        when {
            p.gliding -> {
                p.trail += x; p.trail += y
                listener.onGlideMove(toPageX(x), toPageY(y))
                invalidate()
            }
            // Slid up off backspace: everything in the text box is picked, and goes when the finger lifts.
            // Coming back down onto the key keeps it all.
            p.deleteUp -> if (y > pageY(key.y)) abandon(p)
            key.code == KeyCode.DELETE && !p.deleting && abs(dy) > abs(dx) &&
                y < pageY(key.y) - (pageY(key.y + key.h) - pageY(key.y)) * DELETE_UP -> {
                p.deleting = true; p.deleteUp = true; p.fired = true
                handler.removeCallbacks(longPress); handler.removeCallbacks(repeat)
                deleteHeld = false
                p.deleteWords = DELETE_ALL
                listener.onDeleteSlide(DELETE_ALL, false)
                invalidate()
            }
            (p.sliding || p.deleting) && strayed(key, y) -> abandon(p)
            p.sliding -> {
                val steps = (dx / cursorStep).toInt()
                if (steps != p.slideSteps) { listener.onCursorSlide(steps - p.slideSteps); p.slideSteps = steps }
            }
            p.deleting -> {
                val words = deleteWords(-dx, x)
                if (words != p.deleteWords) { p.deleteWords = words; listener.onDeleteSlide(words, false) }
            }
            key.code == KeyCode.SPACE && ready && !p.longDone -> {
                p.sliding = true; p.fired = true
                handler.removeCallbacks(longPress)
                p.slideSteps = (dx / cursorStep).toInt()
                listener.onCursorSlide(p.slideSteps)
                invalidate()
            }
            // Only once the finger has left the key, so a wobbly hold on backspace still repeats.
            key.code == KeyCode.DELETE && ready && dx < 0 && x < pageX(key.x) && !p.repeating -> {
                p.deleting = true; p.fired = true
                handler.removeCallbacks(longPress); handler.removeCallbacks(repeat)
                p.deleteWords = deleteWords(-dx, x)
                listener.onDeleteSlide(p.deleteWords, false)
                invalidate()
            }
            glideEnabled && key.isLetter && pointers.size == 1 && !p.longDone && hypot(dx, dy) > unit * 0.55f -> {
                p.gliding = true; p.fired = true
                handler.removeCallbacks(longPress)
                p.trail += p.downX; p.trail += p.downY; p.trail += x; p.trail += y
                listener.onGlideStart(toPageX(p.downX), toPageY(p.downY))
                listener.onGlideMove(toPageX(x), toPageY(y))
                invalidate()
            }
            !p.longDone && !key.isFunction && key.code != KeyCode.SPACE -> {
                // Sliding onto another key before letting go types that key instead (as on Gboard).
                val now = page.keyAt(toPageX(x), toPageY(y))
                if (now != null && now !== key && !now.isFunction && now.code != KeyCode.SPACE) {
                    p.key = now
                    handler.removeCallbacks(longPress)
                    handler.postDelayed(longPress, LONG_PRESS_MS)
                    invalidate()
                }
            }
        }
    }

    /**
     * Words a delete slide of [d] pixels to the left covers: one at 23 pt, two at 41 pt, then one per 16 pt.
     * Reaching the keyboard's left edge (where the finger is at [x]) takes everything in the text box.
     */
    private fun deleteWords(d: Float, x: Float): Int = when {
        x < keysLeft + page.width * 0.1f -> DELETE_ALL
        d < deleteFirst -> 0
        d < deleteSecond -> 1
        else -> 2 + ((d - deleteSecond) / deleteStep).toInt()
    }

    /** The finger went too far above or below the key's row for a slide to still count. */
    private fun strayed(key: Key, y: Float) = y < pageY(key.y) - slideSlack || y > pageY(key.y + key.h) + slideSlack

    private fun abandon(p: Pointer) {
        p.sliding = false; p.deleting = false; p.deleteUp = false
        p.dead = true; p.fired = true
        listener.onSlideEnd(cancelled = true)
        invalidate()
    }

    private val slideCheck = Runnable {
        for (p in pointers.values.toList()) if (!p.fired && (p.key?.code == KeyCode.SPACE || p.key?.code == KeyCode.DELETE)) move(p, p.x, p.y)
    }

    private fun up(p: Pointer) {
        if (p.dead) return
        val m = menu
        when {
            m != null && m.key === p.key -> {
                menu = null
                listener.onText(m.items[m.selected])
            }
            p.gliding -> listener.onGlideEnd()
            p.sliding -> listener.onSlideEnd(cancelled = false)
            p.deleting -> listener.onDeleteSlide(p.deleteWords, true)
            p.repeating -> { deleteHeld = false; listener.onDeleteHoldEnd() }
            !p.fired && !p.longDone -> fire(p)
        }
    }

    /** Types the pointer's key. */
    private fun fire(p: Pointer) {
        if (p.fired) return
        p.fired = true
        val k = p.key ?: return
        if (k.code == KeyCode.SHIFT) {
            val now = SystemClock.uptimeMillis()
            val double = now - lastShiftTap < 300
            lastShiftTap = now
            shift = when {
                double && shift != Shift.LOCKED -> Shift.LOCKED
                shift == Shift.OFF -> Shift.ON
                else -> Shift.OFF
            }
            listener.onKey(KeyCode.SHIFT, 0f, 0f)
            return
        }
        listener.onKey(k.code, toPageX(p.downX).let { if (k.isLetter) toPageX(p.x) else it }, toPageY(p.y))
    }

    private fun onLongPressTimeout() {
        val p = pointers.values.lastOrNull { !it.fired && !it.gliding && !it.sliding && !it.deleting } ?: return
        val k = p.key ?: return
        if (k.code == KeyCode.DELETE) return
        if (k.popup.isEmpty()) {
            if (listener.onLongPress(k.code)) { p.longDone = true; p.fired = true; invalidate() }
            return
        }
        p.longDone = true
        p.fired = true
        val items = k.popup
        val h = k.h * 1.1f
        val wanted = max(k.w, dp(36f))
        val (left, cell) = popupPlacement(pageX(k.cx) + ox(k) - wanted / 2, wanted, items.size, width.toFloat(), dp(2f))
        val top = pageY(k.y) + oy(k) - h - dp(4f)
        menu = Menu(k, items, left, top, cell, h).also { m ->
            // Start on the item nearest the finger.
            m.selected = ((p.x - left) / cell).toInt().coerceIn(0, items.size - 1)
        }
        listener.onPress(KeyCode.SHIFT) // a small tick, like Gboard's
        invalidate()
    }

    /** Forgets every touch (the keyboard was hidden or changed page mid-press). */
    fun reset() {
        pointers.clear(); menu = null; stripDown = -1f; railDown = null
        handler.removeCallbacks(longPress); handler.removeCallbacks(repeat); handler.removeCallbacks(slideCheck)
        invalidate()
    }
}

/**
 * Where a long-press popup of [count] cells goes: its left edge and the width of one cell. It starts at
 * [wantedLeft] and is kept inside the view, [margin] from each side. A popup wider than the view (the
 * period key's 14 symbols on a narrow phone) gets narrower cells so it fits; before, the "keep it inside"
 * range came out empty (its right end left of its left end) and the keyboard crashed. A view that hasn't
 * been measured yet ([viewWidth] 0) keeps its cells and is pinned to the left margin.
 */
internal fun popupPlacement(wantedLeft: Float, cell: Float, count: Int, viewWidth: Float, margin: Float): Pair<Float, Float> {
    val room = viewWidth - 2 * margin
    val c = if (count > 0 && room > 0f && cell * count > room) room / count else cell
    val maxLeft = (viewWidth - c * count - margin).coerceAtLeast(margin)
    return wantedLeft.coerceIn(margin, maxLeft) to c
}

/**
 * The keyboard's colours. [style]: "classic" (grey keys, softly raised), "flat" (the same greys, flat),
 * "tinted" (keys tinted with the accent), "borderless" (no key shapes, only the letters) or "contrast" (pure
 * black or pure white). The accent goes on enter, the mic, the swipe trail and the picked suggestion.
 * [depth]: keys are drawn softly raised (a light top edge, a gentle shade down the key and a soft shadow),
 * and sink flat while pressed.
 */
class KeyboardTheme(
    val background: Int, val key: Int, val functionKey: Int, val keyPressed: Int, val text: Int, val hint: Int,
    val accent: Int, val onAccent: Int, val accentText: Int, val preview: Int, val divider: Int, val shadow: Int,
    val dark: Boolean, val borderless: Boolean = false, val depth: Boolean = false,
    /** The ?123 / ABC key's colour (Material: a stronger tint than the other function keys). */
    val switchKey: Int = functionKey,
    /** Gradient looks: the background's colours left to right, and the letters' (null: plain colours). */
    val backgroundStops: IntArray? = null, val textStops: IntArray? = null,
) {
    companion object {
        const val CLASSIC = "classic"
        const val FLAT = "flat"
        const val TINTED = "tinted"
        const val BORDERLESS = "borderless"
        const val CONTRAST = "contrast"
        /** Tinted the way Pixel phones tint Gboard: a soft wash of the keyboard colour, stronger on shift, ⌫ and ?123. */
        const val MATERIAL = "material"
        /** Ready-made gradients across the keyboard and its letters (the keyboard colour isn't used). */
        const val SUNSET = "sunset"
        const val OCEAN = "ocean"
        const val AURORA = "aurora"
        /** Like the gradients, but one colour: the keyboard colour (by default the phone's Material You colour),
         *  a little lighter and warmer on the left and deeper on the right. */
        const val MATERIAL_GRADIENT = "material_gradient"
        val GRADIENTS = mapOf(
            SUNSET to intArrayOf(0xFFF2A93B.toInt(), 0xFFFF6F91.toInt(), 0xFF9B5DE5.toInt()),
            OCEAN to intArrayOf(0xFF2EC4C4.toInt(), 0xFF4C8DFF.toInt()),
            AURORA to intArrayOf(0xFF34C77B.toInt(), 0xFF2EC4C4.toInt(), 0xFFA77BFF.toInt()),
        )
        val STYLES = listOf(MATERIAL, MATERIAL_GRADIENT, FLAT, CLASSIC, TINTED, SUNSET, OCEAN, AURORA, BORDERLESS, CONTRAST)
        /** For the pickers: each style's name and a line on how it looks. */
        val STYLE_NAMES = listOf(
            MATERIAL to ("Material" to "A soft wash of the keyboard colour, stronger on shift, ⌫ and ?123, as on Pixel phones."),
            MATERIAL_GRADIENT to ("Material gradient" to "Your keyboard colour (the phone's theme colour unless you pick one) as a gradient across the keyboard and its letters."),
            FLAT to ("Flat" to "Grey keys, flat, as on Gboard."),
            CLASSIC to ("Classic" to "Grey keys, softly raised with a light top edge and a gentle shadow."),
            TINTED to ("Tinted" to "Keys and background tinted with the keyboard colour, softly raised."),
            SUNSET to ("Sunset" to "Amber, pink and purple across the keyboard and its letters."),
            OCEAN to ("Ocean" to "Teal into blue across the keyboard and its letters."),
            AURORA to ("Aurora" to "Green, teal and violet across the keyboard and its letters."),
            BORDERLESS to ("Borderless" to "Just the letters, no key shapes."),
            CONTRAST to ("High contrast" to "Pure black or white, easiest to read in sunlight."),
        )

        fun light(accent: Int) = make(dark = false, style = CLASSIC, accent = accent)
        fun dark(accent: Int) = make(dark = true, style = CLASSIC, accent = accent)

        fun make(dark: Boolean, style: String, accent: Int): KeyboardTheme {
            val accentText = darkerFor(accent, light = !dark)
            fun t(bg: Long, key: Long, fn: Long, pressed: Long, text: Long, hint: Long, preview: Long, divider: Long,
                  borderless: Boolean = false, depth: Boolean = false) =
                KeyboardTheme(
                    bg.toInt(), key.toInt(), fn.toInt(), pressed.toInt(), text.toInt(), hint.toInt(),
                    accent, onColor(accent), accentText, preview.toInt(), divider.toInt(),
                    if (dark) 0x40000000 else if (depth) 0x26000000 else 0x22000000, dark, borderless, depth,
                )
            (GRADIENTS[style] ?: if (style == MATERIAL_GRADIENT) oneColourStops(accent) else null)?.let { stops ->
                // The background a soft wash of the colours, keys a see-through layer over it, letters in the colours.
                val base = if (dark) 0xFF17171A.toInt() else 0xFFFFFFFF.toInt()
                val bg = IntArray(stops.size) { mix(stops[it], base, if (dark) 0.22f else 0.30f) }
                val letters = IntArray(stops.size) { if (dark) mix(stops[it], 0xFFFFFFFF.toInt(), 0.85f) else mix(stops[it], 0xFF000000.toInt(), 0.62f) }
                val mid = stops[stops.size / 2]
                return KeyboardTheme(
                    bg[0],
                    if (dark) 0x1FFFFFFF else 0xB3FFFFFF.toInt(),
                    if (dark) 0x14FFFFFF else 0x66FFFFFF,
                    if (dark) 0x3DFFFFFF else 0xFFFFFFFF.toInt(),
                    letters[letters.size / 2], if (dark) 0xFFB0B4BA.toInt() else 0xFF6B6F75.toInt(),
                    mid, onColor(mid), darkerFor(mid, light = !dark),
                    if (dark) 0xFF3A3A40.toInt() else 0xFFFFFFFF.toInt(), if (dark) 0x33FFFFFF else 0x33000000, 0, dark,
                    switchKey = if (dark) 0x29FFFFFF else 0x80FFFFFF.toInt(),
                    backgroundStops = bg, textStops = letters,
                )
            }
            return when (style) {
                MATERIAL -> {
                    val base = if (dark) 0xFF1B1B1F.toInt() else 0xFFFFFFFF.toInt()
                    val keyBase = if (dark) 0xFF2B2B30.toInt() else 0xFFFFFFFF.toInt()
                    KeyboardTheme(
                        mix(accent, base, if (dark) 0.10f else 0.14f),
                        mix(accent, keyBase, if (dark) 0.12f else 0.04f),
                        mix(accent, keyBase, if (dark) 0.30f else 0.26f),
                        mix(accent, keyBase, if (dark) 0.42f else 0.40f),
                        if (dark) 0xFFE8EAED.toInt() else 0xFF202124.toInt(),
                        if (dark) 0xFF9AA0A6.toInt() else 0xFF80868B.toInt(),
                        accent, onColor(accent), accentText,
                        if (dark) 0xFF4A4A50.toInt() else 0xFFFFFFFF.toInt(),
                        mix(accent, base, 0.4f), 0, dark,
                        switchKey = mix(accent, keyBase, if (dark) 0.50f else 0.48f),
                    )
                }
                TINTED -> {
                    val base = if (dark) 0xFF1F1F21.toInt() else 0xFFFFFFFF.toInt()
                    KeyboardTheme(
                        mix(accent, base, if (dark) 0.16f else 0.14f),
                        mix(accent, if (dark) 0xFF3C3C40.toInt() else 0xFFFFFFFF.toInt(), if (dark) 0.10f else 0.03f),
                        mix(accent, base, if (dark) 0.28f else 0.32f),
                        mix(accent, base, 0.45f),
                        if (dark) 0xFFE8EAED.toInt() else 0xFF202124.toInt(),
                        if (dark) 0xFF9AA0A6.toInt() else 0xFF80868B.toInt(),
                        accent, onColor(accent), accentText,
                        if (dark) 0xFF4A4A50.toInt() else 0xFFFFFFFF.toInt(),
                        mix(accent, base, 0.4f),
                        if (dark) 0x40000000 else 0x26000000, dark, depth = true,
                    )
                }
                CONTRAST -> if (dark) t(0xFF000000, 0xFF1A1A1A, 0xFF0D0D0D, 0xFF333333, 0xFFFFFFFF, 0xFFA0A0A0, 0xFF2A2A2A, 0xFF333333)
                    else t(0xFFFFFFFF, 0xFFF1F3F4, 0xFFDADCE0, 0xFFBDC1C6, 0xFF000000, 0xFF5F6368, 0xFFFFFFFF, 0xFFDADCE0)
                BORDERLESS -> if (dark) t(0xFF1F1F21, 0xFF1F1F21, 0xFF1F1F21, 0xFF3C3C40, 0xFFE8EAED, 0xFF9AA0A6, 0xFF4A4A50, 0xFF4A4A50, borderless = true)
                    else t(0xFFF1F3F4, 0xFFF1F3F4, 0xFFF1F3F4, 0xFFD5D8DC, 0xFF202124, 0xFF80868B, 0xFFFFFFFF, 0xFFC4C7CC, borderless = true)
                else -> {
                    val depth = style != FLAT
                    if (dark) t(0xFF1F1F21, 0xFF3C3C40, 0xFF2C2C30, 0xFF55555B, 0xFFE8EAED, 0xFF9AA0A6, 0xFF4A4A50, 0xFF4A4A50, depth = depth)
                    else t(0xFFE8EAED, 0xFFFFFFFF, 0xFFCDD1D6, 0xFFBDC1C6, 0xFF202124, 0xFF80868B, 0xFFFFFFFF, 0xFFC4C7CC, depth = depth)
                }
            }
        }

        /** Three shades of one colour for [MATERIAL_GRADIENT]: the hue turned a little each way, lighter on the left,
         *  deeper on the right. A grey or white keyboard colour stays grey. */
        fun oneColourStops(c: Int): IntArray {
            val (h, s, v) = hsv(c)
            if (s < 0.12f) return intArrayOf(shade(h, s, (v + 0.15f).coerceAtMost(1f)), c, shade(h, s, v * 0.75f))
            // Phone colours are fairly muted; lift them so the letters glow like Sunset's and Aurora's.
            val sat = s.coerceAtLeast(0.6f); val bright = v.coerceAtLeast(0.85f)
            return intArrayOf(
                shade(h - 10f, sat * 0.85f, (bright + 0.12f).coerceAtMost(1f)),
                shade(h, sat, bright),
                shade(h + 12f, (sat * 1.1f).coerceAtMost(1f), bright * 0.82f),
            )
        }

        private fun hsv(c: Int): Triple<Float, Float, Float> {
            val r = (c shr 16 and 0xFF) / 255f; val g = (c shr 8 and 0xFF) / 255f; val b = (c and 0xFF) / 255f
            val max = maxOf(r, g, b); val min = minOf(r, g, b); val d = max - min
            val h = when {
                d == 0f -> 0f
                max == r -> 60f * (((g - b) / d) % 6f)
                max == g -> 60f * ((b - r) / d + 2f)
                else -> 60f * ((r - g) / d + 4f)
            }
            return Triple((h + 360f) % 360f, if (max == 0f) 0f else d / max, max)
        }

        private fun shade(hue: Float, s: Float, v: Float): Int {
            val h = ((hue % 360f) + 360f) % 360f
            val c = v * s; val x = c * (1 - kotlin.math.abs((h / 60f) % 2f - 1)); val m = v - c
            val (r, g, b) = when ((h / 60f).toInt()) {
                0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
                3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
            }
            fun ch(f: Float) = ((f + m) * 255f).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
        }

        /** [a] mixed into [b]: [amount] 0 is all [b], 1 all [a]. */
        fun mix(a: Int, b: Int, amount: Float): Int {
            fun ch(shift: Int) = (((a shr shift) and 0xFF) * amount + ((b shr shift) and 0xFF) * (1 - amount)).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /** Black or white, whichever reads better on [c]. */
        private fun onColor(c: Int) = if (C.luminance(c) > 0.45) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt()

        /** The accent as an icon colour on the bar: a light accent (amber, white) is too faint on a light bar. */
        private fun darkerFor(c: Int, light: Boolean): Int {
            if (!light || C.luminance(c) < 0.5) return c
            val r = (c shr 16 and 0xFF) * 6 / 10; val g = (c shr 8 and 0xFF) * 6 / 10; val b = (c and 0xFF) * 6 / 10
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
