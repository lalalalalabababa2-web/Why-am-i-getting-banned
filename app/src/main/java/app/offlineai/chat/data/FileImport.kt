package app.offlineai.chat.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile

/**
 * Any file attached to a message, turned into what a model can read: the text of text and code
 * files; for archives (ZIP, APK, JAR…) what is inside and the text of their small text files; for
 * an app (APK) its name, package, version and permissions too; for Word, Excel, PowerPoint and
 * EPUB files their words; for anything else its type, size and the readable strings in it. A PDF
 * becomes pictures of its pages instead (see [pdf]): Android reads no PDF text, but models that see
 * pictures, and Gemini, read the pages. All on the phone; nothing is sent anywhere.
 */
object FileImport {
    /** Characters of a file's text kept with the message (the model is given as much as fits). */
    private const val MAX_TEXT = 200_000
    /** Bytes of a file copied to read it (bigger files are read only in part). */
    private const val MAX_COPY = 300L * 1024 * 1024

    fun isPdf(name: String, mime: String?): Boolean =
        mime == "application/pdf" || name.lowercase(Locale.ROOT).endsWith(".pdf")

    /** A file as an attachment of kind "file": its readable form in a text file in [dir]. */
    fun file(context: Context, uri: Uri, dir: File): Attachment {
        val name = MediaImport.displayName(context, uri).ifBlank { "file" }
        val mime = context.contentResolver.getType(uri)
        dir.mkdirs()
        val copy = File(dir, "${UUID.randomUUID()}.bin")
        val size = context.contentResolver.openInputStream(uri)?.use { input ->
            copy.outputStream().use { out -> copyAtMost(input, out, MAX_COPY) }
        } ?: throw IllegalStateException("The file could not be opened.")
        val text = try {
            describe(context, copy, name, mime, size)
        } finally {
            copy.delete()
        }
        val out = File(dir, "${UUID.randomUUID()}.txt")
        out.writeText(text.take(MAX_TEXT))
        return Attachment(kind = "file", files = listOf(out.absolutePath), labels = listOf(typeLabel(name, mime)), name = name)
    }

    /** A PDF's first [maxPages] pages as pictures ([maxSide] pixels on their long side), like photos. */
    fun pdf(context: Context, uri: Uri, dir: File, maxSide: Int, maxPages: Int = 8): Attachment {
        val name = MediaImport.displayName(context, uri).ifBlank { "document.pdf" }
        dir.mkdirs()
        val files = ArrayList<String>()
        val labels = ArrayList<String>()
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("The PDF could not be opened.")
        pfd.use { fd ->
            PdfRenderer(fd).use { r ->
                val n = r.pageCount
                for (i in 0 until minOf(n, maxPages)) {
                    r.openPage(i).use { page ->
                        val scale = maxSide.toFloat() / maxOf(page.width, page.height)
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val f = File(dir, "${UUID.randomUUID()}.jpg")
                        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                        bmp.recycle()
                        files += f.absolutePath
                        labels += "(page ${i + 1} of $n of $name)"
                    }
                }
            }
        }
        if (files.isEmpty()) throw IllegalStateException("The PDF has no pages.")
        return Attachment(kind = "image", files = files, labels = labels, name = name)
    }

    /**
     * A PDF that has its words in it (not a scan), as text: every page, so a model that sees no pictures reads it
     * too, and a long one is read whole instead of its first pages. Android reads PDF text from version 15 on;
     * null before that, or when the pages hold too few words (a scan: read as pictures instead).
     */
    fun pdfText(context: Context, uri: Uri, dir: File, maxPages: Int = 400): Attachment? {
        if (android.os.Build.VERSION.SDK_INT < 35) return null
        val name = MediaImport.displayName(context, uri).ifBlank { "document.pdf" }
        val text = readPdfText(context, uri, maxPages) ?: return null
        dir.mkdirs()
        val out = File(dir, "${UUID.randomUUID()}.txt")
        out.writeText(text.take(MAX_TEXT))
        return Attachment(kind = "file", files = listOf(out.absolutePath), labels = listOf("PDF"), name = name)
    }

    @android.annotation.SuppressLint("NewApi")
    private fun readPdfText(context: Context, uri: Uri, maxPages: Int): String? {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        return pfd.use { fd ->
            PdfRenderer(fd).use { r ->
                val n = r.pageCount
                val sb = StringBuilder()
                var words = 0
                val pages = minOf(n, maxPages)
                for (i in 0 until pages) {
                    if (sb.length > MAX_TEXT) break
                    val t = r.openPage(i).use { page -> page.textContents.joinToString("\n") { it.text } }.trim()
                    words += t.length
                    sb.append(if (i == 0) "" else "\n\n").append("--- page ").append(i + 1).append(" of ").append(n).append(" ---\n").append(t)
                }
                // a scan has no words, or only a stamp's: its pictures say more
                if (pages == 0 || words < 40 * pages) null
                else "File: ${MediaImport.displayName(context, uri)} (a PDF of $n pages" +
                    (if (n > pages) ", the first $pages read" else "") + ")\n\n" + sb
            }
        }
    }

    private fun copyAtMost(input: java.io.InputStream, out: java.io.OutputStream, max: Long): Long {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total <= max) out.write(buf, 0, n)
        }
        return total
    }

    /** "APK", "ZIP", "TXT"…: shown on its tile. */
    fun typeLabel(name: String, mime: String?): String {
        val ext = name.substringAfterLast('.', "").uppercase(Locale.ROOT)
        return when {
            ext.isNotEmpty() && ext.length <= 5 -> ext
            mime != null && mime.contains('/') -> mime.substringAfter('/').uppercase(Locale.ROOT).take(5)
            else -> "FILE"
        }
    }

    /** What a model reads for the file at [f] (a copy of [name]). */
    fun describe(context: Context?, f: File, name: String, mime: String?, size: Long, depth: Int = 0): String {
        val low = name.lowercase(Locale.ROOT)
        val head = "File: $name (${ModelStore.formatBytes(size)}" + (if (mime != null) ", $mime" else "") + ")"
        val partly = if (size > MAX_COPY) " Only its first ${ModelStore.formatBytes(MAX_COPY)} were read." else ""
        val zip = isZip(f)
        return when {
            zip && context != null && (low.endsWith(".apk") || mime == "application/vnd.android.package-archive") ->
                head + partly + "\n\n" + apk(context, f) + "\n\n" + archive(f, textInside = false)
            zip && (low.endsWith(".docx") || low.endsWith(".xlsx") || low.endsWith(".pptx") || low.endsWith(".odt") ||
                low.endsWith(".ods") || low.endsWith(".odp") || low.endsWith(".epub")) -> head + partly + "\n\n" + office(f)
            zip -> head + partly + "\n\n" + archive(f, textInside = true)
            depth < 2 && isGzip(f) -> head + partly + "\n\n" + gzip(context, f, name, depth)
            TextFiles.isTar(f) -> head + partly + "\n\n" + TextFiles.tar(f)
            else -> TextFiles.textOf(f)?.let { t -> head + partly + "\n\n" + TextFiles.readable(low, t).take(MAX_TEXT) } ?: (head + partly + "\n\n" + binary(f))
        }
    }

    private fun isGzip(f: File): Boolean = runCatching {
        f.inputStream().use { val b = ByteArray(2); it.read(b) == 2 && (b[0].toInt() and 0xFF) == 0x1F && (b[1].toInt() and 0xFF) == 0x8B }
    }.getOrDefault(false)

    /** A gzip file (.gz, .tgz): unpacked next to it, and read as what it holds. */
    private fun gzip(context: Context?, f: File, name: String, depth: Int): String {
        val inner = name.replace(Regex("\\.tgz$", RegexOption.IGNORE_CASE), ".tar").replace(Regex("\\.gz$", RegexOption.IGNORE_CASE), "")
            .ifBlank { "unpacked" }
        val out = File(f.parentFile, f.name + ".unpacked")
        return try {
            // stops at the limit: a small .gz can unpack to far more than the phone has room for
            val size = java.util.zip.GZIPInputStream(f.inputStream().buffered()).use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (total < MAX_COPY) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        total += n
                    }
                    total
                }
            }
            "It is compressed (gzip). Unpacked:\n" + describe(context, out, inner, null, size, depth + 1)
        } catch (e: Exception) {
            "A gzip file that could not be unpacked (${e.message})."
        } finally {
            out.delete()
        }
    }

    private fun isZip(f: File): Boolean = runCatching {
        f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() && b[2].toInt() == 3 && b[3].toInt() == 4 }
    }.getOrDefault(false)

    /** Text, not a binary: valid UTF-8 in its first 64 KB, and next to no control characters. */
    fun looksLikeText(f: File): Boolean = TextFiles.looksLikeUtf8(f)

    /** An app: what Android itself reads from it. */
    private fun apk(context: Context, f: File): String {
        val pm = context.packageManager
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        @Suppress("DEPRECATION")
        val info = runCatching { pm.getPackageArchiveInfo(f.absolutePath, flags) }.getOrNull()
            ?: return "An Android app (APK) Android could not read (damaged, split into parts, or not an APK)."
        val ai = info.applicationInfo
        val label = ai?.let {
            it.sourceDir = f.absolutePath
            it.publicSourceDir = f.absolutePath
            runCatching { pm.getApplicationLabel(it).toString() }.getOrNull()
        }
        @Suppress("DEPRECATION")
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val sb = StringBuilder("An Android app (APK):")
        if (!label.isNullOrBlank()) sb.append("\nName: ").append(label)
        sb.append("\nPackage: ").append(info.packageName)
        sb.append("\nVersion: ").append(info.versionName ?: "?").append(" (code ").append(code).append(")")
        if (ai != null) sb.append("\nRuns on Android API ").append(ai.minSdkVersion).append(" and up; built for API ").append(ai.targetSdkVersion)
        val installed = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
        if (installed != null) sb.append("\nInstalled on this phone: version ").append(installed.versionName)
        val perms = info.requestedPermissions?.toList().orEmpty()
        sb.append("\nPermissions it asks for (").append(perms.size).append("): ")
            .append(if (perms.isEmpty()) "none" else perms.joinToString(", ") { it.removePrefix("android.permission.") })
        sb.append("\nScreens (activities): ").append(info.activities?.size ?: 0)
            .append(", background services: ").append(info.services?.size ?: 0)
            .append(", receivers: ").append(info.receivers?.size ?: 0)
            .append(", content providers: ").append(info.providers?.size ?: 0)
        info.activities?.take(15)?.let { a -> if (a.isNotEmpty()) sb.append("\nSome of its screens: ").append(a.joinToString(", ") { it.name.substringAfterLast('.') }) }
        return sb.toString()
    }

    /** An archive's contents: its files with their sizes, what kind of code it holds, and (text) the text of small text files. */
    private fun archive(f: File, textInside: Boolean): String = runCatching {
        ZipFile(f).use { z ->
            val entries = z.entries().toList().filter { !it.isDirectory }
            val total = entries.sumOf { it.size.coerceAtLeast(0) }
            val sb = StringBuilder("Inside: ${entries.size} files, ${ModelStore.formatBytes(total)} unpacked.")
            val dex = entries.count { it.name.endsWith(".dex") }
            val abis = entries.mapNotNull { e -> Regex("^lib/([^/]+)/").find(e.name)?.groupValues?.get(1) }.distinct()
            val libs = entries.filter { it.name.endsWith(".so") }.map { it.name.substringAfterLast('/') }.distinct()
            if (dex > 0) sb.append("\nCompiled code (DEX): $dex file${if (dex == 1) "" else "s"}")
            if (abis.isNotEmpty()) sb.append("\nNative code for: ${abis.joinToString(", ")}")
            if (libs.isNotEmpty()) sb.append("\nNative libraries: ${libs.take(30).joinToString(", ")}")
            val engines = buildList {
                if (entries.any { it.name.contains("libunity") || it.name.startsWith("assets/bin/Data/") }) add("Unity")
                if (entries.any { it.name.contains("libil2cpp") || it.name.contains("global-metadata.dat") }) add("IL2CPP")
                if (entries.any { it.name.contains("libUE4") || it.name.contains("libUnreal") }) add("Unreal Engine")
                if (entries.any { it.name.contains("libgodot") || it.name.endsWith(".pck") }) add("Godot")
                if (entries.any { it.name.contains("libflutter") }) add("Flutter")
                if (entries.any { it.name.contains("libreactnative") || it.name.contains("index.android.bundle") }) add("React Native")
                if (entries.any { it.name.contains("libmonodroid") || it.name.contains("assemblies/") }) add("Xamarin/.NET")
            }
            if (engines.isNotEmpty()) sb.append("\nBuilt with: ${engines.joinToString(", ")}")
            sb.append("\nFiles (biggest first):")
            for (e in entries.sortedByDescending { it.size }.take(60)) sb.append("\n  ").append(e.name).append("  ").append(ModelStore.formatBytes(e.size.coerceAtLeast(0)))
            if (entries.size > 60) sb.append("\n  … and ${entries.size - 60} more")
            if (textInside) {
                var budget = MAX_TEXT / 2
                for (e in entries.filter { it.size in 1..200_000 && TextFiles.TEXT_EXT.any { x -> it.name.lowercase(Locale.ROOT).endsWith(x) } }.take(40)) {
                    if (budget <= 0) break
                    val t = z.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8).take(budget)
                    sb.append("\n\n--- ").append(e.name).append(" ---\n").append(t)
                    budget -= t.length
                }
            }
            sb.toString()
        }
    }.getOrElse { "An archive that could not be opened (${it.message})." }


    /** The words of a Word, Excel, PowerPoint, OpenDocument or EPUB file (they are ZIPs of XML). */
    private fun office(f: File): String = runCatching {
        ZipFile(f).use { z ->
            val parts = z.entries().toList().map { it.name }.filter { n ->
                n == "word/document.xml" || n == "xl/sharedStrings.xml" || Regex("^ppt/slides/slide\\d+\\.xml$").matches(n) ||
                    n == "content.xml" || (n.endsWith(".xhtml") || n.endsWith(".html"))
            }.sortedBy { n -> Regex("\\d+").find(n)?.value?.toIntOrNull() ?: 0 }
            val sb = StringBuilder()
            for (p in parts) {
                if (sb.length >= MAX_TEXT) break
                val xml = z.getInputStream(z.getEntry(p)).use { it.readBytes() }.toString(Charsets.UTF_8)
                val words = xml.replace(Regex("</(w:p|a:p|text:p|p|div|h\\d|li|tr|si)>"), "\n").replace(Regex("<[^>]+>"), " ")
                    .let { WebSearch.decodeEntities(it) }.replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n\n").trim()
                if (words.isNotBlank()) sb.append(if (sb.isEmpty()) "" else "\n\n").append(words)
            }
            if (sb.isEmpty()) "A document with no text found in it." else "Its text:\n" + sb.take(MAX_TEXT)
        }
    }.getOrElse { "A document that could not be opened (${it.message})." }

    /** Anything else: its first bytes and the readable strings in it (as the `strings` tool shows them). */
    private fun binary(f: File): String {
        val first = f.inputStream().use { val b = ByteArray(16); val n = it.read(b); if (n > 0) b.copyOf(n) else ByteArray(0) }
        val magic = first.joinToString(" ") { String.format(Locale.ROOT, "%02X", it) }
        val kind = when {
            first.size >= 4 && first[0] == 0x7F.toByte() && first[1] == 'E'.code.toByte() && first[2] == 'L'.code.toByte() -> "an ELF program or library (Linux/Android native code)"
            first.size >= 2 && first[0] == 'M'.code.toByte() && first[1] == 'Z'.code.toByte() -> "a Windows program or DLL (PE)"
            first.size >= 4 && first[0] == 0xCF.toByte() && first[1] == 0xFA.toByte() -> "a macOS/iOS program (Mach-O)"
            first.size >= 3 && first[0] == 'd'.code.toByte() && first[1] == 'e'.code.toByte() && first[2] == 'x'.code.toByte() -> "Android compiled code (DEX)"
            first.size >= 4 && first[0] == 'G'.code.toByte() && first[1] == 'G'.code.toByte() && first[2] == 'U'.code.toByte() && first[3] == 'F'.code.toByte() -> "a GGUF model file"
            else -> "a binary file"
        }
        val strings = ArrayList<String>()
        val cur = StringBuilder()
        f.inputStream().buffered().use { input ->
            var read = 0
            while (read < 8_000_000 && strings.size < 400) {
                val c = input.read()
                if (c < 0) break
                read++
                if (c in 0x20..0x7E) {
                    cur.append(c.toChar())
                } else {
                    if (cur.length >= 6) strings += cur.toString()
                    cur.setLength(0)
                }
            }
        }
        return "It is $kind. First bytes: $magic\nReadable strings in it (${strings.size}${if (strings.size >= 400) "+" else ""}):\n" +
            strings.distinct().joinToString("\n").take(MAX_TEXT / 4)
    }
}
