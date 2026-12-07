package app.offlineai.chat.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gemini, online: Google's model writes a reply in place of the one on the phone, with your own
 * free API key from aistudio.google.com (Settings, Gemini). Only when you ask for it (Ask Gemini
 * on a reply, or Gemini for every reply): then the chat, and the pictures in your last message, go
 * to Google. Plain HTTPS with the key in a header (never in the address). Blocking: call [reply]
 * and [models] off the main thread.
 */
object Gemini {
    private const val API = "https://generativelanguage.googleapis.com/v1beta"
    /** Google's newest Flash model, whichever it is at the time: free, quick and good. */
    const val DEFAULT_MODEL = "gemini-flash-latest"

    /** What a reply from [model] says wrote it ("Gemini Flash", "Gemini 3.8 Flash"). */
    fun label(model: String): String = if (model == DEFAULT_MODEL) "Gemini Flash" else
        model.removePrefix("models/").split('-').joinToString(" ") { w ->
            if (w.firstOrNull()?.isDigit() == true) w else w.replaceFirstChar { it.titlecase(Locale.ROOT) }
        }

    /** One turn of the chat: "user" or "assistant", its words, and (yours) its pictures. */
    class Turn(val role: String, val text: String, val pictures: List<File> = emptyList())

    data class Reply(
        val ok: Boolean,
        val content: String,
        val reasoning: String,
        val error: String,
        val tokens: Int,
        /** "stopped", "length" or "" (finished). */
        val stop: String,
        val firstMs: Long,
        val totalMs: Long,
        /** Its answer's HTTP status when it failed (-1: Google could not be reached). */
        val code: Int = 0,
        /** The model that wrote it (another free one when the one asked for was busy). */
        val model: String = "",
        /** The pages Google Search found for it, when it searched ([reply] with google). */
        val sources: List<WebSource> = emptyList(),
        /** Google Search could not be used for it (not offered to the key, or its free uses spent). */
        val noSearch: Boolean = false,
    ) {
        /** Failed for now, not for good: busy, out of free uses for now, or no network. */
        val busy: Boolean get() = !ok && (code == -1 || code == 429 || code >= 500)
    }

    /**
     * Other free models, asked in turn when the one asked for is busy (Google's servers answer
     * 503 at busy times) or has used its free requests for now (each model has its own).
     */
    private val FALLBACKS = listOf("gemini-3.6-flash", "gemini-3.5-flash-lite")

    /** A model the key can use: its name for the API, and what Google calls it. */
    class Model(val id: String, val name: String)

    @Volatile private var open: HttpURLConnection? = null

    /** Ends the reply being written, from any thread: what came so far is kept. */
    fun stop() {
        runCatching { open?.disconnect() }
    }

    /** The chat models the key can use, Google's newest first; empty when it cannot be asked. */
    fun models(key: String): List<Model> {
        val c = (URL("$API/models?pageSize=200").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("x-goog-api-key", key)
        }
        return try {
            if (c.responseCode != 200) return emptyList()
            val arr = JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("models") ?: return emptyList()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                .filter { m ->
                    val id = m.optString("name")
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                    id.contains("gemini") && methods.contains("generateContent") &&
                        NOT_CHAT.none { id.contains(it) }
                }
                .map { Model(it.optString("name").removePrefix("models/"), it.optString("displayName").ifBlank { it.optString("name") }) }
                .sortedByDescending { it.id }
        } catch (e: Exception) {
            emptyList()
        } finally {
            c.disconnect()
        }
    }

    /** Models for other jobs than a chat (pictures, speech, embeddings, live audio). */
    private val NOT_CHAT = listOf("embedding", "tts", "image", "audio", "live", "native", "robotics", "computer-use", "aqa")

    /**
     * Gemini's reply to [turns] (the chat so far, yours last), streamed into [update] (thinking so
     * far, reply so far) as it is written. [hard]: it thinks longer (Think in the message box).
     */
    fun reply(
        key: String, model: String, system: String, turns: List<Turn>, hard: Boolean, cancelled: AtomicBoolean,
        google: Boolean = false, status: (String) -> Unit = {}, update: (reasoning: String, content: String) -> Unit,
    ): Reply {
        val started = System.currentTimeMillis()
        val chat = merged(turns)
        if (chat.isEmpty()) return failed("There is no message to answer.", started)
        var last: Reply? = null
        // models found busy lately go last: asking one first cost ten seconds before it said so
        val now = System.currentTimeMillis()
        val order = (listOf(model) + FALLBACKS).distinct().sortedBy { if ((busyUntil[it] ?: 0L) > now) 1 else 0 }
        for (m in order) {
            // a busy server is asked again only when it is the last one left (the others are quicker to try)
            for (attempt in 0..1) {
                if (cancelled.get()) return done("", "", 0, "stopped", 0, started).copy(model = m)
                // what it is doing, until the first words come (it was "Starting…" all along)
                status(when {
                    attempt > 0 -> "Gemini is busy: trying again…"
                    m != model -> "Asking ${label(m)} instead…"
                    google -> "Asking Gemini, which searches with Google…"
                    else -> "Asking Gemini…"
                })
                var r = send(key, m, body(system, chat, hard, thinking = true, google = google), cancelled, update, started)
                // Google Search not offered to this key or model (or its free uses spent): said so, the app searches instead
                if (google && !r.ok && r.code in setOf(400, 403, 429) && SEARCH_REFUSED.containsMatchIn(r.error)) {
                    return r.copy(model = m, noSearch = true)
                }
                // a model that does not take the thinking settings: asked again without them
                if (!r.ok && r.error.startsWith(THINKING_REFUSED)) {
                    r = send(key, m, body(system, chat, hard, thinking = false, google = google), cancelled, update, started)
                }
                if (r.ok || cancelled.get()) {
                    if (r.ok) busyUntil.remove(m)
                    return r.copy(model = m)
                }
                if (r.code == 429 || r.code >= 500) busyUntil[m] = System.currentTimeMillis() + BUSY_MS
                // (a stand-in Google no longer offers says nothing worth showing)
                if (m == model || r.code != 404) last = r.copy(model = m)
                if (r.code >= 500 && attempt == 0 && m == order.last() && pause(1500, cancelled)) continue
                break
            }
            // only a busy model, one out of free uses or one Google no longer offers makes way for another
            val l = last ?: break
            if (!(l.code == 429 || l.code >= 500 || l.code == 404)) return l
        }
        return last ?: failed("Gemini did not answer.", started)
    }

    /** Models that answered busy or out of free uses lately, until when they are asked last. */
    private val busyUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val BUSY_MS = 10 * 60_000L

    /** Waits [ms] unless stopped meanwhile; true when it waited it all. */
    private fun pause(ms: Long, cancelled: AtomicBoolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (cancelled.get()) return false
            Thread.sleep(100)
        }
        return true
    }

    private const val THINKING_REFUSED = "\u0000thinking"

    private val SEARCH_REFUSED = Regex("(?i)google.?search|grounding|tool")

    fun body(system: String, chat: List<Turn>, hard: Boolean, thinking: Boolean, google: Boolean = false): JSONObject {
        val contents = JSONArray()
        for (t in chat) {
            val parts = JSONArray()
            for (p in t.pictures) {
                val data = picture(p) ?: continue
                parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", mime(p)).put("data", data)))
            }
            parts.put(JSONObject().put("text", t.text.ifBlank { "(this picture)" }))
            contents.put(JSONObject().put("role", if (t.role == "assistant") "model" else "user").put("parts", parts))
        }
        val body = JSONObject().put("contents", contents)
        // Google's own search, run by Google for the reply: fresher and better than pages read on the phone
        if (google) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        if (system.isNotBlank()) body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        if (thinking) {
            // a summary of its thinking shows while it thinks, instead of a long pause
            // light thinking unless Think is on: "Hi" waited for a long think before (models that
            // take no level are asked again without one)
            val tc = JSONObject().put("includeThoughts", true).put("thinkingLevel", if (hard) "HIGH" else "LOW")
            body.put("generationConfig", JSONObject().put("thinkingConfig", tc))
        }
        return body
    }

    private fun send(
        key: String, model: String, body: JSONObject, cancelled: AtomicBoolean,
        update: (String, String) -> Unit, started: Long,
    ): Reply {
        val content = StringBuilder()
        val thinking = StringBuilder()
        var stop = ""
        var tokens = 0
        var first = 0L
        var shown = 0L
        var blocked = ""
        val found = ArrayList<WebSource>()
        val c = (URL("$API/models/${model.removePrefix("models/")}:streamGenerateContent?alt=sse").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            // the longest wait for the next piece: its thinking summaries keep coming while it thinks,
            // so a connection silent this long has stalled (it waited three minutes before)
            readTimeout = 75_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", key)
        }
        open = c
        return try {
            if (cancelled.get()) return done(content, thinking, tokens, "stopped", first, started)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code != 200) {
                val err = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
                return failed(why(code, err, body.has("generationConfig")), started).copy(code = code)
            }
            c.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (cancelled.get()) break
                    if (!line.startsWith("data:")) continue
                    val j = runCatching { JSONObject(line.substring(5).trim()) }.getOrNull() ?: continue
                    j.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }?.let { blocked = it }
                    val cand = j.optJSONArray("candidates")?.optJSONObject(0)
                    val parts = cand?.optJSONObject("content")?.optJSONArray("parts")
                    if (parts != null) {
                        for (k in 0 until parts.length()) {
                            val p = parts.optJSONObject(k) ?: continue
                            val text = p.optString("text")
                            if (text.isEmpty()) continue
                            if (p.optBoolean("thought")) thinking.append(text) else content.append(text)
                        }
                    }
                    cand?.optString("finishReason")?.takeIf { it.isNotEmpty() && it != "FINISH_REASON_UNSPECIFIED" }?.let { stop = it }
                    cand?.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")?.let { chunks ->
                        for (k in 0 until chunks.length()) {
                            val web = chunks.optJSONObject(k)?.optJSONObject("web") ?: continue
                            val uri = web.optString("uri")
                            if (uri.startsWith("http") && found.none { it.url == uri }) {
                                found += WebSource(web.optString("title").ifBlank { uri }, uri)
                            }
                        }
                    }
                    j.optJSONObject("usageMetadata")?.let { u ->
                        tokens = u.optInt("candidatesTokenCount") + u.optInt("thoughtsTokenCount")
                    }
                    val now = System.currentTimeMillis()
                    if (first == 0L && (content.isNotEmpty() || thinking.isNotEmpty())) first = now - started
                    // a few times a second is plenty for the screen
                    if (now - shown > 80) {
                        shown = now
                        update(thinking.toString(), content.toString())
                    }
                }
            }
            update(thinking.toString(), content.toString())
            when {
                cancelled.get() -> done(content, thinking, tokens, "stopped", first, started).copy(sources = found)
                content.isBlank() && blocked.isNotEmpty() -> failed("Google's filter would not let Gemini answer this ($blocked).", started)
                content.isBlank() && stop in setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION") ->
                    failed("Google's filter stopped Gemini's reply (${stop.lowercase(Locale.ROOT)}).", started)
                else -> done(content, thinking, tokens, if (stop == "MAX_TOKENS") "length" else "", first, started).copy(sources = found)
            }
        } catch (e: Exception) {
            if (cancelled.get()) done(content, thinking, tokens, "stopped", first, started)
            else if (e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException)
                failed("Could not reach Gemini. Is the phone online?", started).copy(code = -1)
            else failed("Gemini failed: " + (e.message ?: e.toString()), started)
        } finally {
            open = null
            c.disconnect()
        }
    }

    /**
     * Turns as the API takes them: from your first message on (a character's greeting before it is
     * left out), with two in a row from the same side joined, and yours last.
     */
    fun merged(turns: List<Turn>): List<Turn> {
        val out = ArrayList<Turn>()
        for (t in turns) {
            if (t.text.isBlank() && t.pictures.isEmpty()) continue
            if (out.isEmpty() && t.role != "user") continue
            val prev = out.lastOrNull()
            if (prev != null && prev.role == t.role) {
                out[out.size - 1] = Turn(t.role, listOf(prev.text, t.text).filter { it.isNotBlank() }.joinToString("\n\n"),
                    prev.pictures + t.pictures)
            } else {
                out += t
            }
        }
        while (out.isNotEmpty() && out.last().role != "user") out.removeAt(out.size - 1)
        return out
    }

    /** What went wrong, from the answer's HTTP [code] and its error JSON, in words for the chat. */
    fun why(code: Int, body: String, withThinking: Boolean): String {
        val err = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
        val message = err?.optString("message").orEmpty()
        val reason = err?.toString().orEmpty()
        return when {
            reason.contains("API_KEY_INVALID") || message.contains("API key not valid") ->
                "Google did not accept the API key. Check it in Settings, Gemini."
            withThinking && code == 400 && message.contains("think", ignoreCase = true) -> THINKING_REFUSED
            code == 429 -> "The free limit for this key is used up for now: wait a minute (a daily limit resets at " +
                "midnight in California), or pick another Gemini model in Settings."
            code == 404 -> "Google does not offer that Gemini model to this key. Pick another in Settings, Gemini."
            code == 403 -> "This key may not use Gemini" + (if (message.isNotBlank()) ": $message" else ".")
            code == 400 && message.contains("location", ignoreCase = true) -> "Gemini's API is not offered where you are."
            code >= 500 -> "Gemini is busy right now ($code): try again in a moment."
            else -> "Gemini answered with an error ($code)" + (if (message.isNotBlank()) ": $message" else ".")
        }
    }

    private fun mime(f: File): String = when (f.extension.lowercase(Locale.ROOT)) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        else -> "image/jpeg"
    }

    /** A picture as base64, or null if it cannot be read or is too big for one request. */
    private fun picture(f: File): String? {
        if (!f.isFile || f.length() > 7_000_000L) return null
        return runCatching { Base64.getEncoder().encodeToString(f.readBytes()) }.getOrNull()
    }

    private fun done(content: CharSequence, thinking: CharSequence, tokens: Int, stop: String, first: Long, started: Long) =
        Reply(true, content.toString(), thinking.toString(), "", tokens, stop, first, System.currentTimeMillis() - started)

    private fun failed(error: String, started: Long) =
        Reply(false, "", "", error, 0, "error", 0, System.currentTimeMillis() - started)
}
