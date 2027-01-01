package com.ancamobs.app.network

import android.content.Context
import android.os.BatteryManager
import android.util.Log
import com.ancamobs.app.camera.CameraController
import com.ancamobs.app.protocol.PacketWriter
import com.ancamobs.app.stream.AudioStreamer
import com.ancamobs.app.stream.MjpegEncoder
import com.ancamobs.app.stream.VideoEncoder
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class TallyState {
    IDLE, PREVIEW, PROGRAM
}

data class StreamStatus(
    val connected: Boolean,
    val format: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val clientAddress: String = ""
)

/**
 * Embedded TCP server implementing the AnCamOBS-plugin protocol:
 *   - GET /v5/video/<format>/<w>x<h>/...   (no trailing CRLF; raw binary packet stream)
 *   - GET /v2/audio                        (no trailing CRLF; raw AAC binary packet stream)
 *   - PUT /v1/tally/<program|preview|idle>/ HTTP/1.1\r\n\r\n
 *   - GET /battery HTTP/1.1\r\n\r\n
 *   - GET /ping
 */
class AnCamServer(
    private val context: Context,
    private val cameraController: CameraController,
    private val isAudioMuted: () -> Boolean,
    private val getBitrateBps: () -> Int,
    private val getFps: () -> Int,
    private val onStreamStatusChanged: (StreamStatus) -> Unit,
    private val onTallyChanged: (TallyState) -> Unit
) {
    companion object {
        private const val TAG = "AnCamServer"
        private val VIDEO_PATH_REGEX = Regex("""GET\s+/v\d+/video/([a-zA-Z0-9]+)/(\d+)x(\d+)""")
        private val TALLY_PATH_REGEX = Regex("""PUT\s+/v1/tally/([a-zA-Z]+)/""")
    }

    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool()

    private val videoLock = Any()
    private var activeVideoSocket: Socket? = null
    private var activeVideoEncoder: VideoEncoder? = null
    private var activeMjpegEncoder: MjpegEncoder? = null

    private val audioLock = Any()
    private var activeAudioSocket: Socket? = null
    private var activeAudioStreamer: AudioStreamer? = null

    fun start(port: Int) {
        stop()
        running.set(true)
        executor.execute {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(port))
                serverSocket = ss
                Log.i(TAG, "AnCamOBS Server listening on port $port")

                while (running.get() && !ss.isClosed) {
                    val client = ss.accept()
                    executor.execute { handleClient(client) }
                }
            } catch (e: IOException) {
                if (running.get()) {
                    Log.e(TAG, "Server accept loop error: ${e.message}")
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 3000

            val input = socket.getInputStream()
            val buf = ByteArray(1024)
            val read = input.read(buf)
            if (read <= 0) {
                socket.close()
                return
            }

            val req = String(buf, 0, read, StandardCharsets.UTF_8)
            Log.d(TAG, "Request from $remoteIp: ${req.trim()}")

            when {
                req.startsWith("GET /v") && req.contains("/video/") -> {
                    handleVideoStream(socket, req, remoteIp)
                }
                req.startsWith("GET /v2/audio") || req.startsWith("GET /audio") -> {
                    handleAudioStream(socket, remoteIp)
                }
                req.startsWith("PUT /v1/tally/") -> {
                    handleCommsConnection(socket, req)
                }
                req.startsWith("GET /battery") -> {
                    handleCommsConnection(socket, req)
                }
                req.startsWith("GET /ping") -> {
                    sendHttpOk(socket, "OK")
                    socket.close()
                }
                else -> {
                    sendHttpOk(socket, "AnCamOBS Ready")
                    socket.close()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Client $remoteIp error: ${e.javaClass.simpleName}: ${e.message}", e)
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    private fun handleVideoStream(socket: Socket, req: String, remoteIp: String) {
        val match = VIDEO_PATH_REGEX.find(req)
        val format = match?.groupValues?.get(1)?.lowercase() ?: "avc"
        val reqWidth = match?.groupValues?.get(2)?.toIntOrNull() ?: 1280
        val reqHeight = match?.groupValues?.get(3)?.toIntOrNull() ?: 720

        // Pick an exact supported landscape camera size matching the requested aspect ratio
        val actualSize = cameraController.chooseOptimalEncoderSize(reqWidth, reqHeight)
        val camWidth = actualSize.width
        val camHeight = actualSize.height
        cameraController.updatePreviewAspectRatio(camWidth, camHeight)

        // Match encoder dimensions to the phone's current orientation (portrait -> swap W/H)
        // so 9:16 portrait camera frames are encoded at 1080x1920 with exact 1:1 pixels (no "gepeng")!
        val isPortrait = context.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_PORTRAIT
        val encWidth = if (isPortrait && camWidth > camHeight) camHeight else camWidth
        val encHeight = if (isPortrait && camWidth > camHeight) camWidth else camHeight

        Log.i(TAG, "Starting clean video stream: $format enc=${encWidth}x${encHeight} cam=${camWidth}x${camHeight} portrait=$isPortrait -> $remoteIp")

        // Stop any previous video stream cleanly
        stopActiveVideo()

        synchronized(videoLock) {
            activeVideoSocket = socket
            val writer = PacketWriter(socket.getOutputStream())
            val onError: (Throwable) -> Unit = {
                stopActiveVideo()
            }

            if (format == "jpg" || format == "mjpg") {
                val mjpeg = MjpegEncoder(
                    width = camWidth,
                    height = camHeight,
                    quality = 85,
                    writer = writer,
                    onError = onError
                )
                mjpeg.start()
                activeMjpegEncoder = mjpeg
                cameraController.setEncoderSurface(mjpeg.inputSurface)
            } else {
                val encoder = VideoEncoder(
                    width = encWidth,
                    height = encHeight,
                    cameraBufferWidth = camWidth,
                    cameraBufferHeight = camHeight,
                    codecType = format,
                    bitrateBps = getBitrateBps(),
                    fps = getFps(),
                    writer = writer,
                    onError = onError
                )
                encoder.start(cameraController.sensorOrientation, cameraController.nightModeEnabled)
                activeVideoEncoder = encoder
                cameraController.setEncoderSurface(encoder.inputSurface)
            }
        }

        onStreamStatusChanged(
            StreamStatus(
                connected = true,
                format = format.uppercase(),
                width = encWidth,
                height = encHeight,
                clientAddress = remoteIp
            )
        )

        // Monitor socket until client disconnects
        try {
            socket.soTimeout = 0
            val input = socket.getInputStream()
            while (running.get() && !socket.isClosed) {
                if (input.read() == -1) break
            }
        } catch (_: Throwable) {
            // Client closed connection
        } finally {
            synchronized(videoLock) {
                if (activeVideoSocket == socket) {
                    stopActiveVideoLocked()
                }
            }
        }
    }

    private fun handleAudioStream(socket: Socket, remoteIp: String) {
        Log.i(TAG, "Starting AAC audio stream -> $remoteIp")
        stopActiveAudio()

        synchronized(audioLock) {
            activeAudioSocket = socket
            val writer = PacketWriter(socket.getOutputStream())
            val streamer = AudioStreamer(
                writer = writer,
                isMuted = isAudioMuted,
                onError = { stopActiveAudio() }
            )
            activeAudioStreamer = streamer
            streamer.start()
        }

        try {
            socket.soTimeout = 0
            val input = socket.getInputStream()
            while (running.get() && !socket.isClosed) {
                if (input.read() == -1) break
            }
        } catch (_: Throwable) {
            // Client closed connection
        } finally {
            synchronized(audioLock) {
                if (activeAudioSocket == socket) {
                    stopActiveAudioLocked()
                }
            }
        }
    }

    /**
     * Comms socket stays open for persistent /v1/tally/ and /battery HTTP requests.
     */
    private fun handleCommsConnection(socket: Socket, initialRequest: String) {
        try {
            socket.soTimeout = 60_000
            processCommsRequest(socket, initialRequest)

            val input = socket.getInputStream()
            val buf = ByteArray(1024)
            while (running.get() && !socket.isClosed) {
                val n = input.read(buf)
                if (n <= 0) break
                val nextReq = String(buf, 0, n, StandardCharsets.UTF_8)
                processCommsRequest(socket, nextReq)
            }
        } catch (_: Throwable) {
            // Comms socket closed or timed out
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    private fun processCommsRequest(socket: Socket, req: String) {
        when {
            req.contains("/v1/tally/") -> {
                val stateStr = TALLY_PATH_REGEX.find(req)?.groupValues?.get(1)?.lowercase()
                val state = when (stateStr) {
                    "program" -> TallyState.PROGRAM
                    "preview" -> TallyState.PREVIEW
                    else -> TallyState.IDLE
                }
                onTallyChanged(state)
                sendHttpOk(socket, "OK")
            }
            req.contains("/battery") -> {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
                sendHttpOk(socket, level.toString())
            }
            else -> {
                sendHttpOk(socket, "OK")
            }
        }
    }

    private fun sendHttpOk(socket: Socket, body: String) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val resp = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: text/plain\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: keep-alive\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(resp.toByteArray(StandardCharsets.UTF_8))
        out.write(bodyBytes)
        out.flush()
    }

    private fun stopActiveVideo() {
        synchronized(videoLock) {
            stopActiveVideoLocked()
        }
    }

    private fun stopActiveVideoLocked() {
        cameraController.setEncoderSurface(null)
        activeVideoEncoder?.stop()
        activeVideoEncoder = null
        activeMjpegEncoder?.stop()
        activeMjpegEncoder = null
        try { activeVideoSocket?.close() } catch (_: Throwable) {}
        activeVideoSocket = null
        onStreamStatusChanged(StreamStatus(connected = false))
        onTallyChanged(TallyState.IDLE)
    }

    private fun stopActiveAudio() {
        synchronized(audioLock) {
            stopActiveAudioLocked()
        }
    }

    private fun stopActiveAudioLocked() {
        activeAudioStreamer?.stop()
        activeAudioStreamer = null
        try { activeAudioSocket?.close() } catch (_: Throwable) {}
        activeAudioSocket = null
    }

    fun updateCameraOrientation(sensorOrientation: Int) {
        synchronized(videoLock) {
            activeVideoEncoder?.setCameraOrientation(sensorOrientation)
        }
    }

    fun updateNightMode(enabled: Boolean) {
        synchronized(videoLock) {
            activeVideoEncoder?.setNightMode(enabled)
        }
    }

    fun stop() {
        running.set(false)
        stopActiveVideo()
        stopActiveAudio()
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
    }
}
