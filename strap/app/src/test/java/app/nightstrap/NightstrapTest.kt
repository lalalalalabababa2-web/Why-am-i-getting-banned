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

    @Test
    fun fpsFromFrameTimes() {
        val m = FpsMath()
        // First reading only sets the baseline.
        val first = (1..60).map { it * 16_666_667L }
        assertEquals(null, m.update("SurfaceView[x](BLAST)#1", first, 100.0).first)
        // One second later, 60 more frames at 60 fps.
        val second = (61..120).map { it * 16_666_667L }
        val (fps, usable) = m.update("SurfaceView[x](BLAST)#1", first + second, 101.0)
        assertTrue(usable)
        assertEquals(60f, fps!!, 0.5f)
        // All-zero history (the surface isn't reporting) is "unusable", not 0 fps.
        assertEquals(false, m.update("SurfaceView[x](BLAST)#1", List(127) { 0L }, 102.0).second)
    }

    @Test
    fun thermalParses() {
        val (cpu, gpu, skin) = StatsSampler.parseThermal(listOf(
            "@H \tTemperature{mValue=41.5, mType=0, mName=BIG, mStatus=0}",
            "@H \tTemperature{mValue=47.25, mType=0, mName=MID, mStatus=0}",
            "@H \tTemperature{mValue=39.0, mType=1, mName=G3D, mStatus=0}",
            "@H \tTemperature{mValue=33.1, mType=3, mName=skin, mStatus=0}",
        ))
        assertEquals(47.25f, cpu!!, 0.01f)
        assertEquals(39.0f, gpu!!, 0.01f)
        assertEquals(33.1f, skin!!, 0.01f)
    }

    @Test
    fun backupRoundTrips() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        FlagStore(ctx).apply { clear(); set(F.SKY, "True") }
        Favorites(ctx).add(Roblox.Game(1, 2, "Test Game", "Me", 5, null))
        Prefs(ctx).theme = 1
        val text = Backup.export(ctx)
        FlagStore(ctx).clear()
        Favorites(ctx).remove(1)
        Prefs(ctx).theme = 0
        assertTrue(Backup.import(ctx, text) > 0)
        assertEquals("True", FlagStore(ctx)[F.SKY])
        assertEquals("Test Game", Favorites(ctx).all().first().name)
        assertEquals(1, Prefs(ctx).theme)
        Prefs(ctx).theme = 0
    }

    /** The overlay panel itself, expanded and folded, with a believable reading, over a mid-gray "game". */
    @Test
    fun overlayPanelDraws() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settings = OverlaySettings(ctx).apply { shown = OverlaySettings.STATS.map { it.first }.toSet(); compact = false; size = 1 }
        val frames = List(90) { i -> if (i % 23 == 0) 34f else if (i % 11 == 0) 20f else 16.6f }
        val s = Stats(
            fps = 58.6f, fpsSource = "frames", low1 = 41f, frameTimes = frames, robloxOnScreen = true, robloxRunning = true,
            cpu = 47f, robloxCpu = 31f, robloxRamMb = 1384, ramFreeMb = 2950, ramTotalMb = 7420,
            cpuTemp = 44.5f, gpuTemp = 41.2f, batteryTemp = 36.4f, batteryPct = 71, charging = false,
            serverWhere = "Singapore, SG",
        )
        val out = File("build/screens").apply { mkdirs() }
        for (compact in listOf(false, true)) {
            settings.compact = compact
            val p = Panel(ctx, settings, {}, {}, { _, _ -> }, {})
            p.render(s, System.currentTimeMillis() - 754_000)
            p.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            p.layout(0, 0, p.measuredWidth, p.measuredHeight)
            val pad = 40
            val b = Bitmap.createBitmap(p.measuredWidth + pad * 2, p.measuredHeight + pad * 2, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            c.drawColor(0xFF5A7A4A.toInt())
            c.translate(pad.toFloat(), pad.toFloat())
            p.draw(c)
            save(b, File(out, if (compact) "panel-folded.png" else "panel.png"))
        }
        settings.compact = false
    }

    @Test
    fun lightThemeDraws() {
        Prefs(ApplicationProvider.getApplicationContext()).theme = 1
        App.applyTheme(1)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(!C.dark)
        shadowOf(Looper.getMainLooper()).idle()
        val root = a.window.decorView
        save(draw(root, root.width, root.height), File(File("build/screens").apply { mkdirs() }, "light.png"))
        Prefs(ApplicationProvider.getApplicationContext()).theme = 0
        App.applyTheme(0)
        C.apply(true)
    }

    @Test
    fun joinLinesParse() {
        val j = Roblox.parseJoin("[FLog::Output] ! Joining game '8f2c41aa-1111-2222-3333-444455556666' place 606849621 at 10.36.2.14")!!
        assertEquals("8f2c41aa-1111-2222-3333-444455556666", j.jobId)
        assertEquals(606849621L, j.placeId)
        assertEquals("10.36.2.14", j.ip)
        val u = Roblox.parseJoin("[FLog::Output] Connecting to UDMUX server 128.116.97.3:58123, and RCC server 10.36.2.14:58123")!!
        assertEquals("128.116.97.3", u.ip)
        assertNull(u.jobId)
        assertNull(Roblox.parseJoin("something else entirely"))
        assertTrue(StatsSampler.isPrivate("10.36.2.14"))
        assertTrue(!StatsSampler.isPrivate("128.116.97.3"))
    }

    @Test
    fun searchParses() {
        val json = """{"searchResults":[
            {"contentGroupType":"Game","contents":[
              {"universeId":383310974,"name":"Adopt Me!","playerCount":483375,"totalUpVotes":90,"totalDownVotes":10,"creatorName":"Uplift Games","rootPlaceId":920587237,"isSponsored":false},
              {"universeId":1,"name":"Ad","playerCount":1,"rootPlaceId":2,"isSponsored":true}]},
            {"contentGroupType":"User","contents":[{"name":"someone"}]}]}"""
        val hits = Roblox.parseSearch(json)
        assertEquals(1, hits.size)
        assertEquals(920587237L, hits[0].game.placeId)
        assertEquals(90, hits[0].likePct)
    }

    @Test
    fun undoAndDiff() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val st = a.store
        st.clear()
        st.set(F.SKY, "True")
        val applied = st.toJson()
        Thread.sleep(900)
        st.set(F.MSAA, "4")
        Thread.sleep(900)
        st.set(F.SKY, null)
        assertEquals(Triple(1, 1, 0), st.diff(applied))
        assertTrue(st.undo())
        assertEquals("True", st[F.SKY])
        assertTrue(st.undo())
        assertNull(st[F.MSAA])
    }

    @Test
    fun gameModeScript() {
        val on = GameMode.script(50, 60, 1)
        assertTrue(on.contains("--downscale 0.50 --fps 60"))
        assertTrue(on.contains("cmd game mode 4 com.roblox.client"))
        val off = GameMode.script(0, 0, 0)
        assertTrue(off.startsWith("cmd game reset com.roblox.client"))
    }

    @Test
    fun playTimePerDay() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val s = Sessions(ctx)
        s.clear()
        val now = System.currentTimeMillis()
        s.add(Session(now - 60_000, 1800, 60f, null, null, null, "Default"))
        s.add(Session(now - 2 * 86_400_000L, 3600, 50f, null, null, null, "Vulkan"))
        val week = s.minutesPerDay(7, now)
        assertEquals(30, week[6])
        assertEquals(60, week[4])
        s.clear()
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
        Favorites(ApplicationProvider.getApplicationContext()).add(Roblox.Game(920587237, 383310974, "Adopt Me!", "Uplift Games", 250000, null))
        Recents(ApplicationProvider.getApplicationContext()).add(606849621, "8f2c41aa-1111-2222-3333-444455556666", "Jailbreak", "Singapore, SG")
        Sessions(ApplicationProvider.getApplicationContext()).apply {
            clear()
            add(Session(System.currentTimeMillis() - 3_600_000, 1260, 58.4f, 41f, 44.5f, 6, "Vulkan"))
            add(Session(System.currentTimeMillis() - 7_200_000, 900, 51.2f, 33f, 46.0f, 5, "OpenGL"))
        }
        Bench.save(ApplicationProvider.getApplicationContext(), Bench.Run(
            System.currentTimeMillis(), "Adopt Me!", 60,
            listOf(
                Bench.Result("Stock", "{}", 47.2f, 31f, 44f, 38f, null),
                Bench.Result("Smooth", "{}", 58.9f, 46f, 42f, 33f, null),
                Bench.Result("Lowest possible", "{}", 59.6f, 52f, 41f, 30f, null),
            ),
        ))
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val out = File("build/screens").apply { mkdirs() }
        for ((i, name) in listOf("flags", "launch", "overlay", "setup").withIndex()) {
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
