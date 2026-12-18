package app.offlineai.chat

import androidx.test.core.app.ApplicationProvider
import app.offlineai.chat.data.FileImport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Files attached to a message, read the way a model gets them. */
class FileImportTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun anAppIsDescribedByAndroid() {
        // this app's own APK: its package, version and permissions come from Android
        val apk = File(ctx.packageCodePath)
        val t = FileImport.describe(ctx, apk, "Nyx.apk", "application/vnd.android.package-archive", apk.length())
        assertTrue(t.take(400), t.contains("Package: app.offlineai.chat"))
        assertTrue(t.contains("Permissions it asks for") && t.contains("INTERNET"))
        assertTrue(t.contains("Compiled code (DEX)"))
    }

    @Test
    fun anArchiveListsItsFilesAndTheirText() {
        val zip = File(ctx.cacheDir, "test.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("src/main.cpp")); z.write("int main() { return 42; }".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("data.bin")); z.write(ByteArray(1000) { it.toByte() }); z.closeEntry()
        }
        val t = FileImport.describe(ctx, zip, "test.zip", "application/zip", zip.length())
        assertTrue(t, t.contains("2 files") && t.contains("src/main.cpp") && t.contains("return 42"))
        zip.delete()
    }

    @Test
    fun textAndBinaryAreToldApart() {
        val txt = File(ctx.cacheDir, "a.kt").apply { writeText("fun main() = println(\"héllo\")\n".repeat(50)) }
        assertTrue(FileImport.looksLikeText(txt))
        assertTrue(FileImport.describe(ctx, txt, "a.kt", null, txt.length()).contains("println"))
        val bin = File(ctx.cacheDir, "a.so").apply { writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0, 0) + "GetPlayerHealth\u0000".toByteArray()) }
        assertFalse(FileImport.looksLikeText(bin))
        val t = FileImport.describe(ctx, bin, "a.so", null, bin.length())
        assertTrue(t, t.contains("ELF") && t.contains("GetPlayerHealth"))
        txt.delete(); bin.delete()
    }

    @Test
    fun textInOtherEncodingsAndRtf() {
        val words = "Héllo wörld, café ✓"
        val u16 = File(ctx.cacheDir, "w.txt").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + words.toByteArray(Charsets.UTF_16LE)) }
        assertTrue(FileImport.describe(ctx, u16, "w.txt", null, u16.length()).contains(words))
        val old = File(ctx.cacheDir, "o.txt").apply { writeBytes("Héllo café".toByteArray(charset("windows-1252"))) }
        assertTrue(FileImport.describe(ctx, old, "o.txt", null, old.length()).contains("Héllo café"))
        val rtf = File(ctx.cacheDir, "d.rtf").apply {
            writeText("{\\rtf1\\ansi{\\fonttbl{\\f0 Calibri;}}\\f0 Hello \\b bold\\b0  caf\\'e9\\par Next line\\par}")
        }
        val t = FileImport.describe(ctx, rtf, "d.rtf", "application/rtf", rtf.length())
        assertTrue(t, t.contains("Hello bold café\nNext line") && !t.contains("Calibri"))
        u16.delete(); old.delete(); rtf.delete()
    }

    @Test
    fun aTarGzIsUnpackedAndRead() {
        val tar = java.io.ByteArrayOutputStream()
        fun entry(name: String, body: ByteArray) {
            val h = ByteArray(512)
            fun put(at: Int, s: String) = s.toByteArray().copyInto(h, at)
            put(0, name); put(100, "0000644\u0000"); put(108, "0000000\u0000"); put(116, "0000000\u0000")
            put(124, String.format(java.util.Locale.ROOT, "%011o\u0000", body.size)); put(136, "00000000000\u0000")
            h[156] = '0'.code.toByte(); put(257, "ustar\u000000")
            for (i in 148 until 156) h[i] = ' '.code.toByte()
            put(148, String.format(java.util.Locale.ROOT, "%06o\u0000 ", h.sumOf { it.toInt() and 0xFF }))
            tar.write(h); tar.write(body); tar.write(ByteArray((512 - body.size % 512) % 512))
        }
        entry("game/main.lua", "print('hello from tar')".toByteArray())
        entry("game/art.png", ByteArray(2000) { it.toByte() })
        tar.write(ByteArray(1024))
        val gz = File(ctx.cacheDir, "game.tar.gz")
        java.util.zip.GZIPOutputStream(gz.outputStream()).use { it.write(tar.toByteArray()) }
        val t = FileImport.describe(ctx, gz, "game.tar.gz", "application/gzip", gz.length())
        assertTrue(t, t.contains("gzip") && t.contains("2 files") && t.contains("game/art.png") && t.contains("hello from tar"))
        gz.delete()
    }

    @Test
    fun aNotebookIsReadAsCells() {
        val nb = File(ctx.cacheDir, "n.ipynb").apply {
            writeText("{\"cells\":[{\"cell_type\":\"code\",\"source\":[\"x = 6 * 7\\n\",\"print(x)\"]}],\"nbformat\":4}")
        }
        val t = FileImport.describe(ctx, nb, "n.ipynb", null, nb.length())
        assertTrue(t, t.contains("code cell 1") && t.contains("x = 6 * 7\nprint(x)"))
        nb.delete()
    }

    @Test
    fun aPdfIsReadAsWordsWhereAndroidCan() {
        val pdf = File(ctx.cacheDir, "words.pdf")
        val doc = android.graphics.pdf.PdfDocument()
        val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, 1).create())
        val paint = android.graphics.Paint().apply { textSize = 14f }
        for (i in 0 until 12) page.canvas.drawText("Line $i of the quarterly report says sales went up.", 40f, 60f + i * 24, paint)
        doc.finishPage(page)
        pdf.outputStream().use { doc.writeTo(it) }
        doc.close()
        val dir = File(ctx.cacheDir, "pdfout").apply { mkdirs() }
        val a = FileImport.pdfText(ctx, android.net.Uri.fromFile(pdf), dir)
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            assertTrue("no text attachment", a != null && a.kind == "file")
            assertTrue(File(a!!.files[0]).readText().contains("quarterly report"))
        } else {
            assertTrue("Android before 15 reads no PDF text", a == null)
            // the pages as pictures, as before
            val pages = FileImport.pdf(ctx, android.net.Uri.fromFile(pdf), dir, 1024)
            assertTrue(pages.kind == "image" && pages.files.size == 1)
        }
        dir.deleteRecursively(); pdf.delete()
    }
}
