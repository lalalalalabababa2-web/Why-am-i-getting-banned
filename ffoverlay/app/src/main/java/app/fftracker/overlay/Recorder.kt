package app.fftracker.overlay

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.min

/**
 * Records what the tracker sees, boxes drawn in, to an H.264 MP4. Each processed frame is
 * drawn onto the encoder's input surface; when recording stops the file is moved to the
 * gallery under Movies/FF Tracker.
 *
 * Android 14+ allows one capture display per screen-capture permission, and the tracker
 * already uses it, so the video is made from the tracker's frames rather than a second
 * capture. It runs at the tracker's frame rate.
 */
class Recorder(private val context: Context, val width: Int, val height: Int, density: Float) {
    private val file = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
        "ff_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4",
    )
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val surface: Surface
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val painter = BoxPainter(density)  // density already scaled to the video's size
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = RectF()
    private val drainer: Thread
    @Volatile private var frames = 0

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
        drainer = thread(name = "ff-recorder") { drain() }
    }

    /** Draws one frame (top-left [w] x [h] of [frame]) with its boxes. Call from one thread. */
    fun drawFrame(frame: Bitmap, w: Int, h: Int, tracks: List<Track>, showBodies: Boolean) {
        val canvas = try {
            surface.lockHardwareCanvas()
        } catch (e: Exception) {
            Log.w(TAG, "encoder surface not ready", e)
            return
        }
        try {
            // Fit the frame into the video, letterboxed if the phone has rotated since recording started.
            val scale = min(width.toFloat() / w, height.toFloat() / h)
            val ox = (width - w * scale) / 2f
            val oy = (height - h * scale) / 2f
            canvas.drawColor(Color.BLACK)
            src.set(0, 0, w, h)
            dst.set(ox, oy, ox + w * scale, oy + h * scale)
            canvas.drawBitmap(frame, src, dst, paint)
            canvas.save()
            canvas.translate(ox, oy)
            painter.draw(canvas, tracks, scale, scale, showBodies)
            canvas.restore()
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        frames++
    }

    /** Ends the video and moves it to the gallery. Returns once the file is written. */
    fun finish() {
        try {
            codec.signalEndOfInputStream()
        } catch (e: Exception) {
            Log.w(TAG, "end of stream", e)
        }
        drainer.join(5000)
        surface.release()
        if (frames > 0) publish() else file.delete()
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        var track = -1
        try {
            while (true) {
                val index = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }
                    index >= 0 -> {
                        val buffer = codec.getOutputBuffer(index)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && info.size > 0 && track >= 0 && !config) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buffer, info)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "recording failed", e)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (track >= 0) runCatching { muxer.stop() }
            muxer.release()
        }
    }

    private fun publish() {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/FF Tracker")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        file.delete()
    }

    private companion object {
        const val TAG = "FFRecorder"
    }
}
