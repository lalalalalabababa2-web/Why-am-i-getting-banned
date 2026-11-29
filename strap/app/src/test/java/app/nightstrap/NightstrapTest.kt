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

    /** Runs [script] under mksh with the mock Android tools in test resources; null when mksh isn't installed. */
    private fun mksh(script: String, state: File): String? {
        val sh = listOf("/usr/bin/mksh", "/bin/mksh", "/system/bin/sh").firstOrNull { File(it).canExecute() } ?: return null
        val bin = java.nio.file.Files.createTempDirectory("mockbin").toFile()
        for (tool in listOf("settings", "wm", "cmd", "getprop", "dumpsys", "id", "logcat", "pidof")) {
            val body = javaClass.classLoader!!.getResource("mock/$tool").readText()
            File(bin, tool).apply { writeText("#!$sh\n$body"); setExecutable(true) }
        }
        val pb = ProcessBuilder(sh, "-c", script).redirectErrorStream(true)
        pb.environment()["PATH"] = bin.absolutePath + ":" + System.getenv("PATH")
        pb.environment()["MOCK_STATE"] = state.absolutePath
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out
    }

    private fun stateOf(dir: File) = dir.listFiles()!!.associate { it.name to it.readText().trim() }

    private fun sampleSnapshot() = Perf.Snapshot.parse(
        """
        system.screen_off_timeout=30000
        system.min_refresh_rate=60.0
        system.screen_brightness_mode=1
        global.window_animation_scale=0.0
        global.transition_animation_scale=0.0
        global.animator_duration_scale=0.0
        global.low_power=1
        global.private_dns_mode=hostname
        global.private_dns_specifier=dns.google
        global.cached_apps_freezer=disabled
        secure.accessibility_display_daltonizer_enabled=1
        secure.accessibility_display_daltonizer=13
        wm.size.physical=1080x2400
        wm.size.override=756x1680
        wm.density.physical=420
        wm.density.override=294
        prop.msaa=true
        thermal.override=IsStatusOverride: true
        id=2000
        cpu.gov=schedutil
        cpu.govs=schedutil performance powersave bad;name
        """.trimIndent(),
    )

    @Test
    fun snapshotReadsThePhone() {
        val s = sampleSnapshot()
        assertEquals(Perf.Resolution(1080, 2400), s.physicalSize)
        assertEquals(70, s.scale)
        assertEquals(100, s.zoom)
        assertTrue(s.animationsOff)
        assertTrue(s.batterySaver)
        assertTrue(!s.freezer)
        assertTrue(s.msaa)
        assertTrue(s.thermalOverride)
        assertTrue(!s.root)
        assertEquals(13, s.daltonizer)
        assertEquals(3, Perf.dnsIndex(s))
        assertEquals(listOf("schedutil", "performance", "powersave"), s.governors)
        assertNull(Perf.pinnedRate(s))
        // Render resolution scales size and density together, to even pixel counts.
        assertEquals("wm size 864x1920 && wm density 336", Perf.scaleCommand(s, 80))
        assertEquals("wm size reset; wm density reset", Perf.scaleCommand(s, 100))
        assertEquals("wm size 756x1680; wm density 294", Perf.undoScaleCommand(s))
        assertEquals("wm density 235", Perf.zoomCommand(s, 80))
        assertTrue(Perf.sfOk("Result: Parcel(NULL)"))
        assertTrue(!Perf.sfOk("Result: Parcel(ffffffb5 '....')"))
        assertTrue(!Perf.sfOk("service: not found"))
    }

    /** The real snapshot script against mock tools, then every automation applied and undone: the phone ends as it began. */
    @Test
    fun automationsUndoExactly() {
        val state = java.nio.file.Files.createTempDirectory("phone").toFile()
        val start = mapOf(
            "system.screen_off_timeout" to "30000", "system.min_refresh_rate" to "60.0",
            "global.window_animation_scale" to "1.0", "global.transition_animation_scale" to "1.0",
            "global.low_power" to "1", "global.heads_up_notifications_enabled" to "1",
            "global.wifi_scan_always_enabled" to "1", "global.ble_scan_always_enabled" to "0",
            "global.zen_mode" to "0", "global.private_dns_mode" to "opportunistic",
        )
        start.forEach { (k, v) -> File(state, k).writeText("$v\n") }
        val snapOut = mksh(Perf.SNAPSHOT, state)
        org.junit.Assume.assumeTrue("mksh not installed", snapOut != null)
        val s = Perf.Snapshot.parse(snapOut!!)
        assertEquals("30000", s["system.screen_off_timeout"])
        assertEquals(Perf.Resolution(1080, 2400), s.physicalSize)
        assertNull(s.overrideSize)
        assertEquals(420, s.physicalDensity)
        assertEquals(100, s.scale)
        assertTrue(s.batterySaver)
        assertTrue(s.thermalOverride)
        assertEquals("2000", s["id"])

        val o = OverlaySettings(ApplicationProvider.getApplicationContext()).apply {
            dnd = true; maxRefresh = true; disableAnimations = true; performanceMode = true
            lowerResolution = 70; keepScreenOn = true; blockHeadsUp = true; noScans = true; boostPriority = true
        }
        val plan = PlayAutomations.plan(o, s, 120f, root = false)
        assertEquals(8, plan.size) // no priority boost without root
        mksh(plan.joinToString("\n") { it.second }, state)
        val during = stateOf(state)
        assertEquals(Int.MAX_VALUE.toString(), during["system.screen_off_timeout"])
        assertEquals("0", during["global.animator_duration_scale"])
        assertEquals("0", during["global.low_power"])
        assertEquals("756x1680", during["wm.size"])
        assertEquals("294", during["wm.density"])
        assertEquals("120.0", during["system.peak_refresh_rate"])
        assertEquals("1", during["global.zen_mode"])
        // Undo newest first, as PlayAutomations does.
        mksh(plan.reversed().joinToString("\n") { it.third }, state)
        assertEquals(start, stateOf(state))

        // Already in the wanted state: nothing to do, nothing to undo.
        val again = Perf.Snapshot.parse(mksh(Perf.SNAPSHOT, state)!!)
        o.performanceMode = true
        File(state, "global.low_power").writeText("0\n")
        assertTrue(PlayAutomations.plan(o, Perf.Snapshot.parse(mksh(Perf.SNAPSHOT, state)!!), 120f, false).none { it.first == "battery saver off" })
        assertTrue(again.values.isNotEmpty())
    }

    @Test
    fun crashReportAndScripts() {
        val state = java.nio.file.Files.createTempDirectory("phone").toFile()
        val none = mksh(Perf.CRASHES, state)
        org.junit.Assume.assumeTrue("mksh not installed", none != null)
        assertEquals("No crashes, freezes or kills of Roblox in the system log.", none!!.trim())
        File(state.absolutePath + ".events").writeText(
            "11-29 05:10:01.000 I/am_kill ( 1234): [0,8812,com.roblox.client,900,excessive cpu]\n" +
                "11-29 05:10:02.000 I/am_kill ( 1234): [0,9000,com.other.app,900,empty]\n",
        )
        val some = mksh(Perf.CRASHES, state)!!
        assertTrue(some.contains("excessive cpu"))
        assertTrue(!some.contains("com.other.app"))
        assertTrue(mksh(Perf.boostScript(), state)!!.contains("@none"))
        // Through the built-in ADB wrapper too: the exit-code marker must survive every script.
        for (script in listOf(Perf.boostScript(), Perf.SNAPSHOT, Perf.CRASHES, Perf.freeRamScript(), GameSettings.FIND)) {
            val e = Adb.unwrap(mksh(Adb.wrap(script, null), state)!!)
            assertEquals(script.take(40), 0, e.code)
        }
    }

    @Test
    fun thermalReadsNicely() {
        val t = Perf.formatThermal(
            """
            @Z cpu-0-0-usr 45200
            @Z battery 31000
            @Z bogus 0
            @H Thermal Status: 1
            @H Temperature{mValue=44.5, mType=0, mName=CPU0, mStatus=1}
            """.trimIndent(),
        )
        assertTrue(t, t.startsWith("Android's thermal status: light"))
        assertTrue(t, t.contains("CPU0") && t.contains("44.5 °C"))
        assertTrue(t, t.contains("cpu-0-0-usr") && t.contains("45.2 °C"))
        assertTrue(t, !t.contains("bogus"))
    }

    @Test
    fun gameSettingsEditInPlace() {
        val xml = """
            <roblox xmlns:xmime="http://www.w3.org/2005/05/xmlmime" version="4">
            	<External>null</External>
            	<Item class="UserGameSettings" referent="RBX0">
            		<Properties>
            			<bool name="AllTutorialsDisabled">false</bool>
            			<int name="FramerateCap">-1</int>
            			<float name="MasterVolume">0.8</float>
            			<token name="SavedQualityLevel">3</token>
            			<string name="StartScreenPosition">a &amp; b</string>
            			<Vector2 name="MouseSensitivityFirstPerson"><X>1</X><Y>1</Y></Vector2>
            		</Properties>
            	</Item>
            </roblox>
        """.trimIndent()
        val props = GameSettings.parse(xml)
        assertEquals(listOf("AllTutorialsDisabled", "FramerateCap", "MasterVolume", "SavedQualityLevel", "StartScreenPosition"), props.map { it.name })
        assertEquals("a & b", props.last().value)
        val q = GameSettings.set(xml, "SavedQualityLevel", "10")
        assertEquals("10", GameSettings.parse(q).first { it.name == "SavedQualityLevel" }.value)
        assertEquals(xml.replace(">3</token>", ">10</token>"), q)
        val sTxt = GameSettings.set(xml, "StartScreenPosition", "x<y")
        assertTrue(sTxt.contains(">x&lt;y</string>"))
        assertEquals(xml, GameSettings.set(xml, "NoSuchThing", "1"))
        assertTrue(GameSettings.valid("token", "10"))
        assertTrue(!GameSettings.valid("int", "ten"))
        assertTrue(!GameSettings.valid("bool", "yes"))
        assertTrue(GameSettings.valid("float", "0.25"))
        assertTrue(GameSettings.FIND.contains("GlobalBasicSettings_*.xml"))
    }

    /** The Roblox tab's phone controls filled from a snapshot, drawn full length. */
    @Test
    fun robloxTabWithAccessDraws() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val page = RobloxPage(a)
        page.showSnapshot(Method.SHIZUKU, sampleSnapshot())
        page.showGameSettings(
            "/data/data/com.roblox.client/files/appData/LocalStorage/GlobalBasicSettings_13.xml",
            "<roblox version=\"4\"><Item class=\"UserGameSettings\"><Properties>" +
                "<int name=\"FramerateCap\">-1</int><float name=\"MasterVolume\">0.5</float>" +
                "<token name=\"SavedQualityLevel\">7</token><bool name=\"ReducedMotion\">false</bool>" +
                "</Properties></Item></roblox>",
        )
        val content = (page.view as ScrollView).getChildAt(0)
        val w = 1233
        content.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        content.layout(0, 0, w, content.measuredHeight)
        val b = Bitmap.createBitmap(w, content.measuredHeight, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(C.bg); content.draw(this) }
        save(b, File(File("build/screens").apply { mkdirs() }, "roblox-access.png"))
        fun texts(v: View): List<String> = when (v) {
            is android.widget.TextView -> listOf(v.text.toString())
            is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
            else -> emptyList()
        }
        val all = texts(content)
        assertTrue(all.none { it.startsWith("Couldn't show this") })
        assertTrue("Screen 756 × 1680" in all)
        assertTrue("Graphics quality" in all && "Current: -1" in all && "4 values in the file" in all)
        // Without root the governor chips stay hidden and a "needs root" row stands in.
        assertTrue("schedutil" !in all)
        assertTrue(all.any { it.startsWith("Priority boost") })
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
