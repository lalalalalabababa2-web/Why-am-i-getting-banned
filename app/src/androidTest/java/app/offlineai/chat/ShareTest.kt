package app.offlineai.chat

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.offlineai.chat.data.Disguise
import app.offlineai.chat.ui.ShareActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import java.io.File

/** Sharing to Nyx from other apps, and Ask Nyx over picked words. */
@RunWith(AndroidJUnit4::class)
class ShareTest {

    @get:Rule
    val timeout: Timeout = Timeout.seconds(180)

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as App

    private fun onMain(block: () -> Unit) = inst.runOnMainSync { block() }

    @Test
    fun theWordsSharedAreRead() {
        val picked = Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, "  bonjour tout le monde ")
        assertEquals("bonjour tout le monde", ShareActivity.wordsOf(picked))

        val page = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "How tides work")
            .putExtra(Intent.EXTRA_TEXT, "https://example.org/tides")
        assertEquals("How tides work\nhttps://example.org/tides", ShareActivity.wordsOf(page))

        // the subject already in the text is not repeated
        val note = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Lunch")
            .putExtra(Intent.EXTRA_TEXT, "Lunch at noon on Friday?")
        assertEquals("Lunch at noon on Friday?", ShareActivity.wordsOf(note))

        assertEquals("", ShareActivity.wordsOf(Intent(Intent.ACTION_VIEW)))
    }

    @Test
    fun eachKindOfFileGoesWhereItShould() {
        val nowhere = Uri.parse("content://app.offlineai.chat.nowhere/x")
        assertEquals("image", ShareActivity.kindOf(app, nowhere, null, "photo.jpg"))
        assertEquals("video", ShareActivity.kindOf(app, nowhere, null, "clip.mp4"))
        assertEquals("audio", ShareActivity.kindOf(app, nowhere, null, "voice.m4a"))
        assertEquals("file", ShareActivity.kindOf(app, nowhere, null, "report.pdf"))
        assertEquals("file", ShareActivity.kindOf(app, nowhere, null, "main.kt"))
        assertEquals("file", ShareActivity.kindOf(app, nowhere, "image/*", "drawing.svg"))
        // no name to go by: what the sending app said
        assertEquals("image", ShareActivity.kindOf(app, nowhere, "image/png", "shared-1"))
    }

    @Test
    fun sharedFilesAndWordsOpenANewChat() {
        val dir = File(app.filesDir, "pictures/share-test").apply { deleteRecursively(); mkdirs() }
        val list = File(dir, "shopping.md").apply { writeText("# Shopping\n- milk\n- eggs, shared from another app\n") }
        val dot = File(dir, "dot.png")
        Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 120, 220)) }
            .also { b -> dot.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val auth = app.packageName + ".files"
        val uris = arrayListOf(FileProvider.getUriForFile(app, auth, list), FileProvider.getUriForFile(app, auth, dot))

        var before = ""
        onMain { before = app.chat.conversation.id }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setClassName(app, ShareActivity::class.java.name)
            .setType("*/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .putExtra(Intent.EXTRA_TEXT, "What is on this list?")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            app.startActivity(send)
            var kinds = emptyList<String>()
            var after = before
            var fileText = ""
            val end = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < end) {
                Thread.sleep(300)
                onMain {
                    after = app.chat.conversation.id
                    kinds = app.chat.draftAttachments.map { it.kind }
                    fileText = app.chat.draftAttachments.firstOrNull { it.kind == "file" }
                        ?.files?.firstOrNull()?.let { runCatching { File(it).readText() }.getOrNull() }.orEmpty()
                }
                if (after != before && kinds.size >= 2) break
            }
            assertTrue("a new chat", after != before)
            assertTrue("both attached: $kinds", kinds.sorted() == listOf("file", "image"))
            assertTrue("the list is read: $fileText", fileText.contains("shared from another app"))
            var empty = false
            onMain { empty = app.chat.conversation.messages.isEmpty() }
            assertTrue("nothing is sent", empty)
        } finally {
            onMain { app.lockNow() }
            dir.deleteRecursively()
        }
    }

    @Test
    fun hiddenAsAGameNothingIsOfferedToOtherApps() {
        val pm = app.packageManager
        val share = ComponentName(app, ShareActivity::class.java)
        try {
            Disguise.apply(app, true)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(share))
        } finally {
            Disguise.apply(app, false)
        }
        val now = pm.getComponentEnabledSetting(share)
        assertTrue("on again: $now", now == PackageManager.COMPONENT_ENABLED_STATE_ENABLED || now == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
    }
}
