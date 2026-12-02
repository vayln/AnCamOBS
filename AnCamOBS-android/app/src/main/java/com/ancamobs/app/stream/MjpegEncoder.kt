package com.ancamobs.app.stream

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.ancamobs.app.protocol.PacketWriter
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MJPEG encoder producing 4:2:0 subsampled JPEG frames (matching TJSAMP_420 in AnCamOBS-plugin).
 * Direct YUV_420_888 camera output -> NV21 -> JPEG, with ZERO watermark.
 */
class MjpegEncoder(
    val width: Int,
    val height: Int,
    private val quality: Int = 85,
    private val writer: PacketWriter,
    private val onError: (Throwable) -> Unit
) {
    companion object {
        private const val TAG = "AnCamMjpegEncoder"
    }

    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private val running = AtomicBoolean(false)
    private val jpegOut = ByteArrayOutputStream(256 * 1024)

    val inputSurface: Surface?
        get() = imageReader?.surface

    fun start() {
        val thread = HandlerThread("AnCam-MjpegThread").apply { start() }
        handlerThread = thread
        val handler = Handler(thread.looper)

        val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 2)
        running.set(true)

        reader.setOnImageAvailableListener({ r ->
            if (!running.get()) return@setOnImageAvailableListener
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val nv21 = yuv420ToNv21(image)
                jpegOut.reset()
                val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
                yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), quality, jpegOut)
                val jpegBytes = jpegOut.toByteArray()
                val ptsUs = image.timestamp / 1000L
                writer.writePacket(ptsUs, jpegBytes)
            } catch (t: Throwable) {
                if (running.get()) {
                    Log.w(TAG, "MJPEG send error: ${t.message}")
                    running.set(false)
                    onError(t)
                }
            } finally {
                image.close()
            }
        }, handler)

        imageReader = reader
        Log.i(TAG, "Started MJPEG encoder ${width}x${height} quality=$quality")
    }

    private fun yuv420ToNv21(image: Image): ByteArray {
        val w = image.width
        val h = image.height
        val ySize = w * h
        val uvSize = ySize / 2
        val nv21 = ByteArray(ySize + uvSize)

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val yRowStride = yPlane.rowStride
        var dstPos = 0
        for (row in 0 until h) {
            yBuffer.position(row * yRowStride)
            yBuffer.get(nv21, dstPos, w)
            dstPos += w
        }

        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val uvRowStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride
        val halfH = h / 2
        val halfW = w / 2

        for (row in 0 until halfH) {
            val rowStart = row * uvRowStride
            for (col in 0 until halfW) {
                val offset = rowStart + col * uvPixelStride
                nv21[dstPos++] = vBuffer.get(offset)
                nv21[dstPos++] = uBuffer.get(offset)
            }
        }
        return nv21
    }

    fun stop() {
        running.set(false)
        try {
            imageReader?.close()
        } catch (_: Throwable) {}
        imageReader = null

        handlerThread?.quitSafely()
        try {
            handlerThread?.join(500)
        } catch (_: InterruptedException) {}
        handlerThread = null
    }
}
