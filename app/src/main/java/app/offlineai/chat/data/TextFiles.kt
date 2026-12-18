package app.offlineai.chat.data

import java.io.File
import java.util.Locale

/**
 * Plain files read as text: text in any of the usual encodings, RTF documents, Jupyter notebooks and
 * tar archives. Nothing here needs Android, so it is checked off the phone too.
 */
object TextFiles {
    /** Characters of a file's text kept (as FileImport keeps). */
    const val MAX_TEXT = 200_000

    val TEXT_EXT = listOf(".txt", ".md", ".json", ".xml", ".html", ".htm", ".css", ".js", ".ts", ".kt", ".java", ".py",
        ".c", ".h", ".cpp", ".hpp", ".cs", ".go", ".rs", ".rb", ".php", ".lua", ".sh", ".gradle", ".kts", ".yml", ".yaml", ".toml",
        ".ini", ".cfg", ".csv", ".sql", ".swift", ".gd", ".properties", ".log", ".tsx", ".jsx", ".mjs", ".cjs", ".vue", ".svelte",
        ".dart", ".scala", ".m", ".mm", ".cc", ".cxx", ".hh", ".zig", ".nim", ".r", ".pl", ".pm", ".ex", ".exs", ".erl", ".hs",
        ".clj", ".fs", ".vb", ".bat", ".cmd", ".ps1", ".cmake", ".mk", ".glsl", ".hlsl", ".shader", ".wgsl", ".smali", ".tsv",
        ".rst", ".tex", ".srt", ".vtt", ".env", ".conf", ".gitignore", ".dockerfile", ".proto", ".graphql", ".luau", ".json5", ".svg")

    private fun size(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(Locale.ROOT, "%.2f GB", bytes / 1e9)
        bytes >= 1_000_000L -> String.format(Locale.ROOT, "%.0f MB", bytes / 1e6)
        bytes >= 1_000L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1e3)
        else -> "$bytes B"
    }

    /** Text, not a binary: valid UTF-8 in its first 64 KB, and next to no control characters. */
    fun looksLikeUtf8(f: File): Boolean {
        val b = f.inputStream().use { input -> ByteArray(65_536).let { buf -> val n = input.read(buf); if (n <= 0) ByteArray(0) else buf.copyOf(n) } }
        if (b.isEmpty()) return true
        var control = 0
        for (x in b) {
            val c = x.toInt() and 0xFF
            if (c == 0) return false
            if (c < 0x20 && c != 0x09 && c != 0x0A && c != 0x0D && c != 0x0C) control++
        }
        if (control * 100 > b.size) return false
        val decoder = Charsets.UTF_8.newDecoder()
        return runCatching { decoder.decode(java.nio.ByteBuffer.wrap(b, 0, (b.size - 4).coerceAtLeast(0))) }.isSuccess
    }

    /**
     * A text file's text, whatever it was saved as: UTF-8, UTF-16 (with or without its mark, as Windows
     * Notepad and Excel save it), or an older one-byte encoding (Windows-1252); null for a binary file.
     */
    fun textOf(f: File): String? {
        val b = f.inputStream().use { input -> ByteArray(65_536).let { buf -> val n = input.read(buf); if (n <= 0) ByteArray(0) else buf.copyOf(n) } }
        if (b.isEmpty()) return ""
        val u = { i: Int -> b[i].toInt() and 0xFF }
        val utf16 = when {
            b.size >= 2 && u(0) == 0xFF && u(1) == 0xFE -> Charsets.UTF_16LE
            b.size >= 2 && u(0) == 0xFE && u(1) == 0xFF -> Charsets.UTF_16BE
            else -> {
                // no mark: ASCII letters in UTF-16 have a zero byte next to every one of them
                val pairs = b.size / 2
                if (pairs < 8) null else {
                    var lowZero = 0
                    var highZero = 0
                    for (i in 0 until pairs) {
                        if (b[2 * i].toInt() == 0) lowZero++
                        if (b[2 * i + 1].toInt() == 0) highZero++
                    }
                    when {
                        highZero * 10 >= pairs * 7 && lowZero * 10 <= pairs -> Charsets.UTF_16LE
                        lowZero * 10 >= pairs * 7 && highZero * 10 <= pairs -> Charsets.UTF_16BE
                        else -> null
                    }
                }
            }
        }
        if (utf16 != null) {
            val text = String(f.inputStream().use { readAtMost(it, MAX_TEXT * 2L + 2) }, utf16).removePrefix("\uFEFF")
            // a binary of small 16-bit numbers has the same zeros: real text decodes to next to no control characters
            val sample = text.take(20_000)
            val bad = sample.count { (it < ' ' && it != '\t' && it != '\n' && it != '\r' && it != '\u000C') || it == '\uFFFD' || it in '\uD800'..'\uDFFF' }
            return if (bad * 50 > sample.length.coerceAtLeast(1)) null else text
        }
        if (looksLikeUtf8(f)) return f.inputStream().use { readAtMost(it, MAX_TEXT * 4L) }.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        // not UTF-8, yet no zero bytes and next to no control characters: an older one-byte encoding
        var odd = 0
        for (x in b) {
            val c = x.toInt() and 0xFF
            if (c == 0) return null
            if (c < 0x20 && c != 0x09 && c != 0x0A && c != 0x0D && c != 0x0C) odd++
            if (c in 0x81..0x9F && c != 0x8A && c != 0x8C && c != 0x8E && c != 0x9A && c != 0x9C && c != 0x9E && c != 0x9F) odd++
        }
        if (odd * 100 > b.size) return null
        return f.inputStream().use { readAtMost(it, MAX_TEXT.toLong()) }.toString(charset("windows-1252"))
    }

    private fun readAtMost(input: java.io.InputStream, max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (total < max) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), max - total).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    /** Text as a model reads it best: an RTF document's words, a notebook's cells, anything else as it is. */
    internal fun readable(lowName: String, t: String): String = when {
        t.trimStart().startsWith("{\\rtf") -> "Its text:\n" + rtf(t)
        lowName.endsWith(".ipynb") -> notebook(t) ?: t
        else -> t
    }

    /** An RTF document's words: groups such as its font and colour tables left out, paragraphs kept, \\'e9 and \\u233 turned into their letters. */
    internal fun rtf(src: String): String {
        val out = StringBuilder()
        var i = 0
        var depth = 0
        var skipFrom = -1  // the depth of a group whose text is not words (fonts, colours, pictures…)
        val skipWords = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer", "listtable",
            "listoverridetable", "rsidtbl", "generator", "xmlnstbl", "themedata", "colorschememapping", "latentstyles", "datastore", "object")
        var ucSkip = 1
        var pendingSkip = 0
        fun emit(c: Char) { if (skipFrom < 0) out.append(c) }
        while (i < src.length) {
            val c = src[i]
            when {
                c == '{' -> { depth++; i++ }
                c == '}' -> { if (skipFrom == depth) skipFrom = -1; depth--; i++ }
                c == '\\' && i + 1 < src.length -> {
                    val n = src[i + 1]
                    when {
                        n == '\\' || n == '{' || n == '}' -> { emit(n); i += 2 }
                        n == '\'' && i + 3 < src.length -> {
                            if (pendingSkip > 0) pendingSkip-- else src.substring(i + 2, i + 4).toIntOrNull(16)?.let { v ->
                                emit(byteArrayOf(v.toByte()).toString(charset("windows-1252"))[0])
                            }
                            i += 4
                        }
                        n == '*' -> { if (skipFrom < 0) skipFrom = depth; i += 2 }
                        n == '~' -> { emit(' '); i += 2 }
                        n == '-' || n == '_' -> { if (n == '_') emit('-'); i += 2 }
                        n.isLetter() -> {
                            var j = i + 1
                            while (j < src.length && src[j].isLetter()) j++
                            val word = src.substring(i + 1, j)
                            var k = j
                            if (k < src.length && (src[k] == '-' || src[k].isDigit())) {
                                k++
                                while (k < src.length && src[k].isDigit()) k++
                            }
                            val arg = src.substring(j, k).toIntOrNull()
                            if (k < src.length && src[k] == ' ') k++
                            when (word) {
                                "par", "line", "row", "sect", "page" -> emit('\n')
                                "tab", "cell" -> emit('\t')
                                "emdash" -> emit('—')
                                "endash" -> emit('–')
                                "bullet" -> emit('•')
                                "lquote", "rquote" -> emit('\'')
                                "ldblquote", "rdblquote" -> emit('"')
                                "uc" -> ucSkip = arg ?: 1
                                "u" -> if (arg != null) {
                                    emit((if (arg < 0) arg + 65536 else arg).toChar())
                                    pendingSkip = ucSkip
                                }
                                else -> if (word in skipWords && skipFrom < 0) skipFrom = depth
                            }
                            i = k
                        }
                        else -> i += 2
                    }
                }
                c == '\r' || c == '\n' -> i++
                else -> {
                    if (pendingSkip > 0) pendingSkip-- else emit(c)
                    i++
                }
            }
        }
        return out.toString().replace(Regex("[ \\t]+\n"), "\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** A Jupyter notebook's cells, in order, each marked as code or text; null if it is not one. */
    internal fun notebook(t: String): String? = runCatching {
        val cells = org.json.JSONObject(t).getJSONArray("cells")
        val sb = StringBuilder("A Jupyter notebook with ${cells.length()} cells:")
        for (i in 0 until cells.length()) {
            val c = cells.getJSONObject(i)
            val src = c.opt("source").let { s ->
                if (s is org.json.JSONArray) (0 until s.length()).joinToString("") { s.optString(it) } else s?.toString() ?: ""
            }
            sb.append("\n\n--- ").append(c.optString("cell_type", "cell")).append(" cell ").append(i + 1).append(" ---\n").append(src.trimEnd())
            if (sb.length > MAX_TEXT) break
        }
        sb.toString()
    }.getOrNull()

    /** A tar archive: its header's checksum adds up (ustar, GNU and the old kind alike). */
    fun isTar(f: File): Boolean = runCatching {
        val h = f.inputStream().use { val b = ByteArray(512); if (it.read(b) != 512) return false; b }
        tarChecksumOk(h) && h.copyOfRange(0, 100).any { it.toInt() != 0 }
    }.getOrDefault(false)

    private fun tarChecksumOk(h: ByteArray): Boolean {
        val stored = octal(h, 148, 8) ?: return false
        var sum = 0L
        for (i in 0 until 512) sum += if (i in 148 until 156) 32 else (h[i].toInt() and 0xFF)
        return sum == stored
    }

    private fun octal(h: ByteArray, at: Int, len: Int): Long? {
        val s = String(h, at, len, Charsets.US_ASCII).trim { it == ' ' || it == '\u0000' }
        return if (s.isEmpty()) 0L else s.toLongOrNull(8)
    }

    private fun cString(h: ByteArray, at: Int, len: Int): String {
        var end = at
        while (end < at + len && h[end].toInt() != 0) end++
        return String(h, at, end - at, Charsets.UTF_8)
    }

    /** A tar archive's files, with their sizes, and the text of its small text files (as for a ZIP). */
    internal fun tar(f: File): String = runCatching {
        data class E(val name: String, val size: Long)
        val entries = ArrayList<E>()
        val texts = StringBuilder()
        var budget = MAX_TEXT / 2
        java.io.DataInputStream(f.inputStream().buffered()).use { input ->
            val h = ByteArray(512)
            var longName: String? = null
            while (entries.size < 100_000) {
                try { input.readFully(h) } catch (e: java.io.EOFException) { break }
                if (h.all { it.toInt() == 0 }) break
                if (!tarChecksumOk(h)) break
                val size = octal(h, 124, 12) ?: break
                val type = h[156].toInt().toChar()
                val ustar = String(h, 257, 5, Charsets.US_ASCII) == "ustar"
                val prefix = if (ustar) cString(h, 345, 155) else ""
                val name = longName ?: (if (prefix.isNotEmpty()) "$prefix/" else "") + cString(h, 0, 100)
                longName = null
                val padded = (size + 511) / 512 * 512
                var used = 0L
                if (type == 'L') {
                    val b = ByteArray(size.coerceAtMost(4096).toInt())
                    input.readFully(b)
                    used = b.size.toLong()
                    longName = String(b, Charsets.UTF_8).trimEnd('\u0000')
                } else if (type == 'x') {
                    // a POSIX (pax) header: "len path=…" records, the next file's long name among them
                    val b = ByteArray(size.coerceAtMost(65_536).toInt())
                    input.readFully(b)
                    used = b.size.toLong()
                    longName = String(b, Charsets.UTF_8).lineSequence()
                        .map { it.substringAfter(' ', "") }.firstOrNull { it.startsWith("path=") }?.removePrefix("path=")
                } else if (type == '0' || type == '\u0000' || type == '7') {
                    entries += E(name, size)
                    if (budget > 0 && size in 1..200_000 && TEXT_EXT.any { name.lowercase(Locale.ROOT).endsWith(it) }) {
                        val b = ByteArray(size.toInt())
                        input.readFully(b)
                        used = size
                        val t = b.toString(Charsets.UTF_8).take(budget)
                        texts.append("\n\n--- ").append(name).append(" ---\n").append(t)
                        budget -= t.length
                    }
                }
                var skip = padded - used
                while (skip > 0) {
                    val n = input.skip(skip)
                    if (n <= 0) { if (input.read() < 0) break; skip-- } else skip -= n
                }
            }
        }
        val total = entries.sumOf { it.size }
        val sb = StringBuilder("A tar archive. Inside: ${entries.size} files, ${size(total)}.")
        sb.append("\nFiles (biggest first):")
        for (e in entries.sortedByDescending { it.size }.take(60)) sb.append("\n  ").append(e.name).append("  ").append(size(e.size))
        if (entries.size > 60) sb.append("\n  … and ${entries.size - 60} more")
        sb.append(texts)
        sb.toString()
    }.getOrElse { "A tar archive that could not be read (${it.message})." }

}
