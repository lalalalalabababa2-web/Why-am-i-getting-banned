package app.offlineai.chat.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A picture, a sound or a video sent with a message, copied into the app's own storage. A video
 * is kept as a few frames (pictures), each with the time it was taken from.
 */
class Attachment(
    val kind: String,                       // "image", "video", "audio" or "file" (its readable text in files[0])
    val files: List<String>,                // absolute paths; a video's frames in order
    val labels: List<String> = emptyList(), // per file: a video frame's time, e.g. "[0m4.0s]"
    val name: String = "",                  // what it was called on the phone
    val durationMs: Long = 0,
) {
    /** A picture to show for it: the picture itself, or a video's first frame. */
    val preview: String? get() = if (kind == "audio" || kind == "file") null else files.firstOrNull()

    fun toJson(): JSONObject = JSONObject()
        .put("kind", kind).put("files", JSONArray(files)).put("labels", JSONArray(labels))
        .put("name", name).put("duration_ms", durationMs)

    companion object {
        fun fromJson(j: JSONObject): Attachment {
            val files = j.optJSONArray("files") ?: JSONArray()
            val labels = j.optJSONArray("labels") ?: JSONArray()
            return Attachment(
                kind = j.optString("kind", "image"),
                files = (0 until files.length()).map { files.getString(it) },
                labels = (0 until labels.length()).map { labels.getString(it) },
                name = j.optString("name"),
                durationMs = j.optLong("duration_ms"),
            )
        }
    }
}

/** One version of a reply: Write again keeps the earlier ones, to flip back to. */
data class Version(val content: String, val reasoning: String, val stats: String, val model: String, val team: Int) {
    fun toJson(): JSONObject = JSONObject().put("content", content).put("reasoning", reasoning).put("stats", stats)
        .put("model", model).put("team", team)

    companion object {
        fun fromJson(j: JSONObject) = Version(j.optString("content"), j.optString("reasoning"), j.optString("stats"),
            j.optString("model"), j.optInt("team"))
    }
}

class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: String,               // user or assistant
    var content: String,
    var reasoning: String = "",
    var stats: String = "",
    var error: Boolean = false,
    var model: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val attachments: List<Attachment> = emptyList(),
    /** Still being written when last saved: if the app is closed meanwhile, this is what was kept. */
    var partial: Boolean = false,
    /** A team reply: written from this many separate answers, which are in [reasoning] (0: an ordinary reply). */
    var team: Int = 0,
    /** A character's opening line: shown, but not sent to the model (the character's prompt says it). */
    val greeting: Boolean = false,
    /**
     * Every version of this reply when it was written again (empty: only ever one), with [shown]
     * the one in [content] and the other fields, which is what the conversation goes on from.
     */
    val versions: MutableList<Version> = mutableListOf(),
    var shown: Int = 0,
    /** Your message was searched on the web: what the search gave the model (in front of the message). */
    var web: String = "",
    /** The pages [web] came from, numbered [1], [2]... as the model cites them. */
    var sources: List<WebSource> = emptyList(),
    /** Why a web search for this message gave nothing (offline, blocked...), shown under it. */
    var webError: String = "",
    /** How many websites the search read for this message (0: not known, an older chat). */
    var webRead: Int = 0,
) {
    /** This reply as it stands now, as a version. */
    fun asVersion() = Version(content, reasoning, stats, model, team)

    /** Writes what is shown back into its place among the versions (after it changed, by Continue say). */
    fun syncVersion() {
        if (shown in versions.indices) versions[shown] = asVersion()
    }

    /** Shows version [i]. */
    fun show(i: Int) {
        if (i !in versions.indices) return
        syncVersion()
        shown = i
        val v = versions[i]
        content = v.content
        reasoning = v.reasoning
        stats = v.stats
        model = v.model
        team = v.team
        error = false
    }

    fun toJson(): JSONObject {
        val j = JSONObject()
            .put("id", id).put("role", role).put("content", content).put("reasoning", reasoning)
            .put("stats", stats).put("error", error).put("model", model).put("created_at", createdAt)
        if (partial) j.put("partial", true)
        if (team > 0) j.put("team", team)
        if (greeting) j.put("greeting", true)
        if (versions.isNotEmpty()) {
            j.put("versions", JSONArray().apply { versions.forEach { put(it.toJson()) } }).put("shown", shown)
        }
        if (attachments.isNotEmpty()) j.put("attachments", JSONArray().apply { attachments.forEach { put(it.toJson()) } })
        if (web.isNotEmpty()) j.put("web", web)
        if (sources.isNotEmpty()) {
            j.put("sources", JSONArray().apply { sources.forEach { put(JSONObject().put("title", it.title).put("url", it.url)) } })
        }
        if (webError.isNotEmpty()) j.put("web_error", webError)
        if (webRead > 0) j.put("web_read", webRead)
        return j
    }

    companion object {
        fun fromJson(j: JSONObject): ChatMessage {
            val att = j.optJSONArray("attachments")
            return ChatMessage(
                id = j.optString("id", UUID.randomUUID().toString()),
                role = j.optString("role", "user"),
                content = j.optString("content"),
                reasoning = j.optString("reasoning"),
                stats = j.optString("stats"),
                error = j.optBoolean("error"),
                model = j.optString("model"),
                createdAt = j.optLong("created_at", System.currentTimeMillis()),
                attachments = if (att == null) emptyList() else (0 until att.length()).mapNotNull {
                    runCatching { Attachment.fromJson(att.getJSONObject(it)) }.getOrNull()
                },
                partial = j.optBoolean("partial"),
                team = j.optInt("team"),
                greeting = j.optBoolean("greeting"),
                versions = j.optJSONArray("versions")?.let { a ->
                    (0 until a.length()).mapNotNull { runCatching { Version.fromJson(a.getJSONObject(it)) }.getOrNull() }.toMutableList()
                } ?: mutableListOf(),
                shown = j.optInt("shown"),
                web = j.optString("web"),
                sources = j.optJSONArray("sources")?.let { a ->
                    (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { WebSource(it.optString("title"), it.optString("url")) } }
                } ?: emptyList(),
                webError = j.optString("web_error"),
                webRead = j.optInt("web_read"),
            )
        }
    }
}

class Conversation(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis(),
    val messages: MutableList<ChatMessage> = mutableListOf(),
    /** A chat with a character: its name, and the system prompt it brings (in place of the one in Settings). */
    val characterName: String = "",
    val characterPrompt: String = "",
) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        messages.forEach { arr.put(it.toJson()) }
        val j = JSONObject().put("id", id).put("title", title).put("created_at", createdAt)
            .put("updated_at", updatedAt).put("messages", arr)
        if (characterName.isNotEmpty()) j.put("character_name", characterName).put("character_prompt", characterPrompt)
        return j
    }

    companion object {
        fun fromJson(j: JSONObject): Conversation {
            val updated = j.optLong("updated_at")
            val c = Conversation(
                id = j.getString("id"),
                title = j.optString("title"),
                // the date models are told the chat is from: fixed, or their prompt would change with the day
                createdAt = j.optLong("created_at").takeIf { it > 0 } ?: updated.takeIf { it > 0 } ?: System.currentTimeMillis(),
                updatedAt = updated,
                characterName = j.optString("character_name"),
                characterPrompt = j.optString("character_prompt"),
            )
            val arr = j.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until arr.length()) c.messages.add(ChatMessage.fromJson(arr.getJSONObject(i)))
            return c
        }
    }
}

data class ChatSummary(val id: String, val title: String, val updatedAt: Long, val count: Int)

/** Conversations, one JSON file each, in the app's private storage. */
class ChatStore(context: Context, private val crypto: DataCrypto) {
    private val dir = File(context.filesDir, "chats").apply { mkdirs() }
    private val media = File(context.filesDir, "media")

    /** Where the pictures, sounds and video frames of one conversation are kept. */
    fun mediaDir(chatId: String): File = File(media, chatId).apply { mkdirs() }
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "chat-io") }

    /** Writes a conversation and waits until it is written (after any saves still waiting). */
    fun save(c: Conversation) {
        saveAsync(c)
        flush()
    }

    /**
     * Saves without blocking the screen: the conversation is turned into text here (so later
     * changes cannot tear it) and written on a background thread, in order.
     */
    fun saveAsync(c: Conversation) {
        val id = c.id
        if (c.messages.isEmpty()) {
            // Emptied (its only message taken back to edit, or deleted): an empty chat is not kept.
            // Its old file has to go too, or the chat comes back with those messages, pointing at
            // attachment files that were deleted meanwhile.
            io.execute { File(dir, "$id.json").delete() }
            return
        }
        c.updatedAt = System.currentTimeMillis()
        val text = c.toJson().toString()
        io.execute { write(id, text) }
    }

    /** Waits for the saves already handed to the writing thread. */
    private fun flush() {
        try {
            io.submit {}.get(10, TimeUnit.SECONDS)
        } catch (e: Exception) {
            // a write that hangs this long is not worth freezing the screen for
        }
    }

    /** One writer at a time: two writes of one chat would share its temporary file. */
    @Synchronized
    private fun write(id: String, text: String) {
        try {
            val tmp = File(dir, "$id.json.tmp")
            tmp.writeBytes(crypto.seal(text))
            if (!tmp.renameTo(File(dir, "$id.json"))) tmp.delete()
        } catch (e: Exception) {
            // storage full or unavailable: keep going; the conversation is still on screen
        }
    }

    fun load(id: String): Conversation? = try {
        Conversation.fromJson(JSONObject(read(File(dir, "$id.json"))))
    } catch (e: Exception) {
        null
    }

    /** A chat file's text: encrypted (DataCrypto), or plain from before encryption came in. */
    private fun read(f: File): String = crypto.open(f.readBytes())

    /**
     * Encrypts the chats saved before encryption came in (once, in the background; each is also
     * encrypted the next time it is saved anyway).
     */
    fun encryptOldChats() {
        if (!crypto.enabled) return
        io.execute {
            for (f in dir.listFiles { x -> x.name.endsWith(".json") } ?: emptyArray()) {
                try {
                    val bytes = f.readBytes()
                    if (crypto.isSealed(bytes)) continue
                    write(f.name.removeSuffix(".json"), String(bytes, Charsets.UTF_8))
                } catch (e: Exception) {
                }
            }
        }
    }

    /**
     * What the chat list and search need from one file, kept while the file is unchanged: opening
     * the list or typing a search used to read and parse every chat again, every time.
     */
    private class Indexed(val modified: Long, val length: Long, val summary: ChatSummary, val text: String)
    private val index = HashMap<String, Indexed>()

    /** The summaries and searchable text of every chat, re-reading only files that changed. */
    private fun indexed(): List<Indexed> = synchronized(index) {
        val files = dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()
        val seen = HashSet<String>()
        val out = ArrayList<Indexed>(files.size)
        for (f in files) {
            seen += f.name
            val modified = f.lastModified()
            val length = f.length()
            val cached = index[f.name]
            if (cached != null && cached.modified == modified && cached.length == length) {
                out += cached
                continue
            }
            try {
                val c = Conversation.fromJson(JSONObject(read(f)))
                val text = buildString {
                    append(c.title.lowercase()).append('\n')
                    for (m in c.messages) append(m.content.lowercase()).append('\n')
                }
                val entry = Indexed(modified, length, ChatSummary(c.id, c.title, c.updatedAt, c.messages.size), text)
                index[f.name] = entry
                out += entry
            } catch (e: Exception) {
                index.remove(f.name)
            }
        }
        index.keys.retainAll(seen)
        out
    }

    fun list(): List<ChatSummary> = indexed().map { it.summary }.sortedByDescending { it.updatedAt }

    /** Conversations whose title or any message contains [query] (ignoring case). */
    fun search(query: String): List<ChatSummary> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return list()
        return indexed().filter { q in it.text }.map { it.summary }.sortedByDescending { it.updatedAt }
    }

    /** Renames a conversation that is not open (the open one is renamed in memory and saved). */
    fun rename(id: String, title: String) {
        flush()
        val c = load(id) ?: return
        c.title = title
        write(id, c.toJson().toString())
    }

    /** Deletes a conversation and its files; a save still waiting is written first, not after. */
    fun delete(id: String) {
        flush()
        File(dir, "$id.json").delete()
        File(media, id).deleteRecursively()
    }

    fun deleteAll() {
        flush()
        dir.listFiles()?.forEach { it.delete() }
        media.deleteRecursively()
    }

    /**
     * Removes the files of attachments no longer in conversation [chatId]. Only files in that
     * conversation's own folder: an imported copy of a chat names the files of the original.
     */
    fun deleteFiles(chatId: String, attachments: List<Attachment>) {
        val own = runCatching { File(media, chatId).canonicalPath + File.separator }.getOrNull() ?: return
        for (path in attachments.flatMap { it.files }) {
            runCatching {
                val f = File(path)
                if (f.canonicalPath.startsWith(own)) f.delete()
            }
        }
    }

    /** All conversations as one JSON document, for a backup. */
    fun exportAll(): String {
        val arr = JSONArray()
        list().forEach { s -> load(s.id)?.let { arr.put(it.toJson()) } }
        return JSONObject().put("app", "offline-ai").put("version", 1).put("chats", arr).toString(2)
    }

    /**
     * Reads a backup (or a single exported conversation). Conversations already here are kept;
     * an imported one with the same id gets a new id. Returns how many were added.
     */
    fun importJson(text: String): Int {
        val root = text.trim()
        val items = mutableListOf<JSONObject>()
        if (root.startsWith("[")) {
            val arr = JSONArray(root)
            for (i in 0 until arr.length()) items += arr.getJSONObject(i)
        } else {
            val o = JSONObject(root)
            val arr = o.optJSONArray("chats")
            if (arr != null) {
                for (i in 0 until arr.length()) items += arr.getJSONObject(i)
            } else {
                items += o
            }
        }
        var added = 0
        for (o in items) {
            val c = try {
                Conversation.fromJson(o)
            } catch (e: Exception) {
                continue
            }
            // the id names its file: one that could point elsewhere, or is taken, gets a new one
            val id = if (!SAFE_ID.matches(c.id) || File(dir, "${c.id}.json").exists()) UUID.randomUUID().toString() else c.id
            val copy = Conversation(id, c.title, c.createdAt, c.updatedAt, c.messages, c.characterName, c.characterPrompt)
            write(id, copy.toJson().toString())
            added++
        }
        return added
    }

    companion object {
        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")

        /** One conversation as Markdown, for reading or sharing. */
        fun toMarkdown(c: Conversation): String = buildString {
            append("# ").append(c.title.ifBlank { "Chat" }).append("\n\n")
            for (m in c.messages) {
                if (m.error) continue
                append(if (m.role == "user") "**You:**\n\n" else "**${m.model.ifBlank { "AI" }}:**\n\n")
                for (a in m.attachments) {
                    val what = when (a.kind) { "video" -> "video"; "audio" -> "sound"; else -> "picture" }
                    append("_(").append(what).append(if (a.name.isNotBlank()) ": ${a.name}" else "").append(")_\n\n")
                }
                append(m.content.trim()).append("\n\n")
            }
        }
    }
}
