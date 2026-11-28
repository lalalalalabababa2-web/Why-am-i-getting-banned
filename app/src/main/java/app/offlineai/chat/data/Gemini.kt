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

    class Reply(
        val ok: Boolean,
        val content: String,
        val reasoning: String,
        val error: String,
        val tokens: Int,
        /** "stopped", "length" or "" (finished). */
        val stop: String,
        val firstMs: Long,
        val totalMs: Long,
    )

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
        update: (reasoning: String, content: String) -> Unit,
    ): Reply {
        val started = System.currentTimeMillis()
        val chat = merged(turns)
        if (chat.isEmpty()) return failed("There is no message to answer.", started)
        val first = send(key, model, body(system, chat, hard, thinking = true), cancelled, update, started)
        // a model that does not take the thinking settings: asked again without them
        if (!first.ok && first.error.startsWith(THINKING_REFUSED)) {
            return send(key, model, body(system, chat, hard, thinking = false), cancelled, update, started)
        }
        return first
    }

    private const val THINKING_REFUSED = "\u0000thinking"

    fun body(system: String, chat: List<Turn>, hard: Boolean, thinking: Boolean): JSONObject {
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
        if (system.isNotBlank()) body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        if (thinking) {
            // a summary of its thinking shows while it thinks, instead of a long pause
            val tc = JSONObject().put("includeThoughts", true)
            if (hard) tc.put("thinkingLevel", "HIGH")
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
        val c = (URL("$API/models/${model.removePrefix("models/")}:streamGenerateContent?alt=sse").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            // thinking can take a while before the first words
            readTimeout = 180_000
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
                return failed(why(code, err, body.has("generationConfig")), started)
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
                cancelled.get() -> done(content, thinking, tokens, "stopped", first, started)
                content.isBlank() && blocked.isNotEmpty() -> failed("Google's filter would not let Gemini answer this ($blocked).", started)
                content.isBlank() && stop in setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION") ->
                    failed("Google's filter stopped Gemini's reply (${stop.lowercase(Locale.ROOT)}).", started)
                else -> done(content, thinking, tokens, if (stop == "MAX_TOKENS") "length" else "", first, started)
            }
        } catch (e: Exception) {
            if (cancelled.get()) done(content, thinking, tokens, "stopped", first, started)
            else failed(if (e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException)
                "Could not reach Gemini. Is the phone online?" else "Gemini failed: " + (e.message ?: e.toString()), started)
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
