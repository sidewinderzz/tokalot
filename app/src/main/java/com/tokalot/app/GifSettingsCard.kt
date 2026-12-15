package com.tokalot.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast

/**
 * Settings › Keyboard › GIFs and stickers: the KLIPY key the keyboard's GIF page uses (see [Klipy], [GifPanel]).
 * A key of the user's own wins over one built into the app; with neither, the GIF page asks for one.
 */
internal fun MainActivity.gifSettingsCard(col: LinearLayout) {
    col.addView(text("GIFs and stickers", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
    col.addView(card().apply {
        addView(switchRow(
            "GIFs and stickers",
            "Off by default. Turns on the GIF page in the keyboard's emoji page (and the top bar's GIF button).",
            prefs.kbGifs,
            more = "Searches and the GIFs you send go to KLIPY, an outside service, with a random ID made for this phone, never your name or what you type elsewhere.",
        ) { on -> prefs.kbGifs = on; render() })
    })
    if (!prefs.kbGifs) return
    val card = card(18)
    card.addView(text("KLIPY key", 16f, bold = true))
    val page = Klipy.KEY_PAGE
    card.addView(link("Get a free one at $page", 13f) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://$page"))) }.onFailure { copy("https://$page") }
    }.apply { setOnLongClickListener { copy("https://$page"); true } })
    val f = field(if (Klipy.builtIn) "Optional: paste your own key" else "Paste key", prefs.key(Klipy.SERVICE), secret = true).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = prefs.setKey(Klipy.SERVICE, s?.toString() ?: "")
        })
    }
    val paste = pill("Paste") {
        val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val pasted = Keys.clean(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: "")
        if (pasted.isEmpty()) Toast.makeText(this, "Nothing to paste. Copy the key first, then tap Paste.", Toast.LENGTH_LONG).show()
        else { f.setText(pasted); Toast.makeText(this, "KLIPY key saved", Toast.LENGTH_SHORT).show() }
    }
    card.addView(row(f, spacer(wDp = 8), paste), lp().margins(this, t = 6))
    col.addView(card, lp().margins(this, t = 8))
    col.addView(text(
        (if (Klipy.builtIn) "GIFs and stickers work without a key of your own. Add one if the built-in key reaches its limit. "
        else "Add a key to turn on the GIF button on the keyboard (in the emoji page, or add it to the top bar). A new KLIPY key allows 100 searches an hour until KLIPY approves it for full use. ") +
            "Your searches and the GIFs you send go to KLIPY with a random ID made for this phone, never your name or what you type elsewhere. Recently sent GIFs are kept on this phone only. The key is saved encrypted on this phone.",
        13f, C.SUB,
    ), lp().margins(this, t = 8))
}
