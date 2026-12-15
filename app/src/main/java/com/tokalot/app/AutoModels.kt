package com.tokalot.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

/**
 * Keeps each provider on its newest model of the right kind, so a model the provider retires never stops
 * dictation. Once a day (and right away when a request says the model is gone) it asks each provider with a
 * key for its model list and picks, for every choice of that provider, the newest model of the same family:
 * OpenAI's newest transcribe model and newest Luna, Anthropic's newest Haiku, Google's newest stable
 * Flash-Lite, Groq's Whisper and GPT-OSS. A model name typed in Advanced still wins (pinned).
 * Same rules as the desktop apps' AutoModels.
 */
object AutoModels {
    const val CHECK_EVERY_MS = 24L * 60 * 60 * 1000

    /**
     * Models that used to be built in. A copy of one sitting in the model box was the old default shown
     * there, not a choice the user made, so it doesn't pin anything.
     */
    val OLD_DEFAULTS = setOf("gpt-4o-transcribe", "gpt-4.1-nano", "gemini-3.1-flash-lite-preview", "claude-haiku-4-5")

    class Listed(val id: String, val created: Long)

    /** "stt:OPENAI", "cleanup:CLAUDE"… the key a pick is saved under. */
    fun kind(c: SttChoice) = "stt:${c.name}"
    fun kind(c: CleanupChoice) = "cleanup:${c.name}"

    private val DATED = Regex("-\\d{4}-?\\d{2}-?\\d{2}$")
    private fun dated(id: String) = DATED.containsMatchIn(id)
    private fun has(id: String, vararg words: String) = words.any { id.contains(it) }

    /** The newest fitting model in [listed] for [kind], or null to keep the built-in one. */
    fun pick(kind: String, listed: List<Listed>): String? {
        val all = listed.map { Listed(it.id.removePrefix("models/"), it.created) }
        fun newest(l: List<Listed>) = l.maxByOrNull { it.created }?.id
        return when (kind) {
            // gpt-transcribe today. Live/realtime ones need a streaming connection; mini and diarize are lesser kinds.
            "stt:OPENAI" -> newest(all.filter {
                it.id.contains("transcribe") && !has(it.id, "live", "realtime", "diarize", "mini", "tts") && !dated(it.id)
            })
            // Turbo is the fast one Tokalot is built around; distil was English-only and retired.
            "stt:GROQ" -> all.filter { it.id.contains("whisper") && !it.id.contains("distil") }
                .sortedWith(compareByDescending<Listed> { it.id.contains("turbo") }.thenByDescending { it.created })
                .firstOrNull()?.id
            // OpenAI's small, fast family (gpt-6-luna today).
            "cleanup:OPENAI" -> newest(all.filter {
                it.id.contains("luna") && !has(it.id, "audio", "realtime", "search", "tts", "transcribe", "image") && !dated(it.id)
            })
            "cleanup:CLAUDE" -> {
                val best = newest(all.filter { it.id.startsWith("claude-haiku") }) ?: return null
                // A dated id that also has a short name: use the short one.
                val alias = best.replace(Regex("-\\d{8}$"), "")
                if (alias != best && all.any { it.id == alias }) alias else best
            }
            // Preview models are retired within months (that is what broke gemini-3.1-flash-lite-preview), so a
            // stable one wins; a preview only when there is no stable Flash-Lite at all.
            "cleanup:GEMINI" -> {
                val lite = all.filter {
                    it.id.startsWith("gemini-") && it.id.contains("flash-lite") &&
                        !has(it.id, "tts", "image", "audio", "live", "embedding", "latest", "thinking")
                }
                fun version(id: String) = Regex("^gemini-(\\d+(?:\\.\\d+)?)").find(id)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                fun stable(id: String) = !has(id, "preview", "exp") && !Regex("-\\d{2}-\\d{4}$|-\\d{3}$").containsMatchIn(id)
                lite.sortedWith(compareByDescending<Listed> { stable(it.id) }.thenByDescending { version(it.id) }
                    .thenBy { it.id.length }).firstOrNull()?.id
            }
            "cleanup:GROQ" -> {
                val oss = all.filter { it.id.contains("gpt-oss") && !it.id.contains("safeguard") }
                // The small one while Groq still serves it; else the newest GPT-OSS.
                (oss.firstOrNull { it.id == CleanupChoice.GROQ.model } ?: oss.filter { it.id.contains("20b") }.maxByOrNull { it.created }
                    ?: oss.maxByOrNull { it.created })?.id
            }
            else -> null
        }
    }

    /** The model list in any of the usual shapes (OpenAI, Groq, Gemini: created in seconds; Anthropic: created_at). */
    fun parse(body: String): List<Listed> {
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { i ->
            val o = data.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val created = when {
                o.has("created") -> o.optLong("created")
                o.has("created_at") -> runCatching { Instant.parse(o.optString("created_at")).epochSecond }.getOrDefault(0L)
                else -> 0L
            }
            Listed(id, created)
        }
    }

    /** True when the request failed because the model is gone or renamed, not because of the key, the audio or the network. */
    fun retired(e: Throwable): Boolean {
        val m = (e.message ?: "").lowercase()
        if (e is HttpException && e.code == 404) return true
        if (e is HttpException && e.code != 400) return false
        if (e !is HttpException && !m.startsWith("http 400")) return false
        return m.contains("model") && listOf(
            "not found", "does not exist", "decommission", "deprecat", "retired", "no longer", "not supported",
            "invalid model", "unknown model", "not available", "shut down",
        ).any { m.contains(it) }
    }

    /**
     * How hard a reasoning model should think before cleaning up text: as little as it allows, so cleanup
     * stays under a second. Null for models that don't take the setting.
     */
    fun reasoningEffort(model: String): String? = when {
        model.contains("gpt-oss") -> "low"
        model.contains("-luna") || model.contains("-sol") || Regex("^gpt-(5\\.[1-9]|[6-9])").containsMatchIn(model) -> "none"
        Regex("^gpt-5").containsMatchIn(model) -> "minimal"
        Regex("^o\\d").containsMatchIn(model) -> "low"
        else -> null
    }

    /** gpt-transcribe takes a list of languages; Whisper and the gpt-4o models take one. */
    fun languagesList(model: String) = model.startsWith("gpt-") && !model.startsWith("gpt-4o")

    // ---- Checking

    private val running = HashSet<String>()

    /** Starts a check in the background for each provider with a key whose last check is over a day old. */
    fun refreshSoon(prefs: Prefs) {
        val now = System.currentTimeMillis()
        Services.all.map { it.first }.filter { prefs.key(it).isNotEmpty() && now - prefs.autoChecked(it) > CHECK_EVERY_MS }.forEach { s ->
            synchronized(running) { if (!running.add(s)) return@forEach }
            Thread {
                try { refresh(prefs, s) } catch (_: Exception) { } finally { synchronized(running) { running.remove(s) } }
            }.apply { isDaemon = true }.start()
        }
    }

    /** Asks [service] for its models now and saves the picks. Throws when the provider can't be reached. */
    fun refresh(prefs: Prefs, service: String) {
        val key = prefs.key(service).takeIf { it.isNotEmpty() } ?: return
        val base = (SttChoice.values().firstOrNull { it.service == service }?.baseUrl
            ?: CleanupChoice.values().firstOrNull { it.service == service }?.baseUrl) ?: return
        val url = if (service == "anthropic") "$base/models?limit=1000" else "$base/models"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        if (service == "anthropic") {
            conn.setRequestProperty("x-api-key", key); conn.setRequestProperty("anthropic-version", "2023-06-01")
        } else conn.setRequestProperty("Authorization", "Bearer $key")
        val listed = parse(Net.readResponse(conn).toString())
        if (listed.isEmpty()) return
        SttChoice.values().filter { it.service == service }.forEach { c -> pick(kind(c), listed)?.let { prefs.setAutoModel(kind(c), it) } }
        CleanupChoice.values().filter { it.service == service }.forEach { c -> pick(kind(c), listed)?.let { prefs.setAutoModel(kind(c), it) } }
        prefs.setAutoChecked(service, System.currentTimeMillis())
    }

    /**
     * Runs [block]; when it fails because the model is gone, checks [service] for the newest model right away
     * and, if that gives a different one, runs [block] once more ([current] reads the model in use).
     */
    fun <T> retryIfRetired(prefs: Prefs, service: String?, current: () -> String, block: () -> T): T {
        try {
            return block()
        } catch (e: Exception) {
            if (service == null || !retired(e)) throw e
            val before = current()
            try { refresh(prefs, service) } catch (_: Exception) { throw e }
            if (current() == before) throw e
            return block()
        }
    }

    /**
     * Posts a chat request; if the model turns down the reasoning setting, sends it again without it, so a
     * model with different rules still answers.
     */
    fun postChat(url: String, headers: Map<String, String>, body: JSONObject, readTimeoutMs: Int, call: Call? = null): JSONObject =
        try {
            Net.postJson(url, headers, body, readTimeoutMs, call)
        } catch (e: HttpException) {
            if (e.code != 400 || !body.has("reasoning_effort") || !(e.message ?: "").contains("reasoning", ignoreCase = true)) throw e
            body.remove("reasoning_effort")
            Net.postJson(url, headers, body, readTimeoutMs, call)
        }
}
