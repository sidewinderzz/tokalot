package com.tokalot.app

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Reads a chat exported from WhatsApp (Export chat: a .zip holding the chat's .txt and its media, or the .txt alone)
 * or messages copied from WhatsApp on a computer ("[3:45 PM, 12/19/2026] Sam: hi"). The same rules as the desktop
 * apps' WhatsAppChat.cs: change both together.
 */
object WhatsAppChat {
    /** One message. [attachment]: the media file it carries, as the zip names it. [sender] null for WhatsApp's own lines. */
    data class Message(val time: LocalDateTime?, val sender: String?, val text: String, val attachment: String?)

    data class Chat(val name: String, val messages: List<Message>)

    private const val SPACE = "[ \\u00A0\\u202F]"
    private const val DATE = "\\d{1,4}[./-]\\d{1,2}[./-]\\d{1,4}"
    private const val CLOCK = "\\d{1,2}[:.]\\d{2}(?:[:.]\\d{2})?(?:$SPACE?(?:[AaPp]\\.?$SPACE?[Mm]\\.?))?"
    private const val MARKS = "[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]"

    // Android export: "12/19/26, 3:45 PM - Sam: hi". iPhone export: "[12/19/26, 3:45:12 PM] Sam: hi".
    private val dateFirst = Regex("^\\[?($DATE),?$SPACE+($CLOCK)\\]?(?:$SPACE[-–]$SPACE|$SPACE)(.*)$")
    // Copied on a computer: "[3:45 PM, 12/19/2026] Sam: hi".
    private val timeFirst = Regex("^\\[($CLOCK),?$SPACE+($DATE)\\]$SPACE(.*)$")
    // "<attached: 00000012-AUDIO-2026-12-19-15-45-12.opus>" (iPhone) and "PTT-20261219-WA0001.opus (file attached)" (Android).
    private val attachedIphone = Regex("<[^<>:]+:$SPACE?([^<>]+\\.\\w{2,5})>")
    private val attachedAndroid = Regex("^(\\S+\\.\\w{2,5})$SPACE\\([^()]+\\)$")
    private val leadingMarks = Regex("^$MARKS+")
    private val anyMarks = Regex(MARKS)

    /** Kept in place of a transcript: the recording couldn't be transcribed, or the export doesn't have it. */
    const val UNREADABLE = "\u0001"
    const val MISSING = "\u0002"

    /** Audio a voice message (or a sent recording) comes in. */
    val audioExtensions = setOf("opus", "ogg", "oga", "m4a", "aac", "mp3", "wav", "amr")

    fun isAudio(file: String?) = file != null && file.substringAfterLast('.', "").lowercase() in audioExtensions

    /** The chat's name from the export's file name: "WhatsApp Chat with Sam.zip" and "WhatsApp Chat - Sam.zip" give "Sam". */
    fun nameFromFile(fileName: String): String {
        var name = fileName.substringAfterLast('/').let { if ('.' in it) it.substringBeforeLast('.') else it }.trim()
        Regex("^WhatsApp\\s+Chat\\s*(?:with|-|–)\\s*(.+)$", RegexOption.IGNORE_CASE).find(name)?.let { name = it.groupValues[1].trim() }
        name = name.replace(Regex("\\s*\\(\\d+\\)$"), "")
        return if (name.isEmpty() || name.equals("_chat", true)) "" else name
    }

    private fun chatEntry(z: ZipFile) = z.entries().toList()
        .filter { it.name.endsWith(".txt", true) && "__MACOSX" !in it.name }
        .let { txts ->
            txts.firstOrNull { it.name.substringAfterLast('/').equals("_chat.txt", true) }
                ?: txts.firstOrNull { it.name.contains("WhatsApp", true) }
                ?: txts.maxByOrNull { it.size }
        }

    fun isZip(file: File) = runCatching { file.inputStream().use { val b = ByteArray(2); it.read(b) == 2 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() } }.getOrDefault(false)

    /** Reads an exported chat from [file] (a .zip or a .txt, whatever its name). [display]: the name it was shared with. */
    fun read(file: File, display: String?): Chat {
        val text: String
        var inner = ""
        if (isZip(file)) {
            ZipFile(file).use { z ->
                val e = chatEntry(z) ?: throw java.io.IOException("There's no chat in that .zip")
                text = z.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
                inner = e.name.substringAfterLast('/')
            }
        } else text = file.readText(Charsets.UTF_8)
        var name = nameFromFile(display ?: file.name)
        if (name.isEmpty() && inner.isNotEmpty()) name = nameFromFile(inner)
        return Chat(name, parse(text))
    }

    /** The messages in a chat's text. Lines that don't start a message belong to the one before. Empty if it isn't a chat. */
    fun parse(text: String): List<Message> {
        data class Raw(val date: String, val clock: String, var rest: String)
        val raw = ArrayList<Raw>()
        for (line0 in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val line = line0.replace(leadingMarks, "")
            val df = dateFirst.find(line)
            val tf = if (df == null) timeFirst.find(line) else null
            if (df != null) raw.add(Raw(df.groupValues[1], df.groupValues[2], df.groupValues[3]))
            else if (tf != null) raw.add(Raw(tf.groupValues[2], tf.groupValues[1], tf.groupValues[3]))
            else raw.lastOrNull()?.let { it.rest += "\n" + line0 }
        }
        val order = dateOrder(raw.map { it.date })
        return raw.map { r ->
            var sender: String? = null
            var body = r.rest
            val colon = r.rest.indexOf(": ")
            if (colon in 1..80 && '\n' !in r.rest.substring(0, colon)) { sender = clean(r.rest.substring(0, colon)); body = r.rest.substring(colon + 2) }
            body = clean(body)
            var file: String? = null
            val first = body.split('\n')[0].trim()
            val a = attachedIphone.find(first)?.groupValues?.get(1) ?: attachedAndroid.find(first)?.groupValues?.get(1)
            if (a != null) {
                file = a.trim()
                body = body.split('\n').drop(1).joinToString("\n").trim()
            }
            Message(time(r.date, r.clock, order), sender, body, file)
        }
    }

    private fun clean(s: String) = s.replace(anyMarks, "").trim()

    /** 0: month first (12/19/26), 1: day first (19/12/26), 2: year first (2026-12-19). Worked out from all the dates. */
    private fun dateOrder(dates: List<String>): Int {
        var dayFirst = false
        var monthFirst = false
        for (d in dates) {
            val p = d.split('.', '/', '-')
            if (p[0].length == 4) return 2
            if (p[0].toInt() > 12) dayFirst = true
            if (p[1].toInt() > 12) monthFirst = true
        }
        if (dayFirst != monthFirst) return if (dayFirst) 1 else 0
        // Can't tell: go by how this phone writes dates.
        val pattern = (java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, Locale.getDefault()) as? java.text.SimpleDateFormat)?.toPattern().orEmpty()
        return if (pattern.trimStart().startsWith("d", true)) 1 else 0
    }

    private fun time(date: String, clock: String, order: Int): LocalDateTime? = runCatching {
        val p = date.split('.', '/', '-').map { it.toInt() }
        var (y, mo, d) = when (order) { 2 -> Triple(p[0], p[1], p[2]); 1 -> Triple(p[2], p[1], p[0]); else -> Triple(p[2], p[0], p[1]) }
        if (y < 100) y += 2000
        val c = Regex("(\\d{1,2})[:.](\\d{2})(?:[:.](\\d{2}))?").find(clock)!!
        var h = c.groupValues[1].toInt()
        val min = c.groupValues[2].toInt()
        val sec = c.groupValues[3].ifEmpty { "0" }.toInt()
        val letters = clock.filter { it in "AaPp" }.lowercase()
        if (letters == "p" && h < 12) h += 12
        if (letters == "a" && h == 12) h = 0
        LocalDateTime.of(y, mo, d, h, min, sec)
    }.getOrNull()

    /**
     * How long each of [files] in the export (a .zip) plays, in seconds; files that aren't there are left out. An Ogg
     * file (WhatsApp's voice messages) says so at its end; anything else is guessed from its size.
     */
    fun durations(export: File, files: List<String>): Map<String, Double> {
        val d = HashMap<String, Double>()
        if (!isZip(export)) return d
        runCatching {
            ZipFile(export).use { z ->
                val byName = HashMap<String, java.util.zip.ZipEntry>()
                z.entries().toList().forEach { byName.putIfAbsent(it.name.substringAfterLast('/').lowercase(), it) }
                for (f in files) {
                    val e = byName[f.lowercase()] ?: continue
                    var secs = maxOf(0L, e.size) * 8 / 24000.0
                    runCatching {
                        val b = z.getInputStream(e).use { it.readBytes() }
                        var k = b.size - 27
                        while (k >= 0 && k >= b.size - 70000) {
                            if (b[k] == 'O'.code.toByte() && b[k + 1] == 'g'.code.toByte() && b[k + 2] == 'g'.code.toByte() && b[k + 3] == 'S'.code.toByte()) {
                                var granule = 0L
                                for (x in 7 downTo 0) granule = (granule shl 8) or (b[k + 6 + x].toLong() and 0xFF)
                                if (granule > 0) secs = granule / 48000.0 // Opus always counts at 48 kHz
                                break
                            }
                            k--
                        }
                    }
                    d[f] = secs
                }
            }
        }
        return d
    }

    /** Copies media file [name] out of the export (a .zip) to [to]. False if it isn't there. */
    fun extract(export: File, name: String, to: File): Boolean {
        if (!isZip(export)) return false
        ZipFile(export).use { z ->
            val e = z.entries().toList().firstOrNull { it.name.substringAfterLast('/').equals(name, true) } ?: return false
            z.getInputStream(e).use { inp -> to.outputStream().use { inp.copyTo(it) } }
            return true
        }
    }

    private val dayFormat = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US)
    private val clockFormat = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    /**
     * The chat as a note's text: a line for each day, then "Sam, 3:45 PM: hi" for each message. A voice message reads
     * "Sam, 3:45 PM (voice): what was said", from [voice] (file name to what was said; "" for no speech, missing for
     * not transcribed). WhatsApp's own lines (the encryption notice and such) are left out.
     */
    fun format(messages: List<Message>, voice: Map<String, String> = emptyMap(), notDone: String = "(voice message, not transcribed)"): String {
        val sb = StringBuilder()
        var day: java.time.LocalDate? = null
        for (m in messages) {
            if (m.sender == null) continue
            val t = m.time
            if (t != null && day != t.toLocalDate()) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(t.format(dayFormat)).append('\n')
                day = t.toLocalDate()
            }
            var who = m.sender + (t?.let { ", " + it.format(clockFormat) } ?: "")
            val body = when {
                m.attachment != null && isAudio(m.attachment) -> {
                    who += " (voice)"
                    val said = when (val v = voice[m.attachment]) {
                        null -> notDone
                        "" -> "(no speech)"
                        UNREADABLE -> "(voice message Tokalot couldn't read)"
                        MISSING -> "(voice message, not in the export)"
                        else -> v
                    }
                    said + if (m.text.isNotEmpty()) "\n" + m.text else ""
                }
                m.attachment != null -> "[${m.attachment}]" + if (m.text.isNotEmpty()) " " + m.text else ""
                else -> m.text
            }
            sb.append(who).append(": ").append(body).append('\n')
        }
        return sb.toString().trimEnd()
    }

    /** Text that starts like a chat line (pasted or shared messages): tidied the same way. Other text is left as it is. */
    fun tidyShared(text: String): String {
        val first = text.trimStart().split('\n')[0].replace(leadingMarks, "")
        if (dateFirst.find(first) == null && timeFirst.find(first) == null) return text.trim()
        val messages = parse(text)
        return if (messages.any { it.sender != null }) format(messages) else text.trim()
    }
}
