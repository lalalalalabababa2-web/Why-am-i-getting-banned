package app.bottrain

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Captures the screen, finds enemies in each frame, and draws them over the game.
 *
 * Screen -> VirtualDisplay (mirror, long side 1280 px) -> ImageReader -> Detector -> Tracker
 * -> OverlayView (scaled back to screen pixels), and the Recorder if recording is on.
 *
 * Two threads share the work, so the model never waits for the CPU's part:
 * - The capture thread ("bot-capture") takes every frame the screen sends and measures the camera's
 *   turn on it ([CameraMotion]). When the model will soon want a new frame, it also copies the
 *   frame and prepares the model input from it (letterbox, floats) into a free [Slot].
 * - The model thread ("bot-detect"), which owns the GPU delegate, takes the newest prepared slot and
 *   runs the model, decode and NMS, the tracker and the recorder, and hands the boxes to the
 *   overlay. Meanwhile the capture thread prepares the next frame.
 * Only the newest prepared frame waits for the model; older ones are dropped, never queued.
 */
class TrackerService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_STOP = "app.bottrain.STOP"
        const val PREFS = "settings"
        /** Set while the GPU starts. Still set when the app next opens: the GPU took it down. */
        const val GPU_STARTING = "gpu_starting"
        const val START_AFTER_MS = 700L  // the model starts this long after the overlay is up
        @Volatile var running = false
            private set

        private const val TAG = "BotTrain"
        private const val CHANNEL = "tracker"
        private const val CAPTURE_LONG_SIDE = 1280
        private const val ZOOM_MAX_H = 0.15f  // zoom-pass boxes taller than this share of the screen are ignored
        private const val SLOTS = 3  // one with the model, one ready for it, one being prepared
        private const val CAM_EVERY_MS = 6  // the camera and the enemies are measured on every frame, up to 120 a second
    }

    /** One frame on its way to the model: the frame itself (the recorder draws it, with the boxes
     *  found on it) and the model input made from it. */
    private class Slot {
        var frame: Bitmap? = null
        var input: InputBuffer? = null
        var lb: Letterbox? = null
        var w = 0
        var h = 0
        var capturedAt = 0L
        var gen = 0          // which ImageReader it came from: a new one means the screen rotated
        var index = 0L       // how many frames the model had taken before this one: decides the zoom pass
        var zoomPass = false
        var zoomRight = false  // which half of the screen the zoom pass looks at
        var usedAt = 0L      // when last claimed or released, so the longest-idle free slot is reused
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var worker: HandlerThread  // the model thread
    private lateinit var workerHandler: Handler
    private lateinit var capture: HandlerThread  // the capture thread
    private lateinit var captureHandler: Handler
    private lateinit var windowContext: Context
    private lateinit var wm: WindowManager

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: OverlayView? = null
    private var detector: Detector? = null
    private var recorder: Recorder? = null
    private val tracker = Tracker()
    private val camera = CameraMotion()
    private val followers = Followers(camera)

    private var screenW = 0
    private var screenH = 0
    private var capW = 0
    private var capH = 0
    private var gen = 0  // main thread: ImageReaders made so far

    private var accurate = false  // the bigger, slower model
    private var minConf = 0.3f
    private var showBodies = false
    private var zoom = true
    private var backend = "gpu"

    // Hand-over between the capture thread and the model thread, all guarded by [lock].
    private val lock = Any()
    private val slots = Array(SLOTS) { Slot() }
    private var ready: Slot? = null    // the newest prepared frame, not yet taken by the model
    private var busy: Slot? = null     // the frame the model thread is working on
    private var busySince = 0L         // when the model thread took it (uptime ms)
    private var cycleMs = 0f           // the model thread's time per frame (average)
    private var cycleDevMs = 0f        // and how far one frame's time is from that (average)
    private var taken = 0L             // frames the model thread has taken
    private var kicked = false         // a processNext() is posted or running
    private var stopped = false
    private var stamp = 0L
    @Volatile private var spec: InputSpec? = null  // the model's input, once it has started

    // Capture thread.
    private val prep = FramePrep()
    private var lbW = 0
    private var lbH = 0
    private var lbSpec: InputSpec? = null
    private lateinit var lbFull: Letterbox
    private lateinit var lbZoomLeft: Letterbox
    private lateinit var lbZoomRight: Letterbox
    private var lastImageAt = 0L
    private var frameGapMs = 16f
    @Volatile private var prepMs = 0f  // average time to copy and prepare a frame
    private var lastCamAt = 0L
    @Volatile private var camMs = 0f   // average time to measure the camera's turn on a frame
    @Volatile private var followMs = 0f  // average time to follow the enemies on a frame

    // Model thread.
    private var fps = 0f
    private var frameMs = 100f
    private var lastFrameAt = 0L
    private var modelMs = 0f
    private var postMs = 0f
    private var lastGen = 0
    private var prevCapturedAt = 0L
    private val camNow = PointF()
    private val camThen = PointF()
    private val processTask = Runnable { processNext() }

    // Start-up, shown on the status line until the first boxes come.
    @Volatile private var startStep = "waiting for the screen"
    @Volatile private var gotResult = false
    @Volatile private var overlayUpAt = 0L   // when the overlay first drew, uptime ms
    private var modelStartPosted = false     // capture thread
    private var modelPrefs: android.content.SharedPreferences? = null
    private var startedAt = 0L
    private val startTicker = object : Runnable {
        override fun run() {
            if (!running || gotResult) return
            val secs = (SystemClock.uptimeMillis() - startedAt) / 1000
            val what = when (backend) { "gpu" -> "GPU"; "nnapi" -> "AI chip"; else -> "CPU" }
            overlay?.setStatus("Bot Train  starting the AI on the $what... $secs s  $startStep")
            main.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running || intent == null) return START_NOT_STICKY

        CrashLog.install(this)
        // Android requires the foreground notification before the capture starts.
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = data?.let { mpm.getMediaProjection(code, it) }
        if (p == null) {
            Toast.makeText(this, "Screen capture wasn't allowed", Toast.LENGTH_SHORT).show()
            stopSelf()
            return START_NOT_STICKY
        }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopSelf()
        }, main)

        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        minConf = prefs.getInt("conf", 30) / 100f
        showBodies = prefs.getBoolean("bodies", false)
        zoom = prefs.getBoolean("zoom", true)
        backend = prefs.getString("backend", "gpu") ?: "gpu"
        accurate = prefs.getString("model", "fast") == "accurate"
        val record = prefs.getBoolean("record", false)

        val dm = getSystemService(DisplayManager::class.java)
        windowContext = createDisplayContext(dm.getDisplay(Display.DEFAULT_DISPLAY))
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        wm = windowContext.getSystemService(WindowManager::class.java)

        worker = HandlerThread("bot-detect").apply { start() }
        workerHandler = Handler(worker.looper)
        capture = HandlerThread("bot-capture").apply { start() }
        captureHandler = Handler(capture.looper)

        val det = try {
            Detector.create(this, backend, if (accurate) Detector.ACCURATE else Detector.FAST)
        } catch (e: Throwable) {
            Log.e(TAG, "model failed to load", e)
            Toast.makeText(this, "Model failed to load: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        detector = det
        // The model is started by the capture thread once the overlay is on screen and frames
        // come in (see [onImage]): starting the GPU while the overlay and the screen capture set
        // up their own graphics stopped the app on a Galaxy S24 FE.
        modelPrefs = prefs

        measure()
        addOverlay()
        startedAt = SystemClock.uptimeMillis()
        main.post(startTicker)
        startCapture()
        if (record) {
            val density = resources.displayMetrics.density * capW / screenW
            workerHandler.post {
                recorder = runCatching { Recorder(this, capW, capH, density) }
                    .onFailure { Log.e(TAG, "recorder failed", it) }
                    .getOrNull()
            }
        }
        running = true
        return START_NOT_STICKY
    }

    /** Model thread: starts the model (the GPU delegate is made, used and closed on this thread).
     *  Until it has started (seconds, the first time after an install) frames are only measured
     *  for the camera. */
    private fun startModel() {
        if (synchronized(lock) { stopped }) return
        val det = detector ?: return
        val prefs = modelPrefs
        val gpu = det as? GpuDetector
        gpu?.step = { startStep = it }
        if (gpu != null) prefs?.edit()?.putBoolean(GPU_STARTING, true)?.commit()
        try {
            det.start()
        } catch (e: Throwable) {
            Log.e(TAG, "the AI failed to start", e)
            main.post {
                Toast.makeText(this, "The AI failed to start: ${e.message}", Toast.LENGTH_LONG).show()
                stopSelf()
            }
            return
        } finally {
            gpu?.step = null
            if (gpu != null) prefs?.edit()?.putBoolean(GPU_STARTING, false)?.commit()
        }
        gpu?.failure?.let { why ->
            main.post { Toast.makeText(this, "GPU failed ($why), using the CPU", Toast.LENGTH_LONG).show() }
        }
        spec = det.input
    }

    /** Full display size in the current rotation, and the capture size with the same shape. */
    private fun measure() {
        val bounds = wm.maximumWindowMetrics.bounds
        screenW = bounds.width()
        screenH = bounds.height()
        val scale = CAPTURE_LONG_SIDE.toFloat() / maxOf(screenW, screenH)
        // Multiples of 16 keep video encoders happy.
        capW = ((screenW * scale / 16f).roundToInt() * 16).coerceAtLeast(16)
        capH = ((screenH * scale / 16f).roundToInt() * 16).coerceAtLeast(16)
    }

    private fun overlayParams() = WindowManager.LayoutParams(
        screenW, screenH,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = android.view.Gravity.TOP or android.view.Gravity.START
        x = 0
        y = 0
        // Android 12+ only passes touches through an overlay from another app if it is at most
        // 80% opaque; without this the game would stop receiving taps.
        alpha = 0.8f
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        title = "Bot Train overlay"
    }

    private fun addOverlay() {
        val view = OverlayView(windowContext, showBodies, camera, followers)
        view.onFirstDraw = { if (overlayUpAt == 0L) overlayUpAt = SystemClock.uptimeMillis() }
        wm.addView(view, overlayParams())
        overlay = view
    }

    private fun startCapture() {
        val r = newReader()
        reader = r
        display = projection?.createVirtualDisplay(
            "bot-train", capW, capH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main,
        )
    }

    /** An ImageReader of the capture size, handing its frames to the capture thread. */
    private fun newReader(): ImageReader {
        val g = ++gen
        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ onImage(it, g) }, captureHandler)
        return r
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!running) return
        main.post { reconfigure() }
    }

    /** The phone rotated: resize the capture and the overlay to the new screen shape. */
    private fun reconfigure() {
        if (!running) return
        val oldW = screenW
        val oldH = screenH
        measure()
        if (screenW == oldW && screenH == oldH) return
        // The camera measure starts afresh. The tracker is the model thread's: it clears it, and
        // forgets the last frame's time, at the first frame from the new reader, since frames of
        // the old size may still be on their way.
        camera.reset()
        overlay?.let { wm.updateViewLayout(it, overlayParams()) }
        val old = reader
        val r = newReader()
        reader = r
        display?.resize(capW, capH, resources.displayMetrics.densityDpi)
        display?.surface = r.surface
        captureHandler.post { old?.close() }
    }

    /** Capture thread: every frame the screen sends. */
    private fun onImage(r: ImageReader, gen: Int) {
        val image = try {
            r.acquireLatestImage()
        } catch (e: IllegalStateException) {
            null  // reader closed during a rotation
        } ?: return
        val t = SystemClock.uptimeMillis()
        if (lastImageAt > 0) frameGapMs = frameGapMs * 0.9f + (t - lastImageAt).coerceIn(1, 100) * 0.1f
        lastImageAt = t
        val w = image.width
        val h = image.height
        val s = spec  // null while the model starts: frames are only measured then
        if (s == null && !modelStartPosted && overlayUpAt != 0L && t - overlayUpAt >= START_AFTER_MS) {
            modelStartPosted = true
            workerHandler.post { startModel() }
        }
        var slot: Slot? = null
        var prepStart = 0L
        try {
            val plane = image.planes[0]
            if (s != null) slot = claim(t)
            // Every frame the model takes is measured (its boxes are moved from its own time);
            // others only often enough for smooth boxes, so this leaves the CPU to the game and AI.
            if (slot != null || t - lastCamAt >= CAM_EVERY_MS) {
                lastCamAt = t
                val c0 = System.nanoTime()
                camera.onFrame(plane.buffer, plane.rowStride, plane.pixelStride, w, h, t)
                val c1 = System.nanoTime()
                camMs = ema(camMs, (c1 - c0) / 1e6f)
                followers.onFrame(plane.buffer, plane.rowStride, plane.pixelStride, w, h, t)
                followMs = ema(followMs, (System.nanoTime() - c1) / 1e6f)
            }
            if (slot != null) {
                prepStart = System.nanoTime()
                copy(plane, h, slot)
            }
        } finally {
            image.close()  // back to the screen right away, copied first if the model takes it
        }
        if (s == null || slot == null) return

        try {
            val lb = letterbox(w, h, slot, s)
            val input = slot.input?.takeIf { it.spec === s } ?: InputBuffer(s).also { slot.input = it }
            prep.prepare(slot.frame!!, lb, input)
            slot.lb = lb
            slot.w = w
            slot.h = h
            slot.capturedAt = t
            slot.gen = gen
        } catch (e: Throwable) {
            Log.e(TAG, "frame prep failed", e)
            val msg = "Bot Train  error: ${e.javaClass.simpleName}: ${e.message?.take(80)}"
            main.post { overlay?.setStatus(msg) }
            return
        }
        prepMs = ema(prepMs, (System.nanoTime() - prepStart) / 1e6f)
        publish(slot)
    }

    /** Capture thread: a free slot for the frame captured at [now], or null if the model is
     *  better served by a later frame, or is stopping. */
    private fun claim(now: Long): Slot? {
        synchronized(lock) {
            if (stopped || !wanted(now)) return null
            var pick: Slot? = null
            for (s in slots) {
                if (s === ready || s === busy) continue
                if (pick == null || s.usedAt < pick.usedAt) pick = s
            }
            pick?.apply {
                usedAt = ++stamp
                index = taken
                zoomPass = zoom && taken % 3 == 2L
                zoomRight = taken / 3 % 2 == 1L
            }
            return pick
        }
    }

    /**
     * Whether to prepare the frame captured at [now] (holding [lock]). The screen sends frames
     * faster than the model takes them, and preparing one costs a few ms of CPU the game could
     * use, so only a frame that will be the newest ready one when the model next asks is prepared:
     * when the model is idle, or near the end of its current frame, once the next frame might not
     * be ready in time (allowing for the model finishing early by its usual spread). A ready frame
     * is replaced only if the new one will be ready before the model asks, or, when the model runs
     * late, once the ready frame is two frames old.
     */
    private fun wanted(now: Long): Boolean {
        val r = ready
        if (busy == null) return r == null
        val left = busySince + cycleMs - now  // ms until the model should be done
        val lead = frameGapMs + prepMs + 2f * cycleDevMs + 2f
        return when {
            left > lead -> false
            r == null -> true
            left >= prepMs -> true
            else -> left < 0f && now - r.capturedAt > 2 * frameGapMs
        }
    }

    /** Capture thread: copies the frame into [slot]'s bitmap, which the recorder draws later. */
    private fun copy(plane: Image.Plane, h: Int, slot: Slot) {
        val bmpW = plane.rowStride / plane.pixelStride
        var bmp = slot.frame
        if (bmp == null || bmp.width != bmpW || bmp.height != h) {
            bmp = Bitmap.createBitmap(bmpW, h, Bitmap.Config.ARGB_8888)
            slot.frame = bmp
        }
        bmp.copyPixelsFromBuffer(plane.buffer)
    }

    /** Capture thread: where the full view or the zoom pass of a [w] x [h] frame goes in the
     *  model's input, worked out once per size. */
    private fun letterbox(w: Int, h: Int, slot: Slot, spec: InputSpec): Letterbox {
        if (w != lbW || h != lbH || spec !== lbSpec) {
            lbW = w
            lbH = h
            lbSpec = spec
            lbFull = Letterbox(Rect(0, 0, w, h), spec)
            // Every third frame looks at one half of the middle band of the screen (where the
            // horizon and far-away enemies are), left and right in turn, both over the crosshair,
            // at twice the detail: far-away enemies are too small to find in the full view.
            val top = (h * 0.14f).toInt()
            val bottom = (h * 0.6f).toInt()
            lbZoomLeft = Letterbox(Rect((w * 0.06f).toInt(), top, (w * 0.54f).toInt(), bottom), spec)
            lbZoomRight = Letterbox(Rect((w * 0.46f).toInt(), top, (w * 0.94f).toInt(), bottom), spec)
        }
        return when {
            !slot.zoomPass -> lbFull
            slot.zoomRight -> lbZoomRight
            else -> lbZoomLeft
        }
    }

    /** Capture thread: [slot] is ready for the model, in place of any older ready frame. */
    private fun publish(slot: Slot) {
        val kick = synchronized(lock) {
            // If the model took another frame meanwhile, this one's zoom turn is out of date; a
            // newer frame is prepared for the model's next turn.
            if (stopped || slot.index != taken) return
            ready = slot
            if (kicked) false else {
                kicked = true
                true
            }
        }
        if (kick) workerHandler.post(processTask)
    }

    /** Model thread: runs the newest ready frame, if there is one. */
    private fun processNext() {
        val slot = synchronized(lock) {
            val s = ready
            if (stopped || s == null) {
                kicked = false
                return
            }
            ready = null
            busy = s
            busySince = SystemClock.uptimeMillis()
            taken++
            s
        }
        val start = System.nanoTime()
        try {
            process(slot)
        } catch (e: Throwable) {
            // Show it instead of taking the app down; the next frame tries again.
            Log.e(TAG, "frame failed", e)
            val msg = "Bot Train  error: ${e.javaClass.simpleName}: ${e.message?.take(80)}"
            main.post { overlay?.setStatus(msg) }
        } finally {
            val again = synchronized(lock) {
                busy = null
                slot.usedAt = ++stamp
                val c = (System.nanoTime() - start) / 1e6f
                if (cycleMs > 0f) cycleDevMs = ema(cycleDevMs, abs(c - cycleMs))
                cycleMs = ema(cycleMs, c)
                if (!stopped && ready != null) true else {
                    kicked = false
                    false
                }
            }
            // One frame per message, so the recorder's start and the shutdown get their turn.
            if (again) workerHandler.post(processTask)
        }
    }

    /** Model thread: one frame through the model, the tracker, the recorder and the overlay. */
    private fun process(slot: Slot) {
        val det = detector ?: return
        val bmp = slot.frame ?: return
        val input = slot.input ?: return
        val lb = slot.lb ?: return
        val w = slot.w
        val h = slot.h
        val capturedAt = slot.capturedAt
        if (slot.gen != lastGen) {
            // The first frame, or the first since the phone rotated: start afresh.
            lastGen = slot.gen
            tracker.clear()
            prevCapturedAt = 0L
        }

        if (input.spec !== det.input) return  // prepared for the GPU before the CPU took over
        val t0 = System.nanoTime()
        val out = try {
            det.infer(input)
        } catch (e: Throwable) {
            val gpu = det as? GpuDetector
            if (gpu == null || gpu.failure != null) throw e
            Log.e(TAG, "GPU failed while running", e)
            gpu.useCpu(e)
            spec = det.input
            main.post { Toast.makeText(this, "GPU failed (${gpu.failure}), using the CPU", Toast.LENGTH_LONG).show() }
            return
        }
        val t1 = System.nanoTime()
        val found = Detector.decode(out, lb, minConf)
        val dets = if (slot.zoomPass) {
            // The zoom is for far-away enemies only. A near enemy's box from the zoom differs a
            // little from the full view's, and taking both every few frames makes it wobble; a box
            // cut off by the zoom's edge is a near enemy only partly inside. The full view has those.
            val zoomRegion = lb.region
            val m = 3f
            val far = h * ZOOM_MAX_H
            found.filter {
                it.box.height() < far &&
                    it.box.left > zoomRegion.left + m && it.box.right < zoomRegion.right - m &&
                    it.box.top > zoomRegion.top + m && it.box.bottom < zoomRegion.bottom - m
            }
        } else {
            found
        }
        // How far the picture slid since the last model frame (camera turns), for the tracker.
        var camDx = 0f
        var camDy = 0f
        if (prevCapturedAt != 0L) {
            camera.shiftAt(capturedAt, camNow)
            camera.shiftAt(prevCapturedAt, camThen)
            camDx = camNow.x - camThen.x
            camDy = camNow.y - camThen.y
        }
        val prevAt = prevCapturedAt
        prevCapturedAt = capturedAt
        // Each enemy is looked for where its follower saw it go since the last AI frame; an
        // enemy without one, where the camera turn and its speed put it.
        val tracks = tracker.update(SelfFilter.keep(dets, w, h), camDx, camDy, { id, out ->
            prevAt != 0L && followers.moved(id, prevAt, capturedAt, out)
        }, w, h)
        followers.anchor(anchors(tracks), capturedAt)
        recorder?.drawFrame(bmp, w, h, tracks, showBodies)

        val now = SystemClock.uptimeMillis()
        if (lastFrameAt > 0) {
            val dt = (now - lastFrameAt).coerceAtLeast(1).toFloat()
            frameMs = frameMs * 0.9f + dt * 0.1f
            fps = 1000f / frameMs
        }
        lastFrameAt = now

        val snapshot = tracks.map { it.copy() }
        val enemies = snapshot.map { it.player }.toSet().size
        modelMs = ema(modelMs, (t1 - t0) / 1e6f)
        postMs = ema(postMs, (System.nanoTime() - t1) / 1e6f)
        val screenFps = overlay?.drawRate()?.roundToInt() ?: 0
        val status = "Bot Train  screen $screenFps fps  AI ${fps.roundToInt()}/s " +
            "(${if (accurate) "Accurate" else "Fast"}, ${det.backend})" +
            "  prep ${prepMs.roundToInt()} ms  model ${modelMs.roundToInt()} ms" +
            "  post ${postMs.roundToInt()} ms  cam ${camMs.roundToInt()} ms" +
            "  follow ${"%.1f".format(followMs)} ms" +
            "  enemies $enemies" +
            (if (recorder != null) "  ● REC" else "") +
            ((det as? GpuDetector)?.failure?.let { "  GPU error: $it" } ?: "")
        gotResult = true
        val sx = screenW.toFloat() / w
        val sy = screenH.toFloat() / h
        val ms = frameMs
        main.post { overlay?.show(snapshot, capturedAt, ms, sx, sy, status) }
    }

    /** The enemies to follow between AI frames: each body, and each head that sits on no body
     *  (a head on a body moves with the body's follower). Nearest (biggest) first. */
    private fun anchors(tracks: List<Track>): List<Anchor> {
        val bodies = tracks.filter { it.cls == Detector.BODY }
        val players = bodies.mapTo(HashSet()) { it.player }
        return tracks
            .filter { it.cls == Detector.BODY || it.player !in players }
            .sortedByDescending { it.box.height() }
            .map { Anchor(it.id, it.cls, it.box.centerX(), it.box.centerY(), it.box.width(), it.box.height(), it.misses == 0) }
    }

    /** A running average that starts at the first value. */
    private fun ema(avg: Float, x: Float) = if (avg == 0f) x else avg * 0.9f + x * 0.1f

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Tracker running", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, TrackerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_target)
            .setContentTitle("Bot Train is running")
            .setContentText("Tap Stop to end tracking" + if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("record", false)) " and save the video" else "")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        synchronized(lock) { stopped = true }
        display?.release()
        display = null
        projection?.stop()
        projection = null
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
        val r = reader
        reader = null
        if (::capture.isInitialized) {
            // Close the reader on the capture thread, after the frame it may be preparing.
            captureHandler.post {
                r?.close()
                capture.quitSafely()
            }
        }
        if (::worker.isInitialized) {
            // Finish the video and free the model on the model thread, after its last frame.
            workerHandler.post {
                recorder?.let { rec ->
                    rec.finish()
                    main.post { Toast.makeText(this, "Video saved to Movies/Bot Train", Toast.LENGTH_LONG).show() }
                }
                recorder = null
                detector?.close()
                detector = null
                worker.quitSafely()
            }
        }
        super.onDestroy()
    }
}
