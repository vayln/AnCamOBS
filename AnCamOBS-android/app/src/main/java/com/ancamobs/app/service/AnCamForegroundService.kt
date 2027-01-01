package com.ancamobs.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.core.app.NotificationCompat
import com.ancamobs.app.MainActivity
import com.ancamobs.app.R
import com.ancamobs.app.camera.CameraController
import com.ancamobs.app.network.AnCamServer
import com.ancamobs.app.network.MdnsAdvertiser
import com.ancamobs.app.network.StreamStatus
import com.ancamobs.app.network.TallyState

/**
 * Persistent Foreground Service that owns CameraController, AnCamServer, and MdnsAdvertiser.
 * Keeps camera streaming and OBS connection alive even if MainActivity is closed or
 * swiped away from Recent Tasks ("Clear All").
 * Users can stop the service anytime via the "Matikan" button in the persistent notification.
 */
class AnCamForegroundService : Service() {

    companion object {
        private const val TAG = "AnCamService"
        private const val CHANNEL_ID = "ancamobs_stream_channel"
        private const val NOTIFICATION_ID = 4747
        const val ACTION_STOP = "com.ancamobs.app.ACTION_STOP"

        private const val PREFS_NAME = "ancamobs_prefs"
        private const val KEY_PORT = "port"
        private const val KEY_BITRATE_MBPS = "bitrate_mbps"
        private const val KEY_FPS = "fps"
        private const val KEY_NIGHT_MODE = "night_mode"
        const val DEFAULT_PORT = 4747
        const val DEFAULT_BITRATE_MBPS = 8
        const val DEFAULT_FPS = 30
    }

    inner class LocalBinder : Binder() {
        fun getService(): AnCamForegroundService = this@AnCamForegroundService
    }

    private val binder = LocalBinder()

    lateinit var cameraController: CameraController
        private set
    private lateinit var mdnsAdvertiser: MdnsAdvertiser
    lateinit var server: AnCamServer
        private set

    private var wakeLock: PowerManager.WakeLock? = null
    private var engineStarted = false

    var serverPort: Int = DEFAULT_PORT
        private set
    var bitrateMbps: Int = DEFAULT_BITRATE_MBPS
        private set
    var targetFps: Int = DEFAULT_FPS
        private set
    var audioMuted: Boolean = false
        private set
    var nightModeEnabled: Boolean = false
        private set

    var lastStreamStatus: StreamStatus = StreamStatus(connected = false)
        private set
    var lastTallyState: TallyState = TallyState.IDLE
        private set

    // UI callbacks (attached while MainActivity is bound, cleared on unbind)
    var onPreviewSizeChanged: ((Size, Int) -> Unit)? = null
    var onCapabilitiesChanged: ((Float, Float, Float, Range<Int>, Float) -> Unit)? = null
    var onStreamStatusChanged: ((StreamStatus) -> Unit)? = null
    var onTallyChanged: ((TallyState) -> Unit)? = null
    var onServiceStopped: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        loadSettings()

        cameraController = CameraController(applicationContext).apply {
            targetFps = this@AnCamForegroundService.targetFps
            onPreviewSizeChanged = { size, sensorOrientation ->
                if (::server.isInitialized) {
                    server.updateCameraOrientation(sensorOrientation)
                }
                this@AnCamForegroundService.onPreviewSizeChanged?.invoke(size, sensorOrientation)
            }
            onCapabilitiesChanged = { minZ, maxZ, minFocus, aeRange, aeStep ->
                this@AnCamForegroundService.onCapabilitiesChanged?.invoke(minZ, maxZ, minFocus, aeRange, aeStep)
            }
        }

        mdnsAdvertiser = MdnsAdvertiser(applicationContext)
        server = AnCamServer(
            context = applicationContext,
            cameraController = cameraController,
            isAudioMuted = { audioMuted },
            getBitrateBps = { bitrateMbps * 1_000_000 },
            getFps = { targetFps },
            onStreamStatusChanged = { status ->
                lastStreamStatus = status
                updateNotification()
                onStreamStatusChanged?.invoke(status)
            },
            onTallyChanged = { state ->
                lastTallyState = state
                onTallyChanged?.invoke(state)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "Stop action received from notification")
            stopCompletely()
            return START_NOT_STICKY
        }

        startForegroundCompat(buildNotification())
        ensureEngineStarted()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Do NOT stopSelf() — keep camera & OBS stream alive in background!
        Log.i(TAG, "App swiped from Recents — keeping AnCamOBS foreground service alive")
        updateNotification()
    }

    fun ensureEngineStarted() {
        if (engineStarted) return
        engineStarted = true

        acquireWakeLock()
        if (nightModeEnabled) {
            cameraController.setNightMode(true)
        }
        cameraController.start()
        server.start(serverPort)
        mdnsAdvertiser.start(serverPort)
        updateNotification()
        Log.i(TAG, "AnCamOBS streaming engine started on port $serverPort")
    }

    fun applySettings(newPort: Int, newBitrateMbps: Int, newFps: Int) {
        serverPort = newPort
        bitrateMbps = newBitrateMbps
        targetFps = newFps
        saveSettings()

        mdnsAdvertiser.stop()
        server.stop()
        cameraController.targetFps = targetFps
        server.start(serverPort)
        mdnsAdvertiser.start(serverPort)
        updateNotification()
    }

    fun setAudioMuted(muted: Boolean) {
        audioMuted = muted
    }

    fun setNightMode(enabled: Boolean): Int {
        nightModeEnabled = enabled
        val appliedEv = cameraController.setNightMode(enabled)
        server.updateNightMode(enabled)
        saveSettings()
        return appliedEv
    }

    fun stopCompletely() {
        if (engineStarted) {
            engineStarted = false
            mdnsAdvertiser.stop()
            server.stop()
            cameraController.stop()
        }
        releaseWakeLock()
        onServiceStopped?.invoke()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        if (engineStarted) {
            engineStarted = false
            mdnsAdvertiser.stop()
            server.stop()
            cameraController.stop()
        }
        releaseWakeLock()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AnCamOBS:StreamWakeLock")
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire WakeLock: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        serverPort = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        bitrateMbps = prefs.getInt(KEY_BITRATE_MBPS, DEFAULT_BITRATE_MBPS)
        targetFps = prefs.getInt(KEY_FPS, DEFAULT_FPS)
        nightModeEnabled = prefs.getBoolean(KEY_NIGHT_MODE, false)
    }

    private fun saveSettings() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_PORT, serverPort)
            .putInt(KEY_BITRATE_MBPS, bitrateMbps)
            .putInt(KEY_FPS, targetFps)
            .putBoolean(KEY_NIGHT_MODE, nightModeEnabled)
            .apply()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AnCamForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = if (lastStreamStatus.connected) {
            "Live ke OBS (${lastStreamStatus.width}x${lastStreamStatus.height} ${lastStreamStatus.format}) • Tetap aktif di background"
        } else {
            "Siap menerima OBS di Port $serverPort • Tetap aktif walau aplikasi ditutup"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(0, "Matikan", stopPi)
            .build()
    }
}
