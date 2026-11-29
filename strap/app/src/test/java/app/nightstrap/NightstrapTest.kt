package app.nightstrap

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h914dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NightstrapTest {

    @Test
    fun linksParse() {
        assertEquals(Roblox.Target.Place(920587237, null), Roblox.parse("920587237"))
        assertEquals(Roblox.Target.Place(920587237, null), Roblox.parse("https://www.roblox.com/games/920587237/Adopt-Me"))
        assertEquals(Roblox.Target.Place(606849621, "abc-123"), Roblox.parse("roblox.com/games/start?placeId=606849621&gameInstanceId=abc-123"))
        assertTrue(Roblox.parse("https://www.roblox.com/share?code=deadbeef&type=Server") is Roblox.Target.Link)
        assertTrue(Roblox.parse("https://www.roblox.com/games/1/x?privateServerLinkCode=42") is Roblox.Target.Link)
        assertTrue(Roblox.parse("roblox://experiences/start?placeId=1") is Roblox.Target.Link)
        assertNull(Roblox.parse("https://example.com/games/1"))
        assertNull(Roblox.parse("not a link"))
        assertEquals(
            "roblox://experiences/start?placeId=1818&gameInstanceId=j-1",
            Roblox.placeUri(1818, "j-1").toString(),
        )
    }

    @Test
    fun flagsNormaliseAndWrite() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val store = a.store
        store.clear()
        val n = store.importJson(
            """{"FFlagDebugGraphicsPreferVulkan": true, "FIntDebugForceMSAASamples": 4, "DFFlagDebugPauseVoxelizer": "false", "FStringX": "hi"}""",
            replace = true,
        )
        assertEquals(4, n)
        assertEquals("True", store[F.VULKAN])
        assertEquals("4", store[F.MSAA])
        assertEquals("False", store[F.VOXEL])
        assertTrue(store.toJson().contains("\"FIntDebugForceMSAASamples\": \"4\""))
        assertEquals("This flag takes a whole number.", FlagNames.problem("FIntX", "abc"))
        assertNull(FlagNames.problem("DFFlagDisableDPIScale", "True"))
        Presets.apply(store, Presets.all.first())
        assertEquals("1", store[F.QUALITY])
        assertEquals("hi", store["FStringX"])
    }

    /** Starts the real activity and draws every tab, viewport and full length, to build/screens. */
    @Test
    fun everyTabDraws() {
        FlagStore(ApplicationProvider.getApplicationContext()).apply {
            clear()
            Presets.apply(this, Presets.all[1])
            set(F.VULKAN, "True")
            set("FFlagSomethingNotAllowed", "True")
        }
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val out = File("build/screens").apply { mkdirs() }
        for ((i, name) in listOf("flags", "launch", "setup").withIndex()) {
            a.showTab(i)
            shadowOf(Looper.getMainLooper()).idle()
            val root = a.window.decorView
            save(draw(root, root.width, root.height), File(out, "$name.png"))
            findScroll(root)?.getChildAt(0)?.let { content ->
                val w = content.width
                content.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                content.layout(0, 0, w, content.measuredHeight)
                val b = Bitmap.createBitmap(w, content.measuredHeight, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                c.drawColor(C.bg)
                content.draw(c)
                save(b, File(out, "$name-full.png"))
            }
        }
    }

    private fun draw(v: View, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        return b
    }

    private fun save(b: Bitmap, f: File) = f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun findScroll(v: View): ScrollView? {
        if (v is ScrollView && v.isShown) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findScroll(v.getChildAt(i))?.let { return it }
        return null
    }
}
