package com.tokalot.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/**
 * The "Tokalot" entry in Android's share sheet, and "Listen in Tokalot" (read aloud, see [Listen]). A shared voice note (or any recording) is copied in and
 * transcribed; shared text is saved as it is; a chat from WhatsApp's Export chat becomes one note with its voice
 * messages transcribed. Both land on Home with the dictations (Move to Notes files one), and
 * the app opens there. Sharing turns voice notes on if they were off. Shows nothing of its own.
 * On a new install whose first contact is a share, the welcome is skipped so the text shows straight away
 * (see [WelcomeScreen.skipForShare]).
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        // Read here, while the sharing app's permission to read the files lasts; the copy is quick.
        Thread {
            val saved = runCatching { take(i) }.getOrDefault(0)
            runOnUiThread {
                if (saved == 0) {
                    Toast.makeText(this, "Nothing Tokalot could save was shared", Toast.LENGTH_LONG).show()
                } else {
                    startActivity(Intent(this, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_TAB, MainActivity.Tab.HOME.name)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                }
                finish()
            }
        }.start()
    }

    /** Saves what was shared and returns how many things were saved. */
    private fun take(i: Intent): Int {
        val uris = ArrayList<Uri>()
        @Suppress("DEPRECATION")
        when (i.action) {
            Intent.ACTION_SEND -> (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris.add(it) }
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
        }
        val text = i.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (uris.isEmpty() && text.isEmpty()) return 0
        val prefs = Prefs(this)
        WelcomeScreen.skipForShare(this, prefs)
        if (!prefs.notesBeta) {
            prefs.notesBeta = true
            runCatching { StartTile.setNoteTile(this, true) }
        }
        if (i.component?.className?.endsWith(".ListenShare") == true) {
            val u = uris.firstOrNull()
            val mime = u?.let { contentResolver.getType(it) } ?: i.type
            return if (Listen.add(this, u, mime, u?.let { displayName(it) }, text.ifEmpty { null })) 1 else 0
        }
        val source = sourceName()
        var saved = 0
        for (u in uris) {
            val mime = contentResolver.getType(u) ?: i.type
            val name = displayName(u)
            // WhatsApp's Export chat: a .zip with the chat and its media, or the chat's .txt alone.
            if (mime == "text/plain" || mime?.contains("zip") == true || name?.endsWith(".zip", true) == true || name?.endsWith(".txt", true) == true) {
                val subject = i.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.contains("WhatsApp", true) }
                if (NoteImport.addChat(this, u, name?.takeIf { it.contains("WhatsApp", true) } ?: subject ?: name)) saved++
                continue
            }
            if (mime != null && !mime.startsWith("audio/") && mime != "application/ogg") continue
            // Text shared with a recording (WhatsApp adds its own line) stays with that recording, not a note of its own.
            if (NoteImport.addAudio(this, u, mime, source, text.ifEmpty { null })) saved++
        }
        if (text.isNotEmpty() && uris.isEmpty()) { NoteImport.addText(this, text); saved++ }
        return saved
    }

    /** A shared file's name ("Seed guide.pdf"), when the sharing app says. */
    private fun displayName(u: Uri): String? = runCatching {
        contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/')

    /** The app the share came from, by name ("WhatsApp"), when Android says which; null otherwise. */
    private fun sourceName(): String? {
        val pkg = referrer?.takeIf { it.scheme == "android-app" }?.host ?: callingPackage ?: return null
        if (pkg.startsWith("com.whatsapp")) return "WhatsApp"
        return runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() && pkg != packageName }
    }
}
