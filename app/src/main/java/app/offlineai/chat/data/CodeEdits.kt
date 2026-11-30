package app.offlineai.chat.data

/**
 * Changing code without writing it all again: when you ask for a change to code in the chat
 * ("fix the crash", "add a score"), the model is asked for only the changes, as SEARCH/REPLACE
 * blocks, and they are put into the code here. A few lines instead of the whole file: on a phone,
 * writing is the slow part, so a change to a 200-line file comes back in seconds.
 */
object CodeEdits {
    /** A fenced code block: its language (may be empty) and its code. */
    data class Code(val lang: String, val code: String)

    /** One change: the lines to find, and what goes there instead (an empty [search] adds at the end). */
    data class Block(val search: String, val replace: String)

    /** The code put together again, and how many changes went in. */
    data class Result(val content: String, val changes: Int)

    private val FENCE = Regex("```([\\w+#.-]*)[^\\n]*\\n(.*?)\\n```", RegexOption.DOT_MATCHES_ALL)

    /** The biggest code block in [text], or null. */
    fun biggestCode(text: String): Code? =
        FENCE.findAll(text).map { Code(it.groupValues[1], it.groupValues[2]) }.filter { it.code.isNotBlank() }
            .maxByOrNull { it.code.length }

    private val CHANGE = Regex(
        "(?i)\\b(fix|fixes|change|edit|update|modify|add|adds|remove|delete|rename|replace|refactor|improve|optimi[sz]e|" +
            "convert|move|swap|instead|tweak|adjust|make (it|the|this|that|them)|can you make|clean up|speed up|" +
            "it (crashes|errors|fails|doesn'?t|does not|won'?t)|error|bug|broken|not working)\\b",
    )

    /** A message that asks for a change to code that is already there, not for new code. */
    fun asksForChange(message: String): Boolean {
        val t = message.trim()
        if (t.length > 1500) return false
        return CHANGE.containsMatchIn(t) && !Regex("(?i)^(write|make|create|build|generate) (a|an|me a|me an) (new|different) ").containsMatchIn(t)
    }

    /**
     * What the change asked for in [userText] is made to: the code in that message itself, else
     * the biggest code block of [previousReply]; null when there is none or it is too small to
     * be worth it (a few lines are as quick to write out).
     */
    fun baseFor(userText: String, previousReply: String?): Code? {
        if (!asksForChange(FENCE.replace(userText, " "))) return null
        val code = biggestCode(userText) ?: previousReply?.let { biggestCode(it) } ?: return null
        return if (code.code.lines().size >= 12) code else null
    }

    /** What the model is told, after your message, when it is to change [base]. */
    fun instruction(base: Code, inMessage: Boolean): String {
        val where = if (inMessage) "in this message" else "in your last reply"
        return "\n\n(The code to change is the ${base.lang.ifBlank { "code" }} block $where. Do not write it all again: reply " +
            "with only the changes, each one in this form:\n" +
            "<<<<<<< SEARCH\nlines copied exactly from that code\n=======\nthe lines that go there instead\n>>>>>>> REPLACE\n" +
            "Copy enough lines in SEARCH to find the place. To add code at the end, leave SEARCH empty. After the " +
            "changes, say in one or two lines what you changed.)"
    }

    private val BLOCK = Regex(
        "<{5,9}\\s*SEARCH[^\\n]*\\n(.*?)\\n?={5,9}[^\\n]*\\n(.*?)\\n?>{5,9}\\s*REPLACE[^\\n]*",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** The changes in a reply. */
    fun parse(reply: String): List<Block> =
        BLOCK.findAll(reply).map { Block(it.groupValues[1].trimEnd('\n'), it.groupValues[2].trimEnd('\n')) }.toList()

    /** [code] with [blocks] put in; null when one of them cannot be found in it. */
    fun apply(code: String, blocks: List<Block>): String? {
        var out = code
        for (b in blocks) {
            out = when {
                b.search.isBlank() -> out.trimEnd('\n') + "\n" + b.replace
                out.contains(b.search) -> out.replaceFirst(b.search, b.replace)
                else -> byLines(out, b) ?: return null
            }
        }
        return out
    }

    /** The search found line by line with its spaces at the ends ignored (models re-indent what they copy). */
    private fun byLines(code: String, b: Block): String? {
        val lines = code.split('\n')
        val want = b.search.split('\n').map { it.trim() }.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
        if (want.isEmpty()) return null
        for (i in 0..lines.size - want.size) {
            if ((want.indices).all { lines[i + it].trim() == want[it] }) {
                // the replacement keeps the found lines' indentation when it lost its own
                val indent = lines[i].takeWhile { it == ' ' || it == '\t' }
                val repl = b.replace.split('\n')
                val keep = if (repl.firstOrNull()?.startsWith(indent) == true || indent.isEmpty()) repl else repl.map { if (it.isBlank()) it else indent + it }
                return (lines.subList(0, i) + keep + lines.subList(i + want.size, lines.size)).joinToString("\n")
            }
        }
        return null
    }

    /**
     * The reply as shown: what it says about the changes, then the whole changed code, or null
     * when it has no changes or one of them could not be placed (it is then left as written).
     */
    fun rebuild(base: Code, reply: String): Result? {
        val blocks = parse(reply)
        if (blocks.isEmpty()) return null
        val code = apply(base.code, blocks) ?: return null
        // the words around the changes: without the blocks and the fences that only held them
        val words = BLOCK.replace(reply, "").replace(Regex("```[\\w+#.-]*\\s*```"), "")
            .replace(Regex("\\n{3,}"), "\n\n").trim()
        val content = (if (words.isNotEmpty()) "$words\n\n" else "") + "```${base.lang}\n$code\n```"
        return Result(content, blocks.size)
    }

    /** "1 place", "3 places". */
    fun places(n: Int): String = if (n == 1) "1 place" else "$n places"
}
