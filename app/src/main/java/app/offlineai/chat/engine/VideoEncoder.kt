package app.offlineai.chat.engine

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/** Frames to an H.264 MP4 with the phone's own encoder (every Android phone has one). */
object VideoEncoder {
    /** Writes [frames] (all one size, sides multiples of 16) to [out] at [fps] frames a second. */
    fun encode(frames: List<Bitmap>, fps: Int, out: File) {
        require(frames.isNotEmpty()) { "no frames" }
        val w = frames[0].width
        val h = frames[0].height
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            // generous for the size: these clips are short, and detail is the point
            setInteger(MediaFormat.KEY_BIT_RATE, (w * h * fps / 4).coerceAtLeast(1_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        out.delete()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var started = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val px = IntArray(w * h)
            var next = 0
            var inputDone = false
            var outputDone = false
            val deadline = System.currentTimeMillis() + 120_000
            while (!outputDone) {
                check(System.currentTimeMillis() < deadline) { "the encoder stopped answering" }
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val pts = next * 1_000_000L / fps
                        if (next == frames.size) {
                            codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val image = codec.getInputImage(i) ?: error("the encoder gave no input picture")
                            frames[next].getPixels(px, 0, w, 0, 0, w, h)
                            fill(image, px, w, h)
                            codec.queueInputBuffer(i, 0, w * h * 3 / 2, pts, 0)
                            next++
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    started = true
                } else if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buf != null && started && !config && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { if (started) muxer.stop() }
            runCatching { muxer.release() }
        }
        check(started && out.length() > 0) { "nothing was written" }
    }

    /** ARGB to the encoder's YUV 4:2:0, whatever its layout (planar or interleaved). */
    private fun fill(image: Image, argb: IntArray, w: Int, h: Int) {
        val yp = image.planes[0]
        val up = image.planes[1]
        val vp = image.planes[2]
        val yb = yp.buffer
        val ub = up.buffer
        val vb = vp.buffer
        for (row in 0 until h) {
            for (col in 0 until w) {
                val c = argb[row * w + col]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                yb.put(row * yp.rowStride + col * yp.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
                if (row and 1 == 0 && col and 1 == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    ub.put((row / 2) * up.rowStride + (col / 2) * up.pixelStride, u.toByte())
                    vb.put((row / 2) * vp.rowStride + (col / 2) * vp.pixelStride, v.toByte())
                }
            }
        }
    }
}
