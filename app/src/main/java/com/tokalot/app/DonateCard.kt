package com.tokalot.app

import android.app.Dialog
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Settings › Keyboard › Donate typing data: the typing diary's switch (see [TypingDiary]), a typing round, and
 * Review and export, which builds a .zip the user shares by hand (text, email, Drive) with whoever asked for it.
 * The app never sends it anywhere itself.
 */
internal fun MainActivity.donateCard(col: LinearLayout) {
    col.addView(text("Donate typing data", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
    val card = card()
    card.addView(switchRow(
        "Keep a typing diary to donate",
        "Off by default. Keeps where your taps land and what came of each word, so you can export it and hand it to the developer to make autocorrect better.",
        prefs.kbDonate,
        more = "Names, numbers, email addresses and links are masked before anything is written, and nothing is kept from password or private boxes. " +
            "It stays on this phone (not synced, not backed up) and is never sent by the app: you see it, then share the file yourself. Needs Learn from my typing.",
    ) { on ->
        prefs.kbDonate = on
        // Switched off with something kept: offer to delete it too, so nothing is left behind by surprise.
        if (!on && runCatching { TokalotKeyboard.typingGroups(this).isNotEmpty() }.getOrDefault(false))
            confirm("Also delete what the typing diary kept so far?", "Delete") { TokalotKeyboard.clearTypingDiary(this); render() }
        render()
    })
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(14), dp(16), dp(14))
    }
    val groups = runCatching { TokalotKeyboard.typingGroups(this) }.getOrDefault(emptyList())
    val words = groups.sumOf { it.words }
    val rounds = groups.count { it.kind == "round" }
    body.addView(text(when {
        groups.isEmpty() && !prefs.kbDonate -> "Nothing kept"
        groups.isEmpty() -> "Nothing typed yet"
        else -> "$words words kept" + if (rounds > 0) " · $rounds round sentences" else ""
    }, 17f))
    body.addView(text(
        if (prefs.kbDonate && !prefs.kbLearn) "Learn from my typing is off, so nothing is being kept."
        else "Type the way you normally do. A typing round (about 3 minutes) adds sentences where the right answer is known.",
        14f, C.SUB))
    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun button(v: android.view.View) {
        if (buttons.childCount > 0) buttons.addView(spacer(wDp = 8))
        buttons.addView(v)
    }
    if (prefs.kbDonate) button(pill("Typing round", filled = groups.isEmpty()) { donationRound() })
    if (groups.isNotEmpty()) button(pill("Review and export", filled = true) { donationReview() })
    if (groups.isNotEmpty()) button(pill("Delete diary") {
        confirm("Delete everything in the typing diary?", "Delete") { TokalotKeyboard.clearTypingDiary(this); render() }
    })
    if (buttons.childCount > 0) body.addView(android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(buttons)
    }, lp().margins(this, t = 10))
    card.addView(divider())
    card.addView(body)
    col.addView(card)
}

/** A donation round: 20 everyday sentences, typed fast and not fixed. Each moves on with Enter or a final . ! ? */
internal fun MainActivity.donationRound() {
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val box = card().apply {
        background = rounded(C.CARD, 28, C.LINE, 1)
        setPadding(dp(22), dp(20), dp(22), dp(12))
    }
    box.addView(heading("Typing round", 26f), lp().margins(this, b = 6))
    box.addView(text("Type each sentence fast, the way you'd text a friend. Don't fix mistakes: they're the useful part. Enter moves on.", 14f, C.SUB))
    if (!TokalotKeyboard.isCurrent(this)) {
        box.addView(row(
            text("Switch to Tokalot Keyboard first.", 14f, C.WARN).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            pill("Switch") { getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showInputMethodPicker() },
        ), lp().margins(this, t = 6))
    }
    val list = TypingDiary.pickRound(ROUND_SIZE, System.currentTimeMillis())
    val step = text("", 13f, C.SUB)
    val sentence = text("", 20f).apply { typeface = Fonts.serif(this@donationRound) }
    val field = field("Type it here").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_NEXT
        setSingleLine()
    }
    box.addView(step, lp().margins(this, t = 14))
    box.addView(sentence, lp().margins(this, t = 4, b = 10))
    box.addView(field, lp())
    var i = 0
    var done = 0
    fun show() {
        step.text = "Sentence ${i + 1} of ${list.size}"
        sentence.text = list[i]
    }
    fun next(save: Boolean) {
        val typed = field.text?.toString()?.trim().orEmpty()
        if (save && typed.length >= 3) { TokalotKeyboard.roundTyped(this, list[i], typed); done++ }
        i++
        if (i >= list.size) { d.dismiss(); return }
        field.setText("")
        show()
    }
    field.setOnEditorActionListener { _, _, _ -> next(save = true); true }
    field.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) {
            val t = s?.toString()?.trimEnd() ?: return
            val want = list.getOrNull(i) ?: return
            // Ended like the sentence ends, and about as long: on to the next. A space after it is the keyboard's own.
            if (t.isNotEmpty() && t.last() in ".!?" && t.last() == want.last() && t.length >= want.length * 0.8) field.post { next(save = true) }
        }
    })
    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    buttons.addView(pill("Skip") { next(save = false) })
    buttons.addView(weightSpacer())
    buttons.addView(pill("Done", filled = true) { d.dismiss() })
    box.addView(buttons, lp().margins(this, t = 12))
    show()
    d.setContentView(box)
    d.setOnDismissListener {
        if (done > 0) toast("$done sentences kept. Thank you!")
        render()
    }
    d.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(minOf(resources.displayMetrics.widthPixels - dp(32), dp(460)), ViewGroup.LayoutParams.WRAP_CONTENT)
        setGravity(Gravity.TOP)
        @Suppress("DEPRECATION")
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }
    d.show()
    field.requestFocus()
}

private const val ROUND_SIZE = 20

/** Everything that would go in the file, one text box a line; ✕ leaves one out for good. Then Export shares the .zip. */
internal fun MainActivity.donationReview() {
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val box = card().apply {
        background = rounded(C.CARD, 28, C.LINE, 1)
        setPadding(dp(22), dp(20), dp(22), dp(12))
    }
    box.addView(heading("Review and export", 26f), lp().margins(this, b = 6))
    val summary = text("", 14f, C.SUB)
    box.addView(summary)
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun fill() {
        list.removeAllViews()
        val groups = TokalotKeyboard.typingGroups(this)
        val words = groups.sumOf { it.words }
        summary.text = "${groups.size} entries, $words words. This is what the file holds, with taps and timing for each word. " +
            "Tap ✕ to leave anything out, then Export and pick where to send it."
        if (groups.isEmpty()) list.addView(text("Nothing here.", 14f, C.SUB), lp().margins(this, t = 12))
        for (g in groups.asReversed().take(300)) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val words2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            words2.addView(text(g.preview.ifEmpty { "(no text)" }.take(400), 15f))
            words2.addView(text(listOf(if (g.kind == "round") "typing round" else g.app.ifEmpty { "other" }, "${g.words} words").joinToString(" · "), 12f, C.SUB))
            line.addView(words2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(pill("✕") {
                TokalotKeyboard.removeTyping(this, g.index)
                fill()
            })
            list.addView(line, lp().margins(this, t = 8))
        }
    }
    fill()
    box.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).margins(this, t = 8))
    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    buttons.addView(pill("Close") { d.dismiss() })
    buttons.addView(weightSpacer())
    buttons.addView(pill("Export .zip", filled = true) {
        val uri = runCatching { Donation.export(this, prefs) }.getOrNull()
        if (uri == null) { toast("Couldn't make the file"); return@pill }
        val send = Intent(Intent.ACTION_SEND).setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Tokalot typing data")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(send, "Send typing data")) }.onFailure { toast("Nothing here can share files") }
    })
    box.addView(buttons, lp().margins(this, t = 12))
    d.setContentView(box)
    d.setOnDismissListener { render() }
    d.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(minOf(resources.displayMetrics.widthPixels - dp(32), dp(460)), (resources.displayMetrics.heightPixels * 0.8f).toInt())
    }
    d.show()
}

/** Builds the donation .zip and hands out its address (see [DonationProvider]). */
object Donation {
    private const val DIR = "donation"

    fun authority(ctx: Context) = ctx.packageName + ".donation"

    fun export(ctx: Context, prefs: Prefs): Uri {
        val lines = TokalotKeyboard.typingLines(ctx)
        val dir = File(ctx.cacheDir, DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
        // A random tag, so two files from the same person on the same day don't overwrite each other. It names nobody.
        val tag = Integer.toHexString((Math.random() * 0xFFFFF).toInt())
        val file = File(dir, "tokalot-typing-$day-$tag.zip")
        ZipOutputStream(file.outputStream().buffered()).use { z ->
            fun put(name: String, text: String) {
                z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry()
            }
            put("typing-diary.jsonl", lines.joinToString("\n", postfix = "\n"))
            put("about.json", about(ctx, prefs, lines.size))
            put("README.txt", README)
        }
        return Uri.Builder().scheme("content").authority(authority(ctx)).appendPath(file.name).build()
    }

    fun file(ctx: Context, uri: Uri): File? {
        val name = uri.lastPathSegment ?: return null
        if (name.contains('/') || name.startsWith(".")) return null
        return File(File(ctx.cacheDir, DIR), name).takeIf { it.isFile }
    }

    /** The keyboard settings that shape what's in the diary. No account, phone ID, app names or anything personal. */
    private fun about(ctx: Context, p: Prefs, n: Int): String {
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
        val m = ctx.resources.displayMetrics
        val f = linkedMapOf(
            "format" to "1",
            "app" to version,
            "lines" to n.toString(),
            "strength" to p.kbStrength.name,
            "smart" to p.kbSmart.toString(),
            "fixEarlier" to p.kbRetro.toString(),
            "readTaps" to p.kbPhrase.toString(),
            "underlines" to p.kbProof.toString(),
            "autocorrect" to p.kbAutocorrect.toString(),
            "numberRow" to p.kbNumberRow.toString(),
            "keyboardHeight" to p.kbHeight.toString(),
            "oneHandedMode" to p.kbHand.id,
            "calibrationShown" to p.kbCalibrationShow.toString(),
            "screenWidthDp" to (m.widthPixels / m.density).toInt().toString(),
            "screenHeightDp" to (m.heightPixels / m.density).toInt().toString(),
        )
        return f.entries.joinToString(",\n  ", "{\n  ", "\n}\n") { (k, v) -> TypingDiary.q(k) + ": " + TypingDiary.q(v) }
    }

    private val README = """
        Tokalot typing data
        ===================
        Made on the phone by Settings > Keyboard > Donate typing data, and shared by hand. Thank you!

        typing-diary.jsonl: one JSON object a line.
          k=w      a finished word. keys = every key tapped in order ("<" is backspace, " " a space tap),
                   x/y = where each tap landed in key widths and rows (null when not tapped), dt = ms since
                   the tap before, typed = the word as it stood, out = what went into the text box,
                   why = autocorrect's reason, sep = what ended it, one = 1 when typed one-handed.
          k=undo   a correction put back (out -> typed).
          k=fix    earlier words changed afterwards by the keyboard (from -> to).
          k=text   what the text box held at the end: what the words were meant to be.
          k=round  a typing round sentence: target = what was asked for, text = what was typed.
          s        groups lines from one text box. app = kind of app only (chat, email, browser, notes, other).

        Masked on the phone before anything was written: names [Name], numbers [number], email addresses
        [email] and links [link]. Masked words keep none of their taps. Nothing from password or private boxes.

        about.json: the keyboard settings in use, so results can be matched to the build.
    """.trimIndent() + "\n"
}

/** Read-only, not exported: the app picked in the share sheet gets the one file through the granted permission. */
class DonationProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = "application/zip"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw java.io.FileNotFoundException()
        val f = Donation.file(ctx, uri) ?: throw java.io.FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        val ctx = context ?: return null
        val f = Donation.file(ctx, uri) ?: return null
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(f.name, f.length())) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}
