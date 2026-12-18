package app.fftracker.overlay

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
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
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
import kotlin.math.roundToInt

/**
 * Captures the screen, finds enemies in each frame, and draws them over the game.
 *
 * Screen -> VirtualDisplay (mirror, long side 1280 px) -> ImageReader -> Detector -> Tracker
 * -> OverlayView (scaled back to screen pixels), and the Recorder if recording is on.
 * Frames are taken as fast as detection finishes; older frames are dropped.
 */
class TrackerService : Service() {
    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_STOP = "app.fftracker.overlay.STOP"
        const val PREFS = "settings"
        @Volatile var running = false
            private set

        private const val TAG = "FFTracker"
        private const val CHANNEL = "tracker"
        private const val CAPTURE_LONG_SIDE = 1280
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var worker: HandlerThread
    private lateinit var workerHandler: Handler
    private lateinit var windowContext: Context
    private lateinit var wm: WindowManager

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: OverlayView? = null
    private var detector: Detector? = null
    private var recorder: Recorder? = null
    private val tracker = Tracker()

    private var screenW = 0
    private var screenH = 0
    private var capW = 0
    private var capH = 0
    private var frame: Bitmap? = null

    private var minConf = 0.4f
    private var showBodies = false
    private var fps = 0f
    private var lastFrameAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running || intent == null) return START_NOT_STICKY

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
        minConf = prefs.getInt("conf", 40) / 100f
        showBodies = prefs.getBoolean("bodies", false)
        val record = prefs.getBoolean("record", false)

        val dm = getSystemService(DisplayManager::class.java)
        windowContext = createDisplayContext(dm.getDisplay(Display.DEFAULT_DISPLAY))
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        wm = windowContext.getSystemService(WindowManager::class.java)

        worker = HandlerThread("ff-detect").apply { start() }
        workerHandler = Handler(worker.looper)

        try {
            detector = Detector(this)
        } catch (e: Exception) {
            Log.e(TAG, "model failed to load", e)
            Toast.makeText(this, "Model failed to load: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        measure()
        addOverlay()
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
        title = "FF Tracker overlay"
    }

    private fun addOverlay() {
        val view = OverlayView(windowContext, showBodies)
        wm.addView(view, overlayParams())
        overlay = view
    }

    private fun startCapture() {
        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ onFrame(it) }, workerHandler)
        reader = r
        display = projection?.createVirtualDisplay(
            "ff-tracker", capW, capH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main,
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!running) return
        main.post { reconfigure() }
    }

    /** The phone rotated: resize the capture and the overlay to the new screen shape. */
    private fun reconfigure() {
        val oldW = screenW
        val oldH = screenH
        measure()
        if (screenW == oldW && screenH == oldH) return
        tracker.clear()
        overlay?.let { wm.updateViewLayout(it, overlayParams()) }
        val old = reader
        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ onFrame(it) }, workerHandler)
        reader = r
        display?.resize(capW, capH, resources.displayMetrics.densityDpi)
        display?.surface = r.surface
        workerHandler.post { old?.close() }
    }

    private fun onFrame(r: ImageReader) {
        val image = try {
            r.acquireLatestImage()
        } catch (e: IllegalStateException) {
            null  // reader closed during a rotation
        } ?: return
        val w = image.width
        val h = image.height
        try {
            val plane = image.planes[0]
            val bmpW = plane.rowStride / plane.pixelStride
            var bmp = frame
            if (bmp == null || bmp.width != bmpW || bmp.height != h) {
                bmp = Bitmap.createBitmap(bmpW, h, Bitmap.Config.ARGB_8888)
                frame = bmp
            }
            bmp.copyPixelsFromBuffer(plane.buffer)
        } finally {
            image.close()
        }
        val bmp = frame ?: return
        val det = detector ?: return

        val tracks = tracker.update(det.detect(bmp, w, h, minConf))
        recorder?.drawFrame(bmp, w, h, tracks, showBodies)

        val now = SystemClock.elapsedRealtime()
        if (lastFrameAt > 0) {
            val inst = 1000f / (now - lastFrameAt).coerceAtLeast(1)
            fps = if (fps == 0f) inst else fps * 0.9f + inst * 0.1f
        }
        lastFrameAt = now

        val snapshot = tracks.map { Track(it.id, it.cls, RectF(it.box), it.conf) }
        val heads = snapshot.count { it.cls == Detector.HEAD }
        val status = "FF Tracker  ${fps.roundToInt()} fps  heads $heads" + if (recorder != null) "  ● REC" else ""
        val sx = screenW.toFloat() / w
        val sy = screenH.toFloat() / h
        main.post { overlay?.show(snapshot, sx, sy, status) }
    }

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
            .setContentTitle("FF Tracker is running")
            .setContentText("Tap Stop to end tracking" + if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("record", false)) " and save the video" else "")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        display?.release()
        display = null
        projection?.stop()
        projection = null
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
        if (::worker.isInitialized) {
            // Finish the video and free the model on the detection thread, after its last frame.
            workerHandler.post {
                reader?.close()
                reader = null
                recorder?.let { rec ->
                    rec.finish()
                    main.post { Toast.makeText(this, "Video saved to Movies/FF Tracker", Toast.LENGTH_LONG).show() }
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
