package com.ancamobs.app.stream

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import com.ancamobs.app.protocol.PacketWriter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware-accelerated H.264 (AVC) / H.265 (HEVC) video encoder using Surface input.
 * Direct camera-to-encoder pipeline: zero CPU copy, ultra-low latency, and ZERO watermark.
 */
class VideoEncoder(
    val width: Int,
    val height: Int,
    private val cameraBufferWidth: Int,
    private val cameraBufferHeight: Int,
    private val codecType: String, // "avc" or "hevc"
    private val bitrateBps: Int,
    private val fps: Int,
    private val writer: PacketWriter,
    private val onError: (Throwable) -> Unit
) {
    companion object {
        private const val TAG = "AnCamVideoEncoder"
        private const val TIMEOUT_US = 10_000L
    }

    private var codec: MediaCodec? = null
    private var codecInputSurface: Surface? = null
    private var glRelay: GlFrameRelay? = null
    var inputSurface: Surface? = null
        private set

    private val running = AtomicBoolean(false)
    private var drainThread: Thread? = null

    fun setCameraOrientation(sensorOrientation: Int) {
        // SurfaceTexture.getTransformMatrix() already normalizes both Front and Back cameras
        // to upright orientation, so keep GPU rotation at 0 deg (prevents Front from flipping 180 deg).
        glRelay?.setRotationDegrees(0)
        Log.i(TAG, "Encoder orientation kept upright (rotation=0 deg, sensorOrientation=$sensorOrientation)")
    }

    fun setNightMode(enabled: Boolean) {
        glRelay?.setNightMode(enabled)
    }

    fun start(initialSensorOrientation: Int = 90, initialNightMode: Boolean = false) {
        val mime = when (codecType.lowercase()) {
            "hevc" -> MediaFormat.MIMETYPE_VIDEO_HEVC
            else -> MediaFormat.MIMETYPE_VIDEO_AVC
        }

        val safeFps = fps.coerceIn(15, 60)
        val encoder = MediaCodec.createEncoderByType(mime)

        val primaryFormat = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, safeFps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
        }

        try {
            encoder.configure(primaryFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            Log.w(TAG, "Primary encoder configure failed (${e.javaClass.simpleName}), retrying minimal 30fps format")
            val fallbackFormat = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps.coerceAtMost(8_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }

        val rawSurface = encoder.createInputSurface()
        codecInputSurface = rawSurface
        val relay = GlFrameRelay(rawSurface, width, height, cameraBufferWidth, cameraBufferHeight)
        glRelay = relay
        setCameraOrientation(initialSensorOrientation)
        relay.setNightMode(initialNightMode)
        inputSurface = relay.start()

        encoder.start()
        codec = encoder

        running.set(true)
        drainThread = Thread({ drainLoop(encoder) }, "AnCam-VideoDrain").apply { start() }
        Log.i(TAG, "Started $mime encoder ${width}x${height} @ ${safeFps}fps, ${bitrateBps / 1_000_000}Mbps")
    }

    private fun drainLoop(encoder: MediaCodec) {
        val bufferInfo = MediaCodec.BufferInfo()
        var cachedConfig: ByteArray? = null
        var justSentConfig = false

        try {
            while (running.get()) {
                val outIndex = encoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                if (outIndex >= 0) {
                    val outBuf = encoder.getOutputBuffer(outIndex)
                    if (outBuf != null && bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val bytes = ByteArray(bufferInfo.size)
                        outBuf.get(bytes)

                        val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKeyFrame = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                        if (isConfig) {
                            cachedConfig = bytes
                            // Never send two NO_PTS config packets back-to-back (OBS rejects double config)
                            if (!justSentConfig) {
                                writer.writeConfig(bytes)
                                justSentConfig = true
                            }
                        } else {
                            // Resend SPS/PPS before subsequent keyframes (only if config wasn't just sent)
                            if (isKeyFrame && cachedConfig != null && !justSentConfig) {
                                writer.writeConfig(cachedConfig!!)
                            }
                            val pts = if (bufferInfo.presentationTimeUs >= 0) {
                                bufferInfo.presentationTimeUs
                            } else {
                                System.nanoTime() / 1000L
                            }
                            writer.writePacket(pts, bytes)
                            justSentConfig = false
                        }
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                }
            }
        } catch (t: Throwable) {
            if (running.get()) {
                Log.w(TAG, "Video drain error: ${t.javaClass.simpleName}: ${t.message}")
                onError(t)
            }
        } finally {
            running.set(false)
        }
    }

    fun stop() {
        running.set(false)
        try {
            drainThread?.join(500)
        } catch (_: InterruptedException) {}
        drainThread = null

        try {
            glRelay?.stop()
        } catch (_: Throwable) {}
        glRelay = null
        inputSurface = null

        try {
            codec?.stop()
        } catch (_: Throwable) {}
        try {
            codec?.release()
        } catch (_: Throwable) {}
        codec = null

        try {
            codecInputSurface?.release()
        } catch (_: Throwable) {}
        codecInputSurface = null
    }
}
