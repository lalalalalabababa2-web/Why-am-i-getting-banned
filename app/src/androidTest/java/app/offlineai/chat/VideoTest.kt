package app.offlineai.chat

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.offlineai.chat.data.PictureStore
import app.offlineai.chat.engine.VideoEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** Videos (Wan): frames become an MP4 the phone plays, kept and shown with the pictures. */
@RunWith(AndroidJUnit4::class)
class VideoTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun colour(k: Int) = Color.rgb(40 + k * 10, 160, 220 - k * 10)

    @Test
    fun framesBecomeAnMp4() {
        val frames = (0 until 17).map { k ->
            Bitmap.createBitmap(480, 272, Bitmap.Config.ARGB_8888).apply { eraseColor(colour(k)) }
        }
        val out = File(ctx.cacheDir, "video-test.mp4")
        VideoEncoder.encode(frames, 16, out)
        assertTrue("an MP4 was written", out.length() > 1000)
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(out.path)
            assertEquals(480, r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt())
            assertEquals(272, r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt())
            assertEquals(17, r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)!!.toInt())
            // the colours come back (red and blue not swapped by the YUV layout)
            val f = r.getFrameAtIndex(8)!!
            val c = f.getPixel(240, 136)
            val want = colour(8)
            for (shift in listOf(16, 8, 0)) {
                val got = (c shr shift) and 0xFF
                val exp = (want shr shift) and 0xFF
                assertTrue("channel at bit $shift: $got, wanted about $exp", abs(got - exp) < 24)
            }
        } finally {
            r.release()
        }

        // kept with the pictures: its first frame as the picture, the clip next to it
        val store = PictureStore(ctx)
        val p = store.save(frames[0], "a test", "None", "Wan2.1 Fast", 1, 1000, 4, out)
        assertFalse("the clip moved into the pictures folder", out.exists())
        assertNotNull(p.video)
        assertNotNull(store.thumb(p, 128))
        assertTrue(store.all().any { it.id == p.id && it.video != null })
        store.delete(p)
        assertNull(p.video)
        assertFalse(p.file.exists())
    }
}
