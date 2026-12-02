package com.ancamobs.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.LayoutInflater
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Toast
import java.util.Locale
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ancamobs.app.camera.CameraController
import com.ancamobs.app.databinding.ActivityMainBinding
import com.ancamobs.app.network.AnCamServer
import com.ancamobs.app.network.MdnsAdvertiser
import com.ancamobs.app.network.StreamStatus
import com.ancamobs.app.network.TallyState
import com.ancamobs.app.service.AnCamForegroundService
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity(), TextureView.SurfaceTextureListener {

    companion object {
        private const val PREFS_NAME = "ancamobs_prefs"
        private const val KEY_PORT = "port"
        private const val KEY_BITRATE_MBPS = "bitrate_mbps"
        private const val KEY_FPS = "fps"
        private const val DEFAULT_PORT = 4747
        private const val DEFAULT_BITRATE_MBPS = 8
        private const val DEFAULT_FPS = 30
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraController: CameraController
    private lateinit var mdnsAdvertiser: MdnsAdvertiser
    private lateinit var server: AnCamServer

    private var previewSurface: Surface? = null
    private var audioMuted: Boolean = false
    private var serverPort: Int = DEFAULT_PORT
    private var bitrateMbps: Int = DEFAULT_BITRATE_MBPS
    private var targetFps: Int = DEFAULT_FPS
    private var started: Boolean = false
    private var currentMinZoom: Float = 1.0f
    private var currentMaxZoom: Float = 1.0f
    private var currentMinFocusDist: Float = 0.0f
    private lateinit var scaleGestureDetector: ScaleGestureDetector

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cameraGranted = results[Manifest.permission.CAMERA] == true ||
            hasPermission(Manifest.permission.CAMERA)
        if (cameraGranted) {
            binding.permissionOverlay.visibility = View.GONE
            startAnCam()
        } else {
            binding.permissionOverlay.visibility = View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadSettings()

        cameraController = CameraController(this).apply {
            targetFps = this@MainActivity.targetFps
            onPreviewSizeChanged = { size, sensorOrientation ->
                if (::server.isInitialized) {
                    server.updateCameraOrientation(sensorOrientation)
                }
                runOnUiThread {
                    applyPreviewBufferAndTransform(size)
                }
            }
            onCapabilitiesChanged = { minZ, maxZ, minFocus ->
                runOnUiThread {
                    updateCameraCapabilitiesUi(minZ, maxZ, minFocus)
                }
            }
        }
        mdnsAdvertiser = MdnsAdvertiser(this)
        server = AnCamServer(
            context = this,
            cameraController = cameraController,
            isAudioMuted = { audioMuted },
            getBitrateBps = { bitrateMbps * 1_000_000 },
            getFps = { targetFps },
            onStreamStatusChanged = { status -> runOnUiThread { updateStreamStatus(status) } },
            onTallyChanged = { state -> runOnUiThread { updateTally(state) } }
        )

        setupUi()
        binding.previewTextureView.surfaceTextureListener = this

        if (hasRequiredPermissions()) {
            startAnCam()
        } else {
            requestRequiredPermissions()
        }
    }

    private fun setupUi() {
        updateNetworkInfo()

        binding.btnGrantPermission.setOnClickListener {
            requestRequiredPermissions()
        }

        binding.btnFlipCamera.setOnClickListener {
            cameraController.switchCamera()
            binding.btnTorch.text = "Flash"
        }

        binding.btnTorch.setOnClickListener {
            val on = cameraController.toggleTorch()
            binding.btnTorch.text = if (on) "Flash: ON" else "Flash"
        }

        binding.btnMute.setOnClickListener {
            audioMuted = !audioMuted
            binding.btnMute.text = if (audioMuted) "Mic: OFF" else "Mic: ON"
        }

        binding.btnDim.setOnClickListener {
            binding.dimOverlay.visibility = View.VISIBLE
            setScreenBrightness(0.01f)
        }

        binding.dimOverlay.setOnClickListener {
            binding.dimOverlay.visibility = View.GONE
            setScreenBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        }

        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }

        setupZoomAndFocusControls()
    }

    private fun setupZoomAndFocusControls() {
        binding.seekZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ratio = currentMinZoom + (currentMaxZoom - currentMinZoom) * (progress / 1000f)
                cameraController.setZoom(ratio)
                binding.tvZoomValue.text = String.format(Locale.US, "%.1fx", ratio)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnZoomReset.setOnClickListener {
            cameraController.setZoom(1.0f)
            binding.seekZoom.progress = 0
            binding.tvZoomValue.text = "1.0x"
        }

        binding.btnFocusMode.setOnClickListener {
            if (currentMinFocusDist <= 0f) return@setOnClickListener
            if (cameraController.manualFocusEnabled) {
                cameraController.setAutoFocus()
                binding.btnFocusMode.text = "AF"
                binding.tvFocusValue.text = "Auto"
            } else {
                val diopters = currentMinFocusDist * (binding.seekFocus.progress / 1000f)
                cameraController.setManualFocus(diopters)
                binding.btnFocusMode.text = "MF"
                binding.tvFocusValue.text = formatFocusLabel(diopters)
            }
        }

        binding.seekFocus.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || currentMinFocusDist <= 0f) return
                val diopters = currentMinFocusDist * (progress / 1000f)
                cameraController.setManualFocus(diopters)
                binding.btnFocusMode.text = "MF"
                binding.tvFocusValue.text = formatFocusLabel(diopters)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        scaleGestureDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (currentMaxZoom <= currentMinZoom) return false
                    val newRatio = (cameraController.zoomRatio * detector.scaleFactor)
                        .coerceIn(currentMinZoom, currentMaxZoom)
                    cameraController.setZoom(newRatio)
                    val prog = (((newRatio - currentMinZoom) / (currentMaxZoom - currentMinZoom)) * 1000f)
                        .toInt().coerceIn(0, 1000)
                    binding.seekZoom.progress = prog
                    binding.tvZoomValue.text = String.format(Locale.US, "%.1fx", newRatio)
                    return true
                }
            }
        )

        binding.previewTextureView.setOnTouchListener { _, event ->
            scaleGestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun updateCameraCapabilitiesUi(minZ: Float, maxZ: Float, minFocus: Float) {
        currentMinZoom = minZ
        currentMaxZoom = maxZ
        currentMinFocusDist = minFocus

        val zoomSupported = maxZ > minZ
        binding.seekZoom.isEnabled = zoomSupported
        binding.btnZoomReset.isEnabled = zoomSupported
        binding.seekZoom.progress = 0
        binding.tvZoomValue.text = String.format(Locale.US, "%.1fx", minZ)

        val focusSupported = minFocus > 0f
        binding.seekFocus.isEnabled = focusSupported
        binding.btnFocusMode.isEnabled = focusSupported
        binding.seekFocus.progress = 0
        binding.btnFocusMode.text = if (focusSupported) "AF" else "FIX"
        binding.tvFocusValue.text = if (focusSupported) "Auto" else "Fixed"
    }

    private fun formatFocusLabel(diopters: Float): String {
        if (diopters <= 0.05f) return "∞ (Jauh)"
        val cm = (100f / diopters)
        return if (cm >= 100f) {
            String.format(Locale.US, "%.1f m", cm / 100f)
        } else {
            String.format(Locale.US, "%.0f cm", cm)
        }
    }

    private fun startAnCam() {
        if (started) return
        started = true

        val serviceIntent = Intent(this, AnCamForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }

        cameraController.start()
        if (binding.previewTextureView.isAvailable) {
            val st = binding.previewTextureView.surfaceTexture
            if (st != null) {
                val pSize = cameraController.previewSize
                st.setDefaultBufferSize(pSize.width, pSize.height)
                configurePreviewTransform(
                    binding.previewTextureView.width,
                    binding.previewTextureView.height,
                    pSize.width,
                    pSize.height
                )
                previewSurface = Surface(st)
                cameraController.setPreviewSurface(previewSurface)
            }
        }

        server.start(serverPort)
        mdnsAdvertiser.start(serverPort)
        updateNetworkInfo()
    }

    private fun restartServer() {
        mdnsAdvertiser.stop()
        server.stop()
        cameraController.targetFps = targetFps
        server.start(serverPort)
        mdnsAdvertiser.start(serverPort)
        updateNetworkInfo()
    }

    private fun updateNetworkInfo() {
        val ip = getLocalIpv4Address() ?: "Tidak ada WiFi (gunakan USB ADB)"
        binding.tvNetworkInfo.text = "WiFi IP: $ip   |   Port: $serverPort"
    }

    private fun updateStreamStatus(status: StreamStatus) {
        if (status.connected) {
            binding.tvStreamStatus.text =
                "Terhubung ke OBS (${status.clientAddress}) • ${status.width}x${status.height} ${status.format} • Tanpa Watermark"
        } else {
            binding.tvStreamStatus.text = getString(R.string.waiting_obs)
        }
    }

    private fun updateTally(state: TallyState) {
        val (labelRes, colorRes) = when (state) {
            TallyState.PROGRAM -> R.string.status_live to R.color.tally_live
            TallyState.PREVIEW -> R.string.status_preview to R.color.tally_preview
            TallyState.IDLE -> R.string.status_standby to R.color.tally_standby
        }
        binding.tvTallyBadge.setText(labelRes)
        val bg = binding.tvTallyBadge.background.mutate() as? GradientDrawable
        bg?.setColor(ContextCompat.getColor(this, colorRes))
    }

    private fun showSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val etPort = view.findViewById<EditText>(R.id.etPort)
        val etBitrate = view.findViewById<EditText>(R.id.etBitrateMbps)
        val etFps = view.findViewById<EditText>(R.id.etFps)

        etPort.setText(serverPort.toString())
        etBitrate.setText(bitrateMbps.toString())
        etFps.setText(targetFps.toString())

        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                val newPort = etPort.text.toString().toIntOrNull()?.coerceIn(1024, 65535) ?: DEFAULT_PORT
                val newBitrate = etBitrate.text.toString().toIntOrNull()?.coerceIn(1, 50) ?: DEFAULT_BITRATE_MBPS
                val newFps = etFps.text.toString().toIntOrNull()?.coerceIn(15, 60) ?: DEFAULT_FPS

                serverPort = newPort
                bitrateMbps = newBitrate
                targetFps = newFps
                saveSettings()
                restartServer()
                Toast.makeText(this, "Pengaturan disimpan (Port $serverPort)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun setScreenBrightness(brightness: Float) {
        val params = window.attributes
        params.screenBrightness = brightness
        window.attributes = params
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        serverPort = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        bitrateMbps = prefs.getInt(KEY_BITRATE_MBPS, DEFAULT_BITRATE_MBPS)
        targetFps = prefs.getInt(KEY_FPS, DEFAULT_FPS)
    }

    private fun saveSettings() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_PORT, serverPort)
            .putInt(KEY_BITRATE_MBPS, bitrateMbps)
            .putInt(KEY_FPS, targetFps)
            .apply()
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasRequiredPermissions(): Boolean =
        hasPermission(Manifest.permission.CAMERA) && hasPermission(Manifest.permission.RECORD_AUDIO)

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun getLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun applyPreviewBufferAndTransform(size: Size) {
        val tv = binding.previewTextureView
        val st = tv.surfaceTexture ?: return
        st.setDefaultBufferSize(size.width, size.height)
        if (tv.width > 0 && tv.height > 0) {
            configurePreviewTransform(tv.width, tv.height, size.width, size.height)
        }
    }

    /**
     * Preserves exact 1:1 camera aspect ratio in TextureView (no stretching / "gepeng")
     * across both portrait and landscape orientations.
     */
    @Suppress("DEPRECATION")
    private fun configurePreviewTransform(viewWidth: Int, viewHeight: Int, previewW: Int, previewH: Int) {
        if (viewWidth <= 0 || viewHeight <= 0 || previewW <= 0 || previewH <= 0) return

        val rotation = windowManager.defaultDisplay.rotation
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()

        // Sensor buffer is landscape (previewW > previewH).
        // When display is portrait (ROTATION_0 / ROTATION_180), Camera2 automatically rotates
        // the buffer by 90 deg, so the logical oriented size is (previewH x previewW).
        val isPortrait = (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180)
        val contentW = if (isPortrait) previewH.toFloat() else previewW.toFloat()
        val contentH = if (isPortrait) previewW.toFloat() else previewH.toFloat()

        // Fit-center inside TextureView without any distortion
        val scale = minOf(viewWidth / contentW, viewHeight / contentH)
        val scaledW = contentW * scale
        val scaledH = contentH * scale

        // TextureView stretches its buffer to (viewWidth x viewHeight) by default,
        // so we scale relative to (viewWidth x viewHeight) back to (scaledW x scaledH).
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            val bufferRect = RectF(0f, 0f, previewH.toFloat(), previewW.toFloat())
            bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val s = minOf(viewWidth.toFloat() / previewW.toFloat(), viewHeight.toFloat() / previewH.toFloat())
            matrix.postScale(s, s, centerX, centerY)
            matrix.postRotate((90 * (rotation - 2)).toFloat(), centerX, centerY)
        } else {
            matrix.setScale(scaledW / viewWidth.toFloat(), scaledH / viewHeight.toFloat(), centerX, centerY)
            if (rotation == Surface.ROTATION_180) {
                matrix.postRotate(180f, centerX, centerY)
            }
        }

        binding.previewTextureView.setTransform(matrix)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val pSize = cameraController.previewSize
        surface.setDefaultBufferSize(pSize.width, pSize.height)
        configurePreviewTransform(width, height, pSize.width, pSize.height)
        previewSurface = Surface(surface)
        if (started) {
            cameraController.setPreviewSurface(previewSurface)
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val pSize = cameraController.previewSize
        configurePreviewTransform(width, height, pSize.width, pSize.height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        cameraController.setPreviewSurface(null)
        previewSurface?.release()
        previewSurface = null
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    override fun onDestroy() {
        super.onDestroy()
        if (started) {
            mdnsAdvertiser.stop()
            server.stop()
            cameraController.stop()
            stopService(Intent(this, AnCamForegroundService::class.java))
            started = false
        }
    }
}
