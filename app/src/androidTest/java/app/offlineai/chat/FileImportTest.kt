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
}
