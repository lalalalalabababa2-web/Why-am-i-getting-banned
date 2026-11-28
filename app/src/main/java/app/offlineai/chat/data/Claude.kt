package app.offlineai.chat.data

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.http.StreamResponse
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.NotFoundException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PaymentRequiredException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaImageBlockParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaRawMessageStreamEvent
import com.anthropic.models.beta.messages.BetaThinkingConfigAdaptive
import com.anthropic.models.beta.messages.MessageCreateParams
import java.io.File
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Claude, online: Anthropic's model writes a reply in place of the one on the phone, with your own
 * API key (Settings, Claude). Only when you ask for it (Ask Claude on a reply, or Claude for every
 * reply): then the chat, and the pictures in your last message, go to Anthropic. Blocking: call
 * [reply] off the main thread.
 */
object Claude {
    /** The models offered, best first: (model, what Settings calls it). */
    val MODELS = listOf(
        "claude-opus-5-5" to "Opus 5.5: the best",
        "claude-sonnet-5-5" to "Sonnet 5.5: quicker and cheaper",
        "claude-haiku-5-5" to "Haiku 5.5: the quickest and cheapest",
    )
    const val DEFAULT_MODEL = "claude-opus-5-5"

    /** What a reply from [model] says wrote it ("Claude Opus 5.5"). */
    fun label(model: String): String =
        "Claude " + (MODELS.firstOrNull { it.first == model }?.second?.substringBefore(':') ?: model)

    /** One turn of the chat: "user" or "assistant", its words, and (yours) its pictures. */
    class Turn(val role: String, val text: String, val pictures: List<File> = emptyList())

    class Reply(
        val ok: Boolean,
        val content: String,
        val reasoning: String,
        val error: String,
        val outputTokens: Long,
        /** "stopped", "length", "refusal" or "" (finished). */
        val stop: String,
        val firstMs: Long,
        val totalMs: Long,
    )

    @Volatile private var client: Pair<String, AnthropicClient>? = null
    @Volatile private var open: StreamResponse<BetaRawMessageStreamEvent>? = null

    private fun client(key: String): AnthropicClient {
        client?.let { (k, c) -> if (k == key) return c }
        val c = AnthropicOkHttpClient.builder().apiKey(key).timeout(Duration.ofMinutes(10)).maxRetries(2).build()
        client = key to c
        return c
    }

    /** Ends the reply being written, from any thread: what came so far is kept. */
    fun stop() {
        runCatching { open?.close() }
    }

    /**
     * Claude's reply to [turns] (the chat so far, yours last), streamed into [update] (thinking so
     * far, reply so far) as it is written. [hard]: it thinks longer (Think in the message box).
     */
    fun reply(
        key: String, model: String, system: String, turns: List<Turn>, hard: Boolean, cancelled: AtomicBoolean,
        update: (reasoning: String, content: String) -> Unit,
    ): Reply {
        val started = System.currentTimeMillis()
        val b = MessageCreateParams.builder()
            .model(model)
            .maxTokens(64000L)
            // a summary of its thinking shows while it thinks, instead of a long pause
            .thinking(BetaThinkingConfigAdaptive.builder().display(BetaThinkingConfigAdaptive.Display.SUMMARIZED).build())
            .outputConfig(BetaOutputConfig.builder()
                .effort(if (hard) BetaOutputConfig.Effort.HIGH else BetaOutputConfig.Effort.MEDIUM).build())
        if (system.isNotBlank()) b.system(system)
        // a message it declines is answered by another Claude model instead (Haiku has none to hand it to)
        if (!model.contains("haiku")) b.addBeta("server-side-fallback-2026-07-01").fallbacksDefault()
        val chat = merged(turns)
        if (chat.isEmpty()) return failed("There is no message to answer.", started)
        for (t in chat) {
            if (t.role == "assistant") {
                b.addAssistantMessage(t.text)
            } else if (t.pictures.isEmpty()) {
                b.addUserMessage(t.text)
            } else {
                val blocks = t.pictures.mapNotNull { picture(it) }.toMutableList()
                blocks += BetaContentBlockParam.ofText(t.text.ifBlank { "(this picture)" })
                b.addUserMessageOfContentBlockParams(blocks)
            }
        }

        val content = StringBuilder()
        val thinking = StringBuilder()
        var stop = ""
        var tokens = 0L
        var first = 0L
        var shown = 0L
        return try {
            client(key).beta().messages().createStreaming(b.build()).use { s ->
                open = s
                if (!cancelled.get()) {
                    val events = s.stream().iterator()
                    while (events.hasNext()) {
                        val e = events.next()
                        e.contentBlockDelta().ifPresent { d ->
                            d.delta().text().ifPresent { content.append(it.text()) }
                            d.delta().thinking().ifPresent { thinking.append(it.thinking()) }
                        }
                        e.messageDelta().ifPresent { d ->
                            d.delta().stopReason().ifPresent { stop = it.asString() }
                            tokens = d.usage().outputTokens()
                        }
                        val now = System.currentTimeMillis()
                        if (first == 0L && (content.isNotEmpty() || thinking.isNotEmpty())) first = now - started
                        // a few times a second is plenty for the screen
                        if (now - shown > 80) {
                            shown = now
                            update(thinking.toString(), content.toString())
                        }
                        if (cancelled.get()) break
                    }
                }
            }
            update(thinking.toString(), content.toString())
            when {
                cancelled.get() -> done(content, thinking, tokens, "stopped", first, started)
                stop == "refusal" && content.isBlank() -> failed("Claude would not answer this.", started)
                else -> done(content, thinking, tokens, if (stop == "max_tokens") "length" else "", first, started)
            }
        } catch (e: Exception) {
            if (cancelled.get()) done(content, thinking, tokens, "stopped", first, started) else failed(why(e), started)
        } finally {
            open = null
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

    /** A picture as the API takes it (base64), or null if it cannot be read or is too big (5 MB). */
    private fun picture(f: File): BetaContentBlockParam? {
        if (!f.isFile || f.length() > 5_000_000L) return null
        val type = when (f.extension.lowercase()) {
            "png" -> BetaBase64ImageSource.MediaType.IMAGE_PNG
            "webp" -> BetaBase64ImageSource.MediaType.IMAGE_WEBP
            "gif" -> BetaBase64ImageSource.MediaType.IMAGE_GIF
            else -> BetaBase64ImageSource.MediaType.IMAGE_JPEG
        }
        val data = runCatching { Base64.getEncoder().encodeToString(f.readBytes()) }.getOrNull() ?: return null
        return BetaContentBlockParam.ofImage(BetaImageBlockParam.builder()
            .source(BetaBase64ImageSource.builder().data(data).mediaType(type).build()).build())
    }

    /** What went wrong, in words for the chat. */
    private fun why(e: Exception): String = when (e) {
        is UnauthorizedException -> "Claude did not accept the API key. Check it in Settings, Claude."
        is PermissionDeniedException -> "This API key may not use that Claude model. Pick another in Settings, Claude."
        is NotFoundException -> "Claude does not know that model. Pick another in Settings, Claude."
        is PaymentRequiredException -> "The API key's account has no credit left (console.anthropic.com, Billing)."
        is RateLimitException -> "Too many requests for this API key right now: try again in a minute."
        is OverloadedException -> "Claude is very busy right now: try again in a minute."
        is BadRequestException -> "Claude could not take this chat: " + (e.message ?: "bad request")
        is AnthropicServiceException -> "Claude answered with an error (${e.statusCode()}): try again."
        is AnthropicIoException -> "Could not reach Claude. Is the phone online?"
        else -> "Claude failed: " + (e.message ?: e.toString())
    }

    private fun done(content: CharSequence, thinking: CharSequence, tokens: Long, stop: String, first: Long, started: Long) =
        Reply(true, content.toString(), thinking.toString(), "", tokens, stop, first, System.currentTimeMillis() - started)

    private fun failed(error: String, started: Long) =
        Reply(false, "", "", error, 0, "error", 0, System.currentTimeMillis() - started)
}
