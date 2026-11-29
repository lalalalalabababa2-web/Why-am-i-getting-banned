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
    fun flagLibraryIsSound() {
        val names = FlagLibrary.all.map { it.name }
        assertEquals("duplicate names", names.size, names.toSet().size)
        for (e in FlagLibrary.all) {
            assertTrue(e.name, FlagNames.isValid(e.name))
            assertTrue("${e.name} category", e.category in FlagLibrary.CATEGORIES)
            e.perf?.let { assertNull("${e.name} perf", FlagNames.problem(e.name, it)) }
            e.quality?.let { assertNull("${e.name} quality", FlagNames.problem(e.name, it)) }
        }
        // Every allowlisted flag is in the library.
        for (n in Allowlist.names) assertTrue(n, n in names)
        val perf = FlagLibrary.bundle(quality = false, ignoredToo = false)
        assertTrue(perf.keys.all { it in Allowlist })
        assertEquals("1", perf[F.QUALITY])
        assertEquals("21", FlagLibrary.bundle(quality = true, ignoredToo = false)[F.QUALITY])
        assertTrue(FlagLibrary.bundle(quality = false, ignoredToo = true).size > perf.size)
    }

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
    fun joinLinesCountOnce() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val joins = ArrayList<Roblox.Join>()
        val sampler = StatsSampler(ctx, onJoin = { j, _ -> joins += j }) { }
        val line = "@J [FLog::Output] ! Joining game '8f2c41aa-1111-2222-3333-444455556666' place 606849621 at 10.36.2.14"
        sampler.parse(listOf("@T 100.0 1.0", line))
        sampler.parse(listOf("@T 101.0 1.0", line)) // the same line from the log file again
        assertEquals(1, joins.size)
        assertEquals(606849621L, joins[0].placeId)
        // The PC wording, from a log file
        val pc = Roblox.parseJoin("[FLog::Output] UDMUX Address = 128.116.97.3, Port = 58123 | RCC Server Address = 10.36.2.14, Port = 58123")!!
        assertEquals("128.116.97.3", pc.ip)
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

    @Test
    fun timeStatsAndSocketsParse() {
        val ts = listOf(
            "totalFrames = 7200",
            "layerName = StatusBar#12",
            "packageName = com.android.systemui",
            "totalFrames = 3",
            "layerName = SurfaceView[com.roblox.client/com.roblox.client.startup.MainGameActivity](BLAST)#4321",
            "packageName = com.roblox.client",
            "totalFrames = 59",
            "layerName = com.roblox.client/com.roblox.client.startup.MainGameActivity#4300",
            "packageName = com.roblox.client",
            "totalFrames = 2",
            "end",
        )
        assertEquals(59, StatsSampler.timeStatsFrames(ts))
        assertNull(StatsSampler.timeStatsFrames(listOf("totalFrames = 100", "layerName = StatusBar#1", "packageName = x", "totalFrames = 5")))

        assertEquals("128.116.97.3", StatsSampler.procNetIp("03617480:E2F1"))
        assertEquals("128.116.97.3", StatsSampler.procNetIp("0000000000000000FFFF000003617480:E2F1"))
        val uid = 10234
        val udp = listOf(
            "  12: 0100A8C0:C5A2 03617480:E2F1 01 00000000:00000000 00:00000000 00000000 10234        0 54321 2 0000000000000000 0",
            "  13: 0100A8C0:C5A3 08080808:0035 01 00000000:00000000 00:00000000 00000000 10234        0 54322 2 0000000000000000 0",
            "  14: 0100A8C0:C5A4 0A0A0A0A:E2F1 01 00000000:00000000 00:00000000 00000000 10234        0 54323 2 0000000000000000 0",
            "  15: 0100A8C0:C5A5 05050505:E2F1 01 00000000:00000000 00:00000000 00000000 10999        0 54324 2 0000000000000000 0",
            "  16: 00000000:C5A6 00000000:0000 07 00000000:00000000 00:00000000 00000000 10234        0 54325 2 0000000000000000 0",
        )
        // Only the public game server: not DNS (port 53), a private address, another app, or unconnected.
        assertEquals("128.116.97.3", StatsSampler.serverFromUdp(udp, uid))
    }

    /** Output of the real loop script, run under mksh against mock Android 15 tools, through the real parser. */
    private fun replay(resource: String): List<Stats> {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sampler = StatsSampler(ctx) { }
        val text = javaClass.classLoader!!.getResource(resource).readText()
        val out = ArrayList<Stats>()
        val block = ArrayList<String>()
        for (l in text.lines()) {
            if (l == "@E") {
                out += sampler.parse(block); block.clear()
            } else block += l
        }
        return out
    }

    @Test
    fun replayAndroid15FrameHistory() {
        val stats = replay("loop-android15.txt")
        assertTrue(stats.size >= 3)
        assertNull(stats[0].fps) // the first reading only sets the baseline
        for (s in stats.drop(1)) {
            assertEquals("frames", s.fpsSource)
            assertTrue("fps ${s.fps}", s.fps!! in 50f..70f)
        }
        assertEquals(true, stats[0].robloxOnScreen)
    }

    @Test
    fun replayTimeStatsFallback() {
        val stats = replay("loop-timestats.txt")
        assertTrue(stats.size >= 2)
        assertNull(stats[0].fps)
        assertEquals("timestats", stats[1].fpsSource)
        assertTrue("fps ${stats[1].fps}", stats[1].fps!! in 40f..70f)
    }

    @Test
    fun adbKeyAndCertificate() {
        val (key, cert) = AdbManager.generate()
        assertEquals("RSA", key.algorithm)
        val x = cert as java.security.cert.X509Certificate
        x.checkValidity()
        x.verify(x.publicKey) // self-signed
        assertTrue(x.subjectX500Principal.name.contains("Nightstrap"))
    }

    @Test
    fun adbWrapAndUnwrap() {
        val w = Adb.wrap("cat > /x && echo ok", "{\"a\": \"b\"}".toByteArray())
        assertTrue(w.startsWith("echo '"))
        assertTrue(w.contains("| base64 -d | { cat > /x && echo ok"))
        assertTrue(w.endsWith("; echo \"@@NSX:$?\""))
        val e = Adb.unwrap("written\nok\n@@NSX:0\n")
        assertEquals(0, e.code)
        assertEquals("written\nok\n", e.out)
        assertEquals(3, Adb.unwrap("nope\n@@NSX:3").code)
        assertEquals(-1, Adb.unwrap("connection dropped").code)
    }

    @Test
    fun angleListsKeepOthers() {
        val (p, v) = RobloxSystem.angleLists(listOf("com.a", Roblox.PKG, "com.b"), listOf("native", "default", "angle"), on = true)
        assertEquals(listOf("com.a", "com.b", Roblox.PKG), p)
        assertEquals(listOf("native", "angle", "angle"), v)
        val (p2, v2) = RobloxSystem.angleLists(p, v, on = false)
        assertEquals(listOf("com.a", "com.b"), p2)
        assertEquals(listOf("native", "angle"), v2)
    }

    /** The startup screen: opens with its options, and Play runs every step without crashing. */
    @Test
    fun playScreenRuns() {
        val c = Robolectric.buildActivity(PlayActivity::class.java, android.content.Intent().putExtra("edit", true)).setup()
        val a = c.get()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        val root = a.window.decorView
        save(draw(root, root.width, root.height), File(File("build/screens").apply { mkdirs() }, "play.png"))
        fun find(v: View, text: String): View? {
            if (v is android.widget.TextView && v.text?.toString() == text) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), text)?.let { return it }
            return null
        }
        find(root, "Play")!!.performClick()
        for (i in 0 until 40) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            if (find(root, "Roblox isn't installed") != null) break
            Thread.sleep(50)
        }
        assertTrue(find(root, "Opening Roblox") != null)
        save(draw(root, root.width, root.height), File("build/screens/play-steps.png"))
    }

    /** Writes the generated shell scripts out, so they can be run against a mock Android shell. */
    @Test
    fun writeScripts() {
        val out = File("build/scripts").apply { mkdirs() }
        File(out, "adb-write.sh").writeText(Adb.wrap("cat > \"${'$'}OUT\" && echo written", "{\n  \"FFlagDebugSkyGray\": \"True\"\n}\n".toByteArray()))
        File(out, "loop.sh").writeText(StatsSampler.script(999999, 10234))
        File(out, "diag.sh").writeText(StatsSampler.diagnostics(10234))
        File(out, "best.sh").writeText(StatsSampler.BEST_LAYER)
        File(out, "gamemode.sh").writeText(GameMode.script(50, 60, 1))
    }

    @Test
    fun scriptCutsAndroid15LayerNames() {
        // The sed in the layer list turns Android 15's RequestedLayerState{...} into the bare name.
        val script = StatsSampler.script(1234, 10234)
        assertTrue(script.contains("sed -e 's/^RequestedLayerState{//' -e 's/\\(#[0-9][0-9]*\\).*$/\\1/'"))
        assertTrue(!script.contains("1013"))
        val line = "RequestedLayerState{SurfaceView[com.roblox.client/com.roblox.client.startup.MainGameActivity](BLAST)#4321 parentId=4320 z=-2}"
        val cut = line.removePrefix("RequestedLayerState{").replace(Regex("(#[0-9]+).*$"), "$1")
        assertEquals("SurfaceView[com.roblox.client/com.roblox.client.startup.MainGameActivity](BLAST)#4321", cut)
    }

    /** Taps Browse, opens the real library dialog, picks a category, and draws it. */
    @Test
    fun flagLibraryOpens() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun find(v: View, text: String): View? {
            if (v is android.widget.TextView && v.text?.toString() == text) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), text)?.let { return it }
            return null
        }
        val browse = find(a.window.decorView, "Browse")!!
        browse.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog()!!
        assertTrue(d.isShowing)
        val root = d.window!!.decorView
        find(root, "Textures")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(find(root, "DFIntTextureQualityOverride") != null)
        find(root, "FPS: 0")!!.performClick() // adds DFIntTextureQualityOverride = 0
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("0", a.store["DFIntTextureQualityOverride"])
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1233, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val b = Bitmap.createBitmap(root.measuredWidth, root.measuredHeight, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFF202020.toInt())
        root.draw(c)
        save(b, File(File("build/screens").apply { mkdirs() }, "library.png"))
        a.store.set("DFIntTextureQualityOverride", null)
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
        for ((i, name) in listOf("flags", "launch", "roblox", "overlay", "setup").withIndex()) {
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
