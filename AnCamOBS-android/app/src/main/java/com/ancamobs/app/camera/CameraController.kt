package com.ancamobs.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodec
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import kotlin.math.abs

/**
 * Camera2 controller that feeds the local preview Surface and (when OBS connects)
 * the hardware encoder Surface directly — zero watermark, exact aspect ratio,
 * plus manual Zoom and manual Focus controls.
 */
class CameraController(private val context: Context) {

    companion object {
        private const val TAG = "AnCamCamera"
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var encoderSurface: Surface? = null

    var useFrontCamera: Boolean = false
        private set
    var torchEnabled: Boolean = false
        private set
    var targetFps: Int = 30

    var previewSize: Size = Size(1280, 720)
        private set
    var sensorOrientation: Int = 90
        private set

    // Zoom, Focus, Exposure & Night Mode state
    var minZoom: Float = 1.0f
        private set
    var maxZoom: Float = 1.0f
        private set
    var zoomRatio: Float = 1.0f
        private set

    var minFocusDistance: Float = 0.0f // diopters (0 = fixed focus / infinity)
        private set
    var manualFocusEnabled: Boolean = false
        private set
    var focusDistance: Float = 0.0f
        private set

    var aeCompRange: Range<Int> = Range(0, 0)
        private set
    var aeCompStep: Float = 0.0f
        private set
    var exposureCompensation: Int = 0
        private set
    var nightModeEnabled: Boolean = false
        private set

    private var availableFpsRanges: List<Range<Int>> = emptyList()
    private var supportsLowLightBoost: Boolean = false
    private var supportsHqNoiseReduction: Boolean = false
    private var supportsFastNoiseReduction: Boolean = false

    private var activeArraySize: Rect? = null
    private var supportsZoomRatioApi: Boolean = false

    var onPreviewSizeChanged: ((Size, Int) -> Unit)? = null
    var onCapabilitiesChanged: ((minZoom: Float, maxZoom: Float, minFocusDistance: Float, aeRange: Range<Int>, aeStep: Float) -> Unit)? = null

    private val lock = Any()

    fun start() {
        synchronized(lock) {
            if (cameraThread == null) {
                cameraThread = HandlerThread("AnCam-Camera2").apply { start() }
                cameraHandler = Handler(cameraThread!!.looper)
            }
        }
        openCamera()
    }

    fun setZoom(ratio: Float) {
        synchronized(lock) {
            zoomRatio = ratio.coerceIn(minZoom, maxZoom)
        }
        updateRepeatingRequest()
    }

    fun setAutoFocus() {
        synchronized(lock) {
            manualFocusEnabled = false
        }
        updateRepeatingRequest()
    }

    fun setManualFocus(diopters: Float) {
        synchronized(lock) {
            if (minFocusDistance <= 0f) return
            manualFocusEnabled = true
            focusDistance = diopters.coerceIn(0f, minFocusDistance)
        }
        updateRepeatingRequest()
    }

    fun setExposureCompensation(evSteps: Int) {
        synchronized(lock) {
            if (aeCompRange.lower >= aeCompRange.upper) return
            exposureCompensation = evSteps.coerceIn(aeCompRange.lower, aeCompRange.upper)
        }
        updateRepeatingRequest()
    }

    /**
     * Enables or disables Low-Light Night Mode:
     * - Relaxes AE target FPS lower bound so shutter exposure can extend 2x-4x in dark scenes
     * - Applies a smart +1.5 EV exposure compensation boost (clamped to device range)
     * - Enables High-Quality Noise Reduction and Android 15+ Low-Light Boost when available
     * Returns the effective exposure compensation step applied.
     */
    fun setNightMode(enabled: Boolean): Int {
        val appliedEv: Int
        synchronized(lock) {
            nightModeEnabled = enabled
            if (aeCompRange.lower < aeCompRange.upper && aeCompStep > 0f) {
                if (enabled) {
                    if (exposureCompensation <= 0) {
                        val targetSteps = kotlin.math.round(1.5f / aeCompStep).toInt()
                        exposureCompensation = targetSteps.coerceIn(aeCompRange.lower, aeCompRange.upper)
                    }
                } else {
                    exposureCompensation = 0
                }
            }
            appliedEv = exposureCompensation
        }
        updateRepeatingRequest()
        return appliedEv
    }

    fun chooseOptimalEncoderSize(reqWidth: Int, reqHeight: Int): Size {
        val cameraId = findCameraId() ?: return Size(reqWidth, reqHeight)
        return try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(MediaCodec::class.java)
                ?: map?.getOutputSizes(SurfaceTexture::class.java)
                ?: return Size(reqWidth, reqHeight)

            sizes.firstOrNull { it.width == reqWidth && it.height == reqHeight }?.let { return it }

            val targetRatio = reqWidth.toDouble() / reqHeight.toDouble()
            val sameAspect = sizes.filter {
                abs((it.width.toDouble() / it.height.toDouble()) - targetRatio) < 0.05
            }
            val candidates = if (sameAspect.isNotEmpty()) sameAspect else sizes.toList()
            candidates.minByOrNull { abs(it.width - reqWidth) + abs(it.height - reqHeight) }
                ?: Size(reqWidth, reqHeight)
        } catch (e: Exception) {
            Log.w(TAG, "chooseOptimalEncoderSize fallback: ${e.message}")
            Size(reqWidth, reqHeight)
        }
    }

    fun updatePreviewAspectRatio(targetWidth: Int, targetHeight: Int) {
        val cameraId = findCameraId() ?: return
        try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return
            val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return
            val targetRatio = targetWidth.toDouble() / targetHeight.toDouble()

            val best = sizes
                .filter { it.width <= 1920 && it.height <= 1080 }
                .filter { abs((it.width.toDouble() / it.height.toDouble()) - targetRatio) < 0.05 }
                .minByOrNull { abs(it.width - 1280) }
                ?: sizes.filter { it.width <= 1920 }.minByOrNull {
                    abs((it.width.toDouble() / it.height.toDouble()) - targetRatio)
                }
                ?: Size(1280, 720)

            previewSize = best
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            onPreviewSizeChanged?.invoke(previewSize, sensorOrientation)
        } catch (e: Exception) {
            Log.w(TAG, "updatePreviewAspectRatio error: ${e.message}")
        }
    }

    private fun readCameraCapabilities(cameraId: String) {
        try {
            val chars = cameraManager.getCameraCharacteristics(cameraId)
            activeArraySize = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val range = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                if (range != null && range.upper > range.lower) {
                    minZoom = range.lower.coerceAtLeast(1.0f)
                    maxZoom = range.upper.coerceAtLeast(1.0f)
                    supportsZoomRatioApi = true
                } else {
                    supportsZoomRatioApi = false
                }
            } else {
                supportsZoomRatioApi = false
            }

            if (!supportsZoomRatioApi) {
                minZoom = 1.0f
                maxZoom = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1.0f)
                    .coerceAtLeast(1.0f)
            }

            zoomRatio = 1.0f
            minFocusDistance = (chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0.0f)
                .coerceAtLeast(0.0f)
            manualFocusEnabled = false
            focusDistance = 0.0f

            aeCompRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
            val stepRational = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            aeCompStep = stepRational?.toFloat() ?: 0.0f
            if (nightModeEnabled && aeCompRange.lower < aeCompRange.upper && aeCompStep > 0f) {
                val targetSteps = kotlin.math.round(1.5f / aeCompStep).toInt()
                exposureCompensation = targetSteps.coerceIn(aeCompRange.lower, aeCompRange.upper)
            } else {
                exposureCompensation = exposureCompensation.coerceIn(aeCompRange.lower, aeCompRange.upper)
            }

            availableFpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.toList() ?: emptyList()

            val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: IntArray(0)
            // CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY == 6 (API 35+)
            supportsLowLightBoost = Build.VERSION.SDK_INT >= 35 && aeModes.contains(6)

            val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
            supportsHqNoiseReduction = nrModes.contains(CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
            supportsFastNoiseReduction = nrModes.contains(CaptureRequest.NOISE_REDUCTION_MODE_FAST)

            Log.i(
                TAG,
                "Camera $cameraId capabilities: zoom=${minZoom}x..${maxZoom}x (api30=$supportsZoomRatioApi), " +
                    "minFocusDist=$minFocusDistance, aeComp=${aeCompRange.lower}..${aeCompRange.upper} (step=$aeCompStep), " +
                    "fpsRanges=$availableFpsRanges, lowLightBoost=$supportsLowLightBoost"
            )
            onCapabilitiesChanged?.invoke(minZoom, maxZoom, minFocusDistance, aeCompRange, aeCompStep)
        } catch (e: Exception) {
            Log.w(TAG, "readCameraCapabilities error: ${e.message}")
        }
    }

    fun setPreviewSurface(surface: Surface?) {
        synchronized(lock) {
            previewSurface = surface
        }
        if (cameraDevice != null) {
            recreateSession()
        } else if (surface != null) {
            openCamera()
        }
    }

    fun setEncoderSurface(surface: Surface?) {
        synchronized(lock) {
            encoderSurface = surface
        }
        if (cameraDevice != null) {
            recreateSession()
        } else if (surface != null) {
            openCamera()
        }
    }

    fun switchCamera() {
        useFrontCamera = !useFrontCamera
        if (useFrontCamera) torchEnabled = false
        closeCameraOnly()
        openCamera()
    }

    fun toggleTorch(): Boolean {
        if (useFrontCamera) return false
        torchEnabled = !torchEnabled
        updateRepeatingRequest()
        return torchEnabled
    }

    private fun findCameraId(): String? {
        val desiredFacing = if (useFrontCamera) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        for (id in cameraManager.cameraIdList) {
            val chars = cameraManager.getCameraCharacteristics(id)
            if (chars.get(CameraCharacteristics.LENS_FACING) == desiredFacing) {
                return id
            }
        }
        return cameraManager.cameraIdList.firstOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        val handler = cameraHandler ?: return
        val cameraId = findCameraId() ?: run {
            Log.e(TAG, "No camera found on device")
            return
        }

        readCameraCapabilities(cameraId)
        updatePreviewAspectRatio(1920, 1080)

        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    synchronized(lock) {
                        cameraDevice = camera
                    }
                    Log.i(TAG, "Camera opened: $cameraId (front=$useFrontCamera, preview=${previewSize.width}x${previewSize.height})")
                    recreateSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    Log.w(TAG, "Camera disconnected")
                    camera.close()
                    synchronized(lock) {
                        if (cameraDevice == camera) cameraDevice = null
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    Log.e(TAG, "Camera error: $error")
                    camera.close()
                    synchronized(lock) {
                        if (cameraDevice == camera) cameraDevice = null
                    }
                }
            }, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open camera: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun recreateSession() {
        val handler = cameraHandler ?: return
        handler.post {
            val device: CameraDevice
            val surfaces = mutableListOf<Surface>()
            synchronized(lock) {
                device = cameraDevice ?: return@post
                captureSession?.close()
                captureSession = null
                previewSurface?.takeIf { it.isValid }?.let { surfaces.add(it) }
                encoderSurface?.takeIf { it.isValid }?.let { surfaces.add(it) }
            }

            if (surfaces.isEmpty()) return@post

            try {
                device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        synchronized(lock) {
                            if (cameraDevice == null) {
                                session.close()
                                return
                            }
                            captureSession = session
                        }
                        updateRepeatingRequest()
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.e(TAG, "CaptureSession configure failed")
                    }
                }, handler)
            } catch (e: Exception) {
                Log.e(TAG, "createCaptureSession failed: ${e.message}")
            }
        }
    }

    private fun applyZoom(builder: CaptureRequest.Builder) {
        if (maxZoom <= 1.0f) return
        if (supportsZoomRatioApi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio)
        } else {
            val sensorRect = activeArraySize ?: return
            val cropW = (sensorRect.width() / zoomRatio).toInt().coerceAtLeast(1)
            val cropH = (sensorRect.height() / zoomRatio).toInt().coerceAtLeast(1)
            val dx = (sensorRect.width() - cropW) / 2
            val dy = (sensorRect.height() - cropH) / 2
            builder.set(
                CaptureRequest.SCALER_CROP_REGION,
                Rect(sensorRect.left + dx, sensorRect.top + dy, sensorRect.left + dx + cropW, sensorRect.top + dy + cropH)
            )
        }
    }

    private fun applyFocus(builder: CaptureRequest.Builder) {
        if (manualFocusEnabled && minFocusDistance > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
        } else {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        }
    }

    private fun updateRepeatingRequest() {
        val handler = cameraHandler ?: return
        handler.post {
            synchronized(lock) {
                val device = cameraDevice ?: return@post
                val session = captureSession ?: return@post
                val template = if (encoderSurface != null) {
                    CameraDevice.TEMPLATE_RECORD
                } else {
                    CameraDevice.TEMPLATE_PREVIEW
                }

                try {
                    val builder = device.createCaptureRequest(template)
                    previewSurface?.takeIf { it.isValid }?.let { builder.addTarget(it) }
                    encoderSurface?.takeIf { it.isValid }?.let { builder.addTarget(it) }

                    applyFocus(builder)
                    applyZoom(builder)

                    val aeMode = if (nightModeEnabled && supportsLowLightBoost && Build.VERSION.SDK_INT >= 35) {
                        6 // CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY
                    } else {
                        CaptureRequest.CONTROL_AE_MODE_ON
                    }
                    builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)

                    if (aeCompRange.lower < aeCompRange.upper) {
                        builder.set(
                            CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                            exposureCompensation.coerceIn(aeCompRange.lower, aeCompRange.upper)
                        )
                    }

                    if (nightModeEnabled && supportsHqNoiseReduction) {
                        builder.set(
                            CaptureRequest.NOISE_REDUCTION_MODE,
                            CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                        )
                    } else if (!nightModeEnabled && supportsFastNoiseReduction) {
                        builder.set(
                            CaptureRequest.NOISE_REDUCTION_MODE,
                            CaptureRequest.NOISE_REDUCTION_MODE_FAST
                        )
                    }

                    builder.set(
                        CaptureRequest.FLASH_MODE,
                        if (torchEnabled && !useFrontCamera) CaptureRequest.FLASH_MODE_TORCH
                        else CaptureRequest.FLASH_MODE_OFF
                    )

                    val fpsRange = selectFpsRange()
                    builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)

                    session.setRepeatingRequest(builder.build(), null, handler)
                } catch (e: Exception) {
                    Log.e(TAG, "setRepeatingRequest failed: ${e.message}")
                }
            }
        }
    }

    private fun selectFpsRange(): Range<Int> {
        val desiredMax = targetFps.coerceAtLeast(15)
        if (!nightModeEnabled) {
            return Range(desiredMax.coerceAtMost(30), desiredMax)
        }
        // In Night Mode, prefer a variable FPS range with a low minimum (e.g. 7..30, 10..30, 15..30)
        // so the camera ISP can automatically use longer shutter exposure in dark rooms.
        val variableRanges = availableFpsRanges.filter {
            it.lower < it.upper && it.upper <= desiredMax.coerceAtLeast(30) && it.lower >= 5
        }
        if (variableRanges.isNotEmpty()) {
            // Prefer upper bound closest to desiredMax (capped at 30), then lowest lower bound
            val targetUpper = desiredMax.coerceAtMost(30)
            return variableRanges.minWith(
                compareBy<Range<Int>> { abs(it.upper - targetUpper) }.thenBy { it.lower }
            )
        }
        return Range(10, desiredMax.coerceAtMost(30))
    }

    private fun closeCameraOnly() {
        synchronized(lock) {
            try { captureSession?.close() } catch (_: Throwable) {}
            captureSession = null
            try { cameraDevice?.close() } catch (_: Throwable) {}
            cameraDevice = null
        }
    }

    fun stop() {
        closeCameraOnly()
        cameraThread?.quitSafely()
        try { cameraThread?.join(500) } catch (_: InterruptedException) {}
        cameraThread = null
        cameraHandler = null
    }
}
