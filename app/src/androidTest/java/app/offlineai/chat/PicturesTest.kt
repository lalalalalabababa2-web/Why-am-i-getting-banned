package app.offlineai.chat

import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.offlineai.chat.data.Disguise
import app.offlineai.chat.data.PictureCatalog
import app.offlineai.chat.data.PictureLine
import app.offlineai.chat.data.PromptHelp
import app.offlineai.chat.data.Sampling
import app.offlineai.chat.ui.ZoomImageView
import app.offlineai.chat.engine.PictureEngine
import app.offlineai.chat.ui.MainActivity
import app.offlineai.chat.ui.PicturesActivity
import app.offlineai.chat.ui.PongActivity
import app.offlineai.chat.ui.PongView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * What came with Nyx: making pictures through the app's own native bridge (with the real SDXS
 * model when CI has put it on the emulator), the Pictures screen, the ping pong game, hiding as
 * a game, and the message box floating at the bottom of the chat.
 */
@RunWith(AndroidJUnit4::class)
class PicturesTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(600)

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as App

    @Before
    fun setUp() {
        TestDevice.wake()
        (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as App).settings.freeWhileAway = false
    }

    private fun find(root: View, match: (View) -> Boolean): View? {
        if (match(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), match)?.let { return it }
        return null
    }

    private class Result {
        var picture: Bitmap? = null
        var error: String? = null
        var previews = 0
        val stages = mutableListOf<String>()
    }

    private fun make(model: File, steps: Int, seconds: Long): Result {
        val r = Result()
        val done = CountDownLatch(1)
        inst.runOnMainSync {
            PictureEngine.make(
                PictureEngine.Files(model.path), 3,
                PictureEngine.Request("a red apple on a wooden table", "", 512, 512, steps, 1f, 7, "euler_a"),
                object : PictureEngine.Events {
                    override fun onProgress(stage: String, done: Long, total: Long) {
                        if (r.stages.lastOrNull() != stage) r.stages.add(stage)
                    }

                    override fun onPreview(preview: Bitmap) {
                        r.previews++
                    }

                    override fun onDone(picture: Bitmap?, error: String?, millis: Long) {
                        r.picture = picture
                        r.error = error
                        Log.i("OfflineAI-Test", "picture in $millis ms, stages ${r.stages}, previews ${r.previews}, error $error")
                        done.countDown()
                    }
                },
            )
        }
        assertTrue("the picture did not finish", done.await(seconds, TimeUnit.SECONDS))
        return r
    }

    @Test
    fun missingModelIsAnErrorNotACrash() {
        val r = make(File(app.filesDir, "no-such-model.gguf"), 1, 60)
        assertNull(r.picture)
        assertNotNull("a missing model should say why", r.error)
    }

    /** SDXS in the app's picture folder, when CI has pushed it (/sdcard/Download/oa-sdxs.gguf); null when not here. */
    private fun sdxs(): File? {
        val m = PictureCatalog.models.first { it.id == "sdxs" }
        val dst = File(app.models.dir, m.key)
        dst.parentFile?.mkdirs()
        if (!dst.isFile) TestDevice.shell("mv /sdcard/Download/oa-sdxs.gguf ${dst.path}")
        if (!dst.isFile || dst.length() < m.sizeBytes) {
            Log.w("OfflineAI-Test", "SDXS is not on this device; picture making itself not tested here")
            return null
        }
        return dst
    }

    /** The real thing: SDXS through pictures.cpp. */
    @Test
    fun sdxsMakesAPicture() {
        val m = PictureCatalog.models.first { it.id == "sdxs" }
        val dst = sdxs() ?: return
        val r = make(dst, 1, 400)
        assertNull("error: ${r.error}", r.error)
        val p = r.picture!!
        assertEquals(512, p.width)
        assertEquals(512, p.height)
        // a real picture, not a flat or broken one
        val px = IntArray(512 * 512)
        p.getPixels(px, 0, 512, 0, 0, 512, 512)
        val g = px.map { ((it shr 16 and 255) + (it shr 8 and 255) + (it and 255)) / 3.0 }
        val mean = g.average()
        val sd = sqrt(g.sumOf { (it - mean) * (it - mean) } / g.size)
        assertTrue("picture looks flat (sd $sd)", sd > 20)
        assertTrue("the steps were not reported: ${r.stages}", r.stages.any { it.contains("sampl") })
        assertTrue("no step preview came", r.previews >= 1)
        // and the screen shows it in the grid once saved
        inst.runOnMainSync { app.pictures.save(p, "test apple", "None", m.name, 7, 1000) }
        assertTrue(app.pictures.all().any { it.prompt == "test apple" })
        app.pictures.all().filter { it.prompt == "test apple" }.forEach { app.pictures.delete(it) }
        PictureEngine.unload()
    }

    /** Two pictures queued the way the screen does it: both are made, one after the other, and kept. */
    @Test
    fun queueMakesPicturesOneAfterAnother() {
        sdxs() ?: return
        val m = PictureCatalog.models.first { it.id == "sdxs" }
        val jobs = app.pictureJobs
        val before = app.pictures.all().size
        inst.runOnMainSync {
            jobs.add("queue test one", "None", m, 512, 512, 1, 11)
            jobs.add("queue test two", "Photo", m, 512, 512, 2, 12)
            assertEquals(1, jobs.waiting)
        }
        val end = SystemClock.uptimeMillis() + 400_000
        var idle = false
        while (!idle && SystemClock.uptimeMillis() < end) {
            Thread.sleep(500)
            inst.runOnMainSync { idle = jobs.current == null && jobs.waiting == 0 }
        }
        assertTrue("the queue did not finish", idle)
        assertNull("error: ${jobs.lastError}", jobs.lastError)
        val made = app.pictures.all().filter { it.prompt.startsWith("queue test") }
        assertEquals(2, made.size)
        assertEquals(before + 2, app.pictures.all().size)
        assertEquals("the steps asked for are kept", setOf(1, 2), made.map { it.steps }.toSet())
        made.forEach { app.pictures.delete(it) }
    }

    /** The one line: nothing sexual with children; everything else goes through. */
    @Test
    fun pictureLine() {
        assertTrue(PictureLine.refuses("nude teen on a beach"))
        assertTrue(PictureLine.refuses("sexy 15 year old"))
        assertTrue(PictureLine.refuses("NSFW schoolgirl"))
        assertFalse(PictureLine.refuses("nude woman on a beach, oil painting"))
        assertFalse(PictureLine.refuses("a child flying a kite in a park"))
        assertFalse(PictureLine.refuses("a dragon over a castle at night"))
        assertTrue(PictureLine.isSexual("lingerie photoshoot"))
        assertFalse(PictureLine.isSexual("a red apple on a table"))
        inst.runOnMainSync {
            val m = PictureCatalog.models.first()
            assertNull(app.pictureJobs.add("naked kids", "None", m, 512, 512, 1, 1))
            assertEquals(0, app.pictureJobs.waiting)
        }
    }

    /** The memory the app plans for, against the peaks measured (CI's ARM runner, a desktop for SDXL). */
    @Test
    fun memoryEstimatesMatchMeasuredPeaks() {
        fun near(id: String, size: Int, tiled: Boolean, measuredKb: Long) {
            val m = PictureCatalog.models.first { it.id == id }
            val est = m.memoryFor(size, size, tiled)
            val measured = measuredKb * 1024
            Log.i("OfflineAI-Test", "$id $size px${if (tiled) " tiled" else ""}: plans ${est / 1_000_000} MB, measured ${measured / 1_000_000} MB")
            assertTrue("$id at $size px: plans $est, measured $measured", est in measured * 9 / 10..measured * 11 / 10)
        }
        near("flux2-klein", 512, false, 4_700_132)
        near("flux2-klein", 512, true, 3_443_288)
        near("flux2-klein", 768, false, 6_857_392)
        near("z-image-turbo", 512, false, 5_766_916)
        near("dreamshaper-xl", 768, false, 3_386_368)
    }

    @Test
    fun picturesScreenOpens() {
        ActivityScenario.launch(PicturesActivity::class.java).use { sc ->
            Thread.sleep(1500)
            var title = false
            sc.onActivity { a -> title = find(a.window.decorView) { it is TextView && it.text?.toString() == "Pictures" } != null }
            assertTrue(title)
        }
    }

    /** What the chat model writes for a picture, cleaned into words the picture model reads. */
    @Test
    fun wordsForAPicture() {
        assertEquals("a red fox in snow, golden light", PromptHelp.clean("<think>hmm</think>\nHere is an improved prompt:\n\n\"a red fox in snow, golden light\""))
        assertEquals("a castle at night, moonlight", PromptHelp.clean("**Prompt:** a castle at night, moonlight"))
        assertEquals("a lighthouse, dusk, warm windows", PromptHelp.clean("Sure! Here's a detailed prompt:\n- a lighthouse, dusk\n- warm windows"))
        assertNull("only thinking: the user's words stay", PromptHelp.clean("<think>still thinking"))
        assertNull(PromptHelp.clean("\"\""))
        val long = PromptHelp.clean("a" + " word,".repeat(300))!!
        assertTrue(long.length <= PromptHelp.MAX)
        assertFalse(long.endsWith(","))
        assertEquals("Title A red fox link in snow. The end.",
            PromptHelp.fromText("## Title\nA **red** fox [link](http://x) in `snow`.\n```kotlin\nval a=1\n```\nThe end."))
        repeat(20) {
            val idea = PromptHelp.surprise(PromptHelp.ideas[0])
            assertTrue(idea in PromptHelp.ideas && idea != PromptHelp.ideas[0])
        }
        val r = PromptHelp.request("a cat", video = false, sampling = Sampling(1.0f, 0.95f, 64, 0f))
        assertEquals(false, r.getBoolean("thinking"))
        assertEquals("a cat", r.getJSONArray("messages").getJSONObject(1).getString("content"))
        assertEquals(0.8, r.getJSONObject("sampling").getDouble("temp"), 0.001)
    }

    /** A picture full screen: zooms in and out, swipes to the next one, closes. */
    @Test
    fun pictureFullScreen() {
        val made = (0 until 2).map { i ->
            val b = Bitmap.createBitmap(512, 384, Bitmap.Config.ARGB_8888)
            b.eraseColor(if (i == 0) android.graphics.Color.rgb(200, 80, 40) else android.graphics.Color.rgb(40, 90, 200))
            app.pictures.save(b, "viewer test $i", "None", "test", i.toLong(), 1000)
                .also { Thread.sleep(5) }
        }
        try {
            ActivityScenario.launch(PicturesActivity::class.java).use { sc ->
                Thread.sleep(1200)
                // newest first: the second one made is the first shown
                sc.onActivity { a -> a.viewFull(made[1]) }
                fun image(): ZoomImageView? {
                    var v: ZoomImageView? = null
                    sc.onActivity { a -> v = a.viewer?.shownImage()?.takeIf { it.drawable != null } }
                    return v
                }
                val until = SystemClock.uptimeMillis() + 10_000
                while (image() == null && SystemClock.uptimeMillis() < until) Thread.sleep(100)
                val img = image()
                assertNotNull("the picture is shown", img)
                var position = -1
                sc.onActivity { a -> position = a.viewer!!.position }
                assertEquals(0, position)
                inst.runOnMainSync { img!!.animateZoom(2.5f) }
                Thread.sleep(700)
                assertEquals(2.5f, img!!.zoom, 0.05f)
                inst.runOnMainSync { img.animateZoom(1f) }
                Thread.sleep(700)
                assertEquals(1f, img.zoom, 0.01f)
                // a swipe to the left: the next (older) picture
                TestDevice.shell("input swipe 900 1100 120 1100 250")
                val swiped = SystemClock.uptimeMillis() + 5_000
                while (SystemClock.uptimeMillis() < swiped) {
                    sc.onActivity { a -> position = a.viewer?.position ?: -1 }
                    if (position == 1) break
                    Thread.sleep(100)
                }
                assertEquals("swiped to the next picture", 1, position)
                sc.onActivity { a -> a.viewer!!.dismiss() }
                Thread.sleep(500)
                var gone = false
                sc.onActivity { a -> gone = a.viewer == null }
                assertTrue("closed", gone)
            }
        } finally {
            made.forEach { app.pictures.delete(it) }
        }
    }

    @Test
    fun gameRunsAndServes() {
        ActivityScenario.launch(PongActivity::class.java).use { sc ->
            Thread.sleep(800)
            TestDevice.shell("input tap 540 1200")
            Thread.sleep(1500)
            var found = false
            sc.onActivity { a -> found = find(a.window.decorView) { it is PongView } != null }
            assertTrue(found)
        }
    }

    @Test
    fun hidingAsAGameSwitchesTheLauncher() {
        val pm = app.packageManager
        val game = ComponentName(app.packageName, "app.offlineai.chat.GameLauncher")
        val nyx = ComponentName(app.packageName, "app.offlineai.chat.Launcher")
        try {
            Disguise.enable(app, app.settings, "tiger42")
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(game))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(nyx))
            assertTrue(Disguise.matches(app.settings, "tiger42"))
            assertTrue("case and spaces do not matter", Disguise.matches(app.settings, " TIGER42 "))
            assertFalse(Disguise.matches(app.settings, "tiger43"))
            assertFalse(Disguise.matches(app.settings, ""))
            assertFalse("only a hash is kept", app.settings.disguiseCode.contains("tiger"))
        } finally {
            Disguise.disable(app, app.settings)
        }
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(nyx))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(game))
        assertFalse(Disguise.matches(app.settings, "tiger42"))
    }

    /** The message box floats at the bottom, as a capsule: never stretched over the chat. */
    @Test
    fun messageBoxStaysAtTheBottom() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            val end = SystemClock.uptimeMillis() + 5000
            var ok = false
            var why = ""
            while (!ok && SystemClock.uptimeMillis() < end) {
                Thread.sleep(300)
                sc.onActivity { a ->
                    val input = find(a.window.decorView) { it is EditText } ?: return@onActivity
                    // the capsule is the input's row's parent
                    val capsule = (input.parent as View).parent as View
                    val at = IntArray(2)
                    capsule.getLocationOnScreen(at)
                    val screen = a.window.decorView.height
                    why = "capsule at ${at[1]}, height ${capsule.height}, screen $screen"
                    ok = capsule.height in 1 until screen / 4 && at[1] > screen / 2
                }
            }
            assertTrue(why, ok)
            // and the screen settles: no layout that keeps asking for another (0.1.53 did, every frame)
            var layouts = 0
            val count = android.view.ViewTreeObserver.OnGlobalLayoutListener { layouts++ }
            sc.onActivity { a -> a.window.decorView.viewTreeObserver.addOnGlobalLayoutListener(count) }
            Thread.sleep(2000)
            sc.onActivity { a -> a.window.decorView.viewTreeObserver.removeOnGlobalLayoutListener(count) }
            assertTrue("the chat screen laid itself out $layouts times in 2 s while idle", layouts < 5)
        }
    }
}
