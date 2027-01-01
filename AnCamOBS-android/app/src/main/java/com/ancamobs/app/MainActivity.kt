package com.ancamobs.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Range
import android.util.Size
import android.view.LayoutInflater
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ancamobs.app.databinding.ActivityMainBinding
import com.ancamobs.app.network.StreamStatus
import com.ancamobs.app.network.TallyState
import com.ancamobs.app.service.AnCamForegroundService
import com.ancamobs.app.update.AppUpdater
import com.ancamobs.app.update.ReleaseUpdate
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity(), TextureView.SurfaceTextureListener {

    private lateinit var binding: ActivityMainBinding

    private var streamService: AnCamForegroundService? = null
    private var serviceBound: Boolean = false
    private var started: Boolean = false

    private var previewSurface: Surface? = null
    private var currentMinZoom: Float = 1.0f
    private var currentMaxZoom: Float = 1.0f
    private var currentMinFocusDist: Float = 0.0f
    private var currentAeRange: Range<Int> = Range(0, 0)
    private var currentAeStep: Float = 0.0f
    private var defaultNightBtnTint: ColorStateList? = null
    private var defaultNightBtnTextColor: ColorStateList? = null
    private lateinit var scaleGestureDetector: ScaleGestureDetector

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? AnCamForegroundService.LocalBinder)?.getService() ?: return
            streamService = svc
            serviceBound = true
            attachToService(svc)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            streamService = null
            serviceBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cameraGranted = results[Manifest.permission.CAMERA] == true ||
            hasPermission(Manifest.permission.CAMERA)
        if (cameraGranted) {
            binding.permissionOverlay.visibility = View.GONE
            startAndBindService()
        } else {
            binding.permissionOverlay.visibility = View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupUi()
        binding.previewTextureView.surfaceTextureListener = this

        if (hasRequiredPermissions()) {
            startAndBindService()
        } else {
            requestRequiredPermissions()
        }

        checkForGithubUpdate(manual = false)
    }

    private fun startAndBindService() {
        if (started) return
        started = true

        val serviceIntent = Intent(this, AnCamForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun attachToService(svc: AnCamForegroundService) {
        svc.ensureEngineStarted()

        svc.onPreviewSizeChanged = { size, _ ->
            runOnUiThread {
                applyPreviewBufferAndTransform(size)
            }
        }
        svc.onCapabilitiesChanged = { minZ, maxZ, minFocus, aeRange, aeStep ->
            runOnUiThread {
                updateCameraCapabilitiesUi(minZ, maxZ, minFocus, aeRange, aeStep)
            }
        }
        svc.onStreamStatusChanged = { status ->
            runOnUiThread {
                updateStreamStatus(status)
            }
        }
        svc.onTallyChanged = { state ->
            runOnUiThread {
                updateTally(state)
            }
        }
        svc.onServiceStopped = {
            runOnUiThread {
                finish()
            }
        }

        val cam = svc.cameraController

        // Sync UI with live service state (supports seamless re-open after swipe-away)
        updateNetworkInfo()
        updateStreamStatus(svc.lastStreamStatus)
        updateTally(svc.lastTallyState)
        binding.btnMute.text = if (svc.audioMuted) "Mic: OFF" else "Mic: ON"
        binding.btnTorch.text = if (cam.torchEnabled) "Flash: ON" else "Flash"
        updateNightModeButtonUi(svc.nightModeEnabled)
        updateCameraCapabilitiesUi(
            cam.minZoom,
            cam.maxZoom,
            cam.minFocusDistance,
            cam.aeCompRange,
            cam.aeCompStep
        )

        // Attach preview surface if TextureView is already available
        if (binding.previewTextureView.isAvailable) {
            val st = binding.previewTextureView.surfaceTexture
            if (st != null) {
                val pSize = cam.previewSize
                st.setDefaultBufferSize(pSize.width, pSize.height)
                configurePreviewTransform(
                    binding.previewTextureView.width,
                    binding.previewTextureView.height,
                    pSize.width,
                    pSize.height
                )
                if (previewSurface == null || previewSurface?.isValid == false) {
                    previewSurface = Surface(st)
                }
                cam.setPreviewSurface(previewSurface)
            }
        }
    }

    private fun setupUi() {
        updateNetworkInfo()

        binding.btnGrantPermission.setOnClickListener {
            requestRequiredPermissions()
        }

        binding.btnFlipCamera.setOnClickListener {
            streamService?.cameraController?.switchCamera()
            binding.btnTorch.text = "Flash"
        }

        binding.btnTorch.setOnClickListener {
            val on = streamService?.cameraController?.toggleTorch() ?: false
            binding.btnTorch.text = if (on) "Flash: ON" else "Flash"
        }

        binding.btnMute.setOnClickListener {
            val svc = streamService ?: return@setOnClickListener
            val muted = !svc.audioMuted
            svc.setAudioMuted(muted)
            binding.btnMute.text = if (muted) "Mic: OFF" else "Mic: ON"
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

        defaultNightBtnTint = binding.btnNightMode.backgroundTintList
        defaultNightBtnTextColor = binding.btnNightMode.textColors

        setupZoomAndFocusControls()
        setupNightAndExposureControls()
    }

    private fun setupNightAndExposureControls() {
        binding.btnNightMode.setOnClickListener {
            val svc = streamService ?: return@setOnClickListener
            val enabled = !svc.nightModeEnabled
            val appliedEv = svc.setNightMode(enabled)
            updateNightModeButtonUi(enabled)
            syncExposureSliderFromSteps(appliedEv)
        }

        binding.seekExposure.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || currentAeRange.lower >= currentAeRange.upper) return
                val steps = currentAeRange.lower + progress
                streamService?.cameraController?.setExposureCompensation(steps)
                binding.tvExposureValue.text = formatEvLabel(steps)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.tvExposureValue.setOnClickListener {
            if (currentAeRange.lower >= currentAeRange.upper) return@setOnClickListener
            streamService?.cameraController?.setExposureCompensation(0)
            syncExposureSliderFromSteps(0)
        }

        updateNightModeButtonUi(false)
    }

    private fun updateNightModeButtonUi(enabled: Boolean) {
        if (enabled) {
            binding.btnNightMode.text = "Night ON"
            binding.btnNightMode.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F59E0B"))
            binding.btnNightMode.setTextColor(Color.parseColor("#0F1117"))
        } else {
            binding.btnNightMode.text = "Night"
            binding.btnNightMode.backgroundTintList = defaultNightBtnTint
            defaultNightBtnTextColor?.let { binding.btnNightMode.setTextColor(it) }
        }
    }

    private fun syncExposureSliderFromSteps(steps: Int) {
        val span = currentAeRange.upper - currentAeRange.lower
        if (span <= 0) {
            binding.seekExposure.isEnabled = false
            binding.tvExposureValue.text = "N/A"
            return
        }
        binding.seekExposure.isEnabled = true
        binding.seekExposure.max = span
        binding.seekExposure.progress = (steps - currentAeRange.lower).coerceIn(0, span)
        binding.tvExposureValue.text = formatEvLabel(steps)
    }

    private fun formatEvLabel(steps: Int): String {
        val ev = steps * currentAeStep
        return when {
            ev > 0.05f -> String.format(Locale.US, "+%.1f EV", ev)
            ev < -0.05f -> String.format(Locale.US, "%.1f EV", ev)
            else -> "0.0 EV"
        }
    }

    private fun setupZoomAndFocusControls() {
        binding.seekZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ratio = currentMinZoom + (currentMaxZoom - currentMinZoom) * (progress / 1000f)
                streamService?.cameraController?.setZoom(ratio)
                binding.tvZoomValue.text = String.format(Locale.US, "%.1fx", ratio)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnZoomReset.setOnClickListener {
            streamService?.cameraController?.setZoom(1.0f)
            binding.seekZoom.progress = 0
            binding.tvZoomValue.text = "1.0x"
        }

        binding.btnFocusMode.setOnClickListener {
            val cam = streamService?.cameraController ?: return@setOnClickListener
            if (currentMinFocusDist <= 0f) return@setOnClickListener
            if (cam.manualFocusEnabled) {
                cam.setAutoFocus()
                binding.btnFocusMode.text = "AF"
                binding.tvFocusValue.text = "Auto"
            } else {
                val diopters = currentMinFocusDist * (binding.seekFocus.progress / 1000f)
                cam.setManualFocus(diopters)
                binding.btnFocusMode.text = "MF"
                binding.tvFocusValue.text = formatFocusLabel(diopters)
            }
        }

        binding.seekFocus.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || currentMinFocusDist <= 0f) return
                val diopters = currentMinFocusDist * (progress / 1000f)
                streamService?.cameraController?.setManualFocus(diopters)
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
                    val cam = streamService?.cameraController ?: return false
                    if (currentMaxZoom <= currentMinZoom) return false
                    val newRatio = (cam.zoomRatio * detector.scaleFactor)
                        .coerceIn(currentMinZoom, currentMaxZoom)
                    cam.setZoom(newRatio)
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

    private fun updateCameraCapabilitiesUi(
        minZ: Float,
        maxZ: Float,
        minFocus: Float,
        aeRange: Range<Int>,
        aeStep: Float
    ) {
        currentMinZoom = minZ
        currentMaxZoom = maxZ
        currentMinFocusDist = minFocus
        currentAeRange = aeRange
        currentAeStep = aeStep

        val cam = streamService?.cameraController
        val zoomSupported = maxZ > minZ
        binding.seekZoom.isEnabled = zoomSupported
        binding.btnZoomReset.isEnabled = zoomSupported
        val activeZoom = (cam?.zoomRatio ?: minZ).coerceIn(minZ, maxZ)
        binding.seekZoom.progress = if (zoomSupported) {
            (((activeZoom - minZ) / (maxZ - minZ)) * 1000f).toInt().coerceIn(0, 1000)
        } else 0
        binding.tvZoomValue.text = String.format(Locale.US, "%.1fx", activeZoom)

        val focusSupported = minFocus > 0f
        binding.seekFocus.isEnabled = focusSupported
        binding.btnFocusMode.isEnabled = focusSupported
        if (focusSupported && cam?.manualFocusEnabled == true) {
            val prog = ((cam.focusDistance / minFocus) * 1000f).toInt().coerceIn(0, 1000)
            binding.seekFocus.progress = prog
            binding.btnFocusMode.text = "MF"
            binding.tvFocusValue.text = formatFocusLabel(cam.focusDistance)
        } else {
            binding.seekFocus.progress = 0
            binding.btnFocusMode.text = if (focusSupported) "AF" else "FIX"
            binding.tvFocusValue.text = if (focusSupported) "Auto" else "Fixed"
        }

        syncExposureSliderFromSteps(cam?.exposureCompensation ?: 0)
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

    private fun updateNetworkInfo() {
        val port = streamService?.serverPort ?: AnCamForegroundService.DEFAULT_PORT
        val ip = getLocalIpv4Address() ?: "Tidak ada WiFi (gunakan USB ADB)"
        binding.tvNetworkInfo.text = "WiFi IP: $ip   |   Port: $port"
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
        val svc = streamService ?: return
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val etPort = view.findViewById<EditText>(R.id.etPort)
        val etBitrate = view.findViewById<EditText>(R.id.etBitrateMbps)
        val etFps = view.findViewById<EditText>(R.id.etFps)
        val tvAppVersion = view.findViewById<TextView>(R.id.tvAppVersion)
        val btnCheckUpdate = view.findViewById<View>(R.id.btnCheckUpdate)

        etPort.setText(svc.serverPort.toString())
        etBitrate.setText(svc.bitrateMbps.toString())
        etFps.setText(svc.targetFps.toString())
        tvAppVersion.text = "Versi terpasang: v${AppUpdater.getCurrentVersionName(this)}"

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                val newPort = etPort.text.toString().toIntOrNull()?.coerceIn(1024, 65535)
                    ?: AnCamForegroundService.DEFAULT_PORT
                val newBitrate = etBitrate.text.toString().toIntOrNull()?.coerceIn(1, 50)
                    ?: AnCamForegroundService.DEFAULT_BITRATE_MBPS
                val newFps = etFps.text.toString().toIntOrNull()?.coerceIn(15, 60)
                    ?: AnCamForegroundService.DEFAULT_FPS

                svc.applySettings(newPort, newBitrate, newFps)
                updateNetworkInfo()
                Toast.makeText(this, "Pengaturan disimpan (Port $newPort)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()

        btnCheckUpdate.setOnClickListener {
            dialog.dismiss()
            checkForGithubUpdate(manual = true)
        }

        dialog.show()
    }

    private fun checkForGithubUpdate(manual: Boolean) {
        if (manual) {
            Toast.makeText(this, "Mengecek update dari GitHub…", Toast.LENGTH_SHORT).show()
        }
        thread(name = "AnCam-UpdateCheck") {
            try {
                val update = AppUpdater.checkForUpdate(applicationContext)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (update != null) {
                        showUpdateAvailableDialog(update)
                    } else if (manual) {
                        Toast.makeText(
                            this,
                            "AnCamOBS sudah versi terbaru (v${AppUpdater.getCurrentVersionName(this)})",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                if (manual) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(
                                this,
                                "Gagal mengecek update: ${e.message}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(update: ReleaseUpdate) {
        val current = AppUpdater.getCurrentVersionName(this)
        val notesBlock = if (update.notes.isNotBlank()) "\n\nPerubahan:\n${update.notes}" else ""
        val message = "Versi baru ${update.tagName} tersedia (saat ini v$current).$notesBlock"

        AlertDialog.Builder(this)
            .setTitle("Update AnCamOBS Tersedia")
            .setMessage(message)
            .setPositiveButton("Update Sekarang") { _, _ ->
                startApkDownloadAndInstall(update)
            }
            .setNegativeButton("Nanti", null)
            .show()
    }

    private fun startApkDownloadAndInstall(update: ReleaseUpdate) {
        if (!AppUpdater.canInstallPackages(this)) {
            AlertDialog.Builder(this)
                .setTitle("Izin Install Diperlukan")
                .setMessage("Aktifkan izin \"Install unknown apps\" untuk AnCamOBS agar bisa update otomatis, lalu tekan Cek Update lagi.")
                .setPositiveButton("Buka Pengaturan") { _, _ ->
                    AppUpdater.openInstallPermissionSettings(this)
                }
                .setNegativeButton("Batal", null)
                .show()
            return
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val tvProgress = TextView(this).apply {
            text = "Mengunduh ${update.tagName}… 0%"
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            isIndeterminate = false
        }
        container.addView(tvProgress)
        container.addView(progressBar)

        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Mengunduh Update")
            .setView(container)
            .setCancelable(false)
            .create()
        progressDialog.show()

        thread(name = "AnCam-UpdateDownload") {
            try {
                val apkFile = AppUpdater.downloadApk(
                    context = applicationContext,
                    downloadUrl = update.apkDownloadUrl,
                    expectedSize = update.apkSizeBytes
                ) { pct ->
                    runOnUiThread {
                        progressBar.progress = pct
                        tvProgress.text = "Mengunduh ${update.tagName}… $pct%"
                    }
                }
                runOnUiThread {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    if (!isFinishing && !isDestroyed) {
                        AppUpdater.installApk(this, apkFile)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(
                            this,
                            "Gagal mengunduh update: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun setScreenBrightness(brightness: Float) {
        val params = window.attributes
        params.screenBrightness = brightness
        window.attributes = params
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

    @Suppress("DEPRECATION")
    private fun configurePreviewTransform(viewWidth: Int, viewHeight: Int, previewW: Int, previewH: Int) {
        if (viewWidth <= 0 || viewHeight <= 0 || previewW <= 0 || previewH <= 0) return

        val rotation = windowManager.defaultDisplay.rotation
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()

        val isPortrait = (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180)
        val contentW = if (isPortrait) previewH.toFloat() else previewW.toFloat()
        val contentH = if (isPortrait) previewW.toFloat() else previewH.toFloat()

        val scale = minOf(viewWidth / contentW, viewHeight / contentH)
        val scaledW = contentW * scale
        val scaledH = contentH * scale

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
        val cam = streamService?.cameraController
        val pSize = cam?.previewSize ?: Size(1280, 720)
        surface.setDefaultBufferSize(pSize.width, pSize.height)
        configurePreviewTransform(width, height, pSize.width, pSize.height)
        previewSurface = Surface(surface)
        cam?.setPreviewSurface(previewSurface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val pSize = streamService?.cameraController?.previewSize ?: Size(1280, 720)
        configurePreviewTransform(width, height, pSize.width, pSize.height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        // Detach only the local preview Surface — keep OBS encoder & server alive!
        streamService?.cameraController?.setPreviewSurface(null)
        previewSurface?.release()
        previewSurface = null
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    override fun onDestroy() {
        // Detach UI callbacks & preview only; DO NOT stop AnCamForegroundService
        // so streaming to OBS stays alive even when swiped from Recent Tasks ("Clear All").
        streamService?.let { svc ->
            svc.onPreviewSizeChanged = null
            svc.onCapabilitiesChanged = null
            svc.onStreamStatusChanged = null
            svc.onTallyChanged = null
            svc.onServiceStopped = null
            svc.cameraController.setPreviewSurface(null)
        }
        if (serviceBound) {
            try {
                unbindService(serviceConnection)
            } catch (_: IllegalArgumentException) {}
            serviceBound = false
        }
        streamService = null
        super.onDestroy()
    }
}
