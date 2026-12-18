package app.offlineai.chat

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.offlineai.chat.data.MyPictures
import app.offlineai.chat.data.PhotoMode
import app.offlineai.chat.data.PictureCatalog
import app.offlineai.chat.engine.PictureEngine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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

/**
 * The user's own picture models: links, what kind of file a model is, and (with the real SDXS
 * model when CI has put it on the emulator) a picture made through a model added as the user's
 * own, and a picture made from a photo.
 */
@RunWith(AndroidJUnit4::class)
class MyPicturesTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(900)

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as App
    private val scratch = File(app.cacheDir, "mypictures-test").apply { mkdirs() }

    @Before
    fun setUp() {
        TestDevice.wake()
        app.settings.freeWhileAway = false
    }

    @After
    fun tearDown() {
        scratch.deleteRecursively()
        MyPictures.mine.filter { it.id.startsWith("my-test") }.forEach { MyPictures.remove(it.id) }
    }

    @Test
    fun linksLeadToTheFile() {
        assertEquals("https://huggingface.co/a/b/resolve/main/m.safetensors",
            MyPictures.directLink(" https://huggingface.co/a/b/blob/main/m.safetensors "))
        assertEquals("https://civitai.com/api/download/models/456",
            MyPictures.directLink("https://civitai.com/models/123/some-model?modelVersionId=456"))
        assertEquals("https://example.com/x.gguf", MyPictures.directLink("https://example.com/x.gguf"))
        assertNull(MyPictures.directLink("not a link"))
        assertEquals("my model v2", MyPictures.niceName("my_model v2.safetensors"))
    }

    /** A safetensors file with these tensors (each one F16 number), as the header is all detect reads. */
    private fun safetensors(name: String, tensors: List<String>, bigF16: Boolean = false): File {
        val head = JSONObject()
        var at = 0L
        for (t in tensors) {
            val n = if (bigF16) 2_000_000L else 1L
            head.put(t, JSONObject().put("dtype", "F16").put("shape", JSONArray().put(n)).put("data_offsets", JSONArray().put(at).put(at + n * 2)))
            at += n * 2
        }
        val bytes = head.toString().toByteArray()
        val f = File(scratch, name)
        f.outputStream().use { out ->
            val len = bytes.size.toLong()
            out.write(ByteArray(8) { i -> (len shr (8 * i)).toByte() })
            out.write(bytes)
            // the data itself (a sparse tail is fine: only the header is read)
            out.write(ByteArray(minOf(at, 1L shl 16).toInt()))
        }
        return f
    }

    @Test
    fun tellsWhatKindOfFileItIs() {
        val sd1 = MyPictures.detect(safetensors("sd1.safetensors", listOf(
            "model.diffusion_model.input_blocks.0.0.weight",
            "cond_stage_model.transformer.text_model.embeddings.token_embedding.weight",
            "first_stage_model.decoder.conv_in.weight",
        ), bigF16 = true))
        assertEquals(MyPictures.Kind.SD1, sd1.kind)
        assertFalse(sd1.needsDecoder)
        assertEquals(16, sd1.srcBits)

        val xl = MyPictures.detect(safetensors("xl.safetensors", listOf(
            "model.diffusion_model.label_emb.0.0.weight",
            "conditioner.embedders.1.model.token_embedding.weight",
        )))
        assertEquals(MyPictures.Kind.SDXL, xl.kind)
        assertTrue("no decoder in the file", xl.needsDecoder)

        val unetOnly = MyPictures.detect(safetensors("unet.safetensors", listOf("model.diffusion_model.input_blocks.0.0.weight")))
        assertNull(unetOnly.kind)
        assertNotNull(unetOnly.problem)

        val lora = MyPictures.detect(safetensors("lora.safetensors", listOf(
            "lora_unet_down_blocks_0_attentions_0_proj_in.lora_down.weight",
            "lora_unet_down_blocks_0_attentions_0_proj_in.lora_up.weight",
            "lora_te2_text_model_encoder_layers_0_mlp_fc1.lora_down.weight",
        )))
        assertTrue(lora.lora)
        assertEquals(MyPictures.Kind.SDXL, lora.loraKind)

        val flux1 = MyPictures.detect(safetensors("flux1.safetensors", listOf("double_blocks.0.img_attn.qkv.weight", "single_blocks.0.linear1.weight")))
        assertNull(flux1.kind)
        assertNotNull(flux1.problem)

        val junk = File(scratch, "page.safetensors").apply { writeText("<html>not a model</html>") }
        assertNotNull(MyPictures.detect(junk).problem)

        // a big SDXL file in 16-bit is made smaller as it loads
        val base = MyPictures.Mine("my-test-xl", "Juggernaut XL Lightning", "pictures/custom/x.safetensors", null, sizeBytes = 6_900_000_000L)
        val d = MyPictures.defaults(base, MyPictures.Kind.SDXL, MyPictures.Found(kind = MyPictures.Kind.SDXL, srcBits = 16))
        assertEquals("q8_0", d.wtype)
        assertEquals(6, d.steps)
        val pm = d.toModel()
        assertTrue(pm.custom)
        assertEquals(PhotoMode.REDRAW, pm.photoMode)
        assertTrue("8-bit takes about half of 16-bit", pm.loadedBytes(6_900_000_000L) < 4_200_000_000L)
    }

    /** SDXS in the app's picture folder, when CI has pushed it; null when not here. */
    private fun sdxs(): File? {
        val m = PictureCatalog.models.first { it.id == "sdxs" }
        val dst = File(app.models.dir, m.key)
        dst.parentFile?.mkdirs()
        if (!dst.isFile) TestDevice.shell("mv /sdcard/Download/oa-sdxs.gguf ${dst.path}")
        if (!dst.isFile || dst.length() < m.sizeBytes) {
            Log.w("OfflineAI-Test", "SDXS is not on this device; the user's own models not tested with a real one")
            return null
        }
        return dst
    }

    private fun waitForQueue() {
        val jobs = app.pictureJobs
        val end = SystemClock.uptimeMillis() + 600_000
        var idle = false
        while (!idle && SystemClock.uptimeMillis() < end) {
            Thread.sleep(500)
            inst.runOnMainSync { idle = jobs.current == null && jobs.waiting == 0 }
        }
        assertTrue("the queue did not finish", idle)
        assertNull("error: ${jobs.lastError}", jobs.lastError)
    }

    /** SDXS added as if it were the user's own file: read, set up, and a picture made with it. */
    @Test
    fun ownModelMakesAPicture() {
        val file = sdxs() ?: return
        val found = MyPictures.detect(file)
        assertTrue("SDXS read as ${found.kind} (${found.problem})", found.kind == MyPictures.Kind.SD1 || found.kind == MyPictures.Kind.SD2)
        assertFalse(found.lora)
        val key = "pictures/" + PictureCatalog.models.first { it.id == "sdxs" }.file
        val my = MyPictures.defaults(MyPictures.Mine("my-test-sdxs", "My SDXS", key, null, sizeBytes = file.length()), found.kind!!, found)
            .copy(steps = 1, cfg = 1f, fast = false)
        MyPictures.put(my)
        val pm = MyPictures.byId("my-test-sdxs")!!.toModel()
        assertTrue("the model is ready", app.pictureJobs.ready(pm))
        assertTrue(PictureCatalog.all.any { it.id == "my-test-sdxs" })
        inst.runOnMainSync { assertNotNull(app.pictureJobs.add("my own model test", "None", pm, 512, 512, 1, 21)) }
        waitForQueue()
        val made = app.pictures.all().filter { it.prompt == "my own model test" }
        assertEquals(1, made.size)
        made.forEach { app.pictures.delete(it) }
        PictureEngine.unload()
    }

    /** A picture redrawn from a photo with SDXS: made, the photo's shape kept. */
    @Test
    fun pictureFromAPhoto() {
        sdxs() ?: return
        val m = PictureCatalog.models.first { it.id == "sdxs" }
        assertEquals(PhotoMode.REDRAW, m.photoMode)
        val photo = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        for (y in 0 until 480) for (x in 0 until 640) photo.setPixel(x, y, Color.rgb(x * 255 / 640, y * 255 / 480, 128))
        inst.runOnMainSync {
            assertNotNull(app.pictureJobs.add("photo redraw test", "None", m, 512, 384, 2, 31, photo = photo, strength = 0.5f))
        }
        waitForQueue()
        val made = app.pictures.all().filter { it.prompt == "photo redraw test" }
        assertEquals(1, made.size)
        made.forEach { app.pictures.delete(it) }
        PictureEngine.unload()
    }
}
