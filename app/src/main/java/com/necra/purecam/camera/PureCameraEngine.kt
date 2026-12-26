package com.necra.purecam.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.necra.purecam.PhotoSaver
import com.necra.purecam.core.CaptureAspectMode
import com.necra.purecam.core.CaptureMode
import com.necra.purecam.core.Facing
import com.necra.purecam.core.LivePhotoMode
import com.necra.purecam.core.OverlayStyle
import com.necra.purecam.core.VideoMath
import com.necra.purecam.core.VideoQualityOption
import com.necra.purecam.core.WhiteBalanceMode
import com.necra.purecam.ui.previewFromJpeg
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Structural CameraX bind configuration. Only changes here trigger a use-case rebind.
 * Flash, white balance, zoom, focus, and EV update live without rebinding.
 */
data class CameraBindConfig(
    val facing: Facing = Facing.BACK,
    val mode: CaptureMode = CaptureMode.PHOTO,
    val aspectMode: CaptureAspectMode = CaptureAspectMode.PORTRAIT_9_16,
    val videoQuality: VideoQualityOption = VideoQualityOption.FHD_1080P,
    val videoFps: Int = VideoMath.DEFAULT_FPS,
    val frontMirrorSave: Boolean = true,
    val livePhotoMode: LivePhotoMode = LivePhotoMode.OFF
)

/**
 * CameraX 1.7 + Camera2Interop engine powering Pure Cam.
 *
 * - Native CameraX flash (`FLASH_MODE_ON`/`OFF` + video torch) with zero conflicting AE/FPS keys.
 * - Live Auto AWB baseline sampling so manual-gain WB presets are boldly distinct without green casts.
 * - Optional Google-compatible Live Photos (Motion Photo 1.0 `.MP.jpg`) when toggled to `AUTO`.
 */
class PureCameraEngine(
    private val context: Context,
    private val onPhotoPreview: (Bitmap) -> Unit,
    private val onPhotoSaved: (Uri?, String?) -> Unit,
    private val onLivePhotoSaved: (oldUri: Uri, newUri: Uri) -> Unit,
    private val onRecordingStarted: (withAudio: Boolean) -> Unit,
    private val onRecordingDuration: (Long) -> Unit,
    private val onRecordingFinished: (Uri?, String?) -> Unit
) {
    private val tag = "PureCam/Engine"
    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "purecam-capture")
    }
    private val livePostExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "purecam-live-post")
    }
    private val photoSaver = PhotoSaver(
        context = context,
        onSaved = { uri, _ -> onPhotoSaved(uri, null) },
        onError = { err -> onPhotoSaved(null, err) }
    )

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var livePhotoVideoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var activeLiveRecording: Recording? = null
    private var activeLiveStopRunnable: Runnable? = null
    private var activeLiveWatchdogRunnable: Runnable? = null
    private val liveSessionSeq = AtomicLong(0L)
    private var currentConfig: CameraBindConfig = CameraBindConfig()
    private var currentWb: WhiteBalanceMode = WhiteBalanceMode.Auto
    private var currentFlashOn: Boolean = false
    private var targetRotation: Int = Surface.ROTATION_0
    private var observedCamera: Camera? = null

    // Passively sampled from Auto AWB preview frames (throttled to ~1.5 Hz) to anchor manual WB presets.
    @Volatile private var lastAutoGains: FloatArray? = null
    @Volatile private var lastAutoTransform: ColorSpaceTransform? = null
    @Volatile private var lastWbSampleMs: Long = 0L

    private val _surfaceRequest = MutableStateFlow<SurfaceRequest?>(null)
    val surfaceRequest: StateFlow<SurfaceRequest?> = _surfaceRequest.asStateFlow()

    private val _capabilities = MutableStateFlow<CameraCapabilities?>(null)
    val capabilities: StateFlow<CameraCapabilities?> = _capabilities.asStateFlow()

    private val _zoomRatio = MutableStateFlow(1f)
    val zoomRatio: StateFlow<Float> = _zoomRatio.asStateFlow()

    private val _hasBackCamera = MutableStateFlow(true)
    val hasBackCamera: StateFlow<Boolean> = _hasBackCamera.asStateFlow()

    private val _hasFrontCamera = MutableStateFlow(false)
    val hasFrontCamera: StateFlow<Boolean> = _hasFrontCamera.asStateFlow()

    private val _cameraError = MutableStateFlow<String?>(null)
    val cameraError: StateFlow<String?> = _cameraError.asStateFlow()

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val zoomObserver = Observer<androidx.camera.core.ZoomState> { state ->
        _zoomRatio.value = state.zoomRatio
    }

    private val cameraStateObserver = Observer<CameraState> { state ->
        val err = state.error
        if (err != null) {
            Log.w(tag, "CameraState error code=${err.code}", err.cause)
        }
        when (err?.code) {
            CameraState.ERROR_CAMERA_IN_USE,
            CameraState.ERROR_MAX_CAMERAS_IN_USE ->
                _cameraError.value = "Camera is in use by another app"
            CameraState.ERROR_CAMERA_DISABLED ->
                _cameraError.value = "Camera is disabled by device policy"
            CameraState.ERROR_CAMERA_FATAL_ERROR,
            CameraState.ERROR_STREAM_CONFIG ->
                _cameraError.value = "Could not configure camera stream"
            else -> Unit
        }
        if (state.type == CameraState.Type.OPEN) {
            _isReady.value = true
            _cameraError.value = null
        }
    }

    /** Passively samples Auto AWB gains & color transform matrix so WB presets never shift green. */
    private val awbSamplerCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            if (currentWb != WhiteBalanceMode.Auto) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastWbSampleMs < WB_SAMPLE_INTERVAL_MS) return
            lastWbSampleMs = now
            result.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { vec ->
                lastAutoGains = floatArrayOf(vec.red, vec.greenEven, vec.greenOdd, vec.blue)
            }
            result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { transform ->
                lastAutoTransform = transform
            }
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    suspend fun bind(
        lifecycleOwner: LifecycleOwner,
        config: CameraBindConfig,
        wb: WhiteBalanceMode,
        flashOn: Boolean
    ) {
        val facingChanged = currentConfig.facing != config.facing
        currentConfig = config
        currentWb = wb
        currentFlashOn = flashOn
        _cameraError.value = null
        if (facingChanged) {
            lastAutoGains = null
            lastAutoTransform = null
            lastWbSampleMs = 0L
        }

        val provider = try {
            cameraProvider ?: ProcessCameraProvider.awaitInstance(context).also {
                cameraProvider = it
            }
        } catch (t: Throwable) {
            Log.e(tag, "Failed to initialize CameraX provider", t)
            _cameraError.value = "Could not start camera: ${t.message ?: "unknown error"}"
            return
        }

        val hasBack = runCatching { provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }
            .getOrDefault(false)
        val hasFront = runCatching { provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }
            .getOrDefault(false)
        _hasBackCamera.value = hasBack
        _hasFrontCamera.value = hasFront

        val resolvedFacing = when {
            config.facing == Facing.FRONT && hasFront -> Facing.FRONT
            config.facing == Facing.BACK && hasBack -> Facing.BACK
            hasBack -> Facing.BACK
            hasFront -> Facing.FRONT
            else -> {
                _cameraError.value = "No camera found on this device"
                return
            }
        }
        val selector = if (resolvedFacing == Facing.FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        val inspectedCaps = runCatching {
            val info = provider.getCameraInfo(selector)
            CameraCapabilities.inspect(info, cameraManager, resolvedFacing)
        }.onFailure {
            Log.w(tag, "Capability inspection failed", it)
        }.getOrNull()

        val effectiveFlash = flashOn && (inspectedCaps?.hasFlash == true)
        currentFlashOn = effectiveFlash

        val resolutionSelector = buildResolutionSelector(config.aspectMode)
        val videoFpsRange = if (config.mode == CaptureMode.VIDEO && inspectedCaps != null) {
            val resolvedFps = VideoMath.fpsFor(config.videoFps, inspectedCaps.supportedVideoFps)
            VideoMath.aeRangeFor(resolvedFps, inspectedCaps.aeFpsRanges)
        } else {
            null
        }

        val previewBuilder = Preview.Builder()
            .setResolutionSelector(resolutionSelector)
        val previewExtender = Camera2Interop.Extender(previewBuilder)
        previewExtender.setSessionCaptureCallback(awbSamplerCallback)
        PureCaptureConfig.applyToExtender(
            extender = previewExtender,
            caps = inspectedCaps,
            wb = wb,
            autoBaselineGains = lastAutoGains,
            autoTransform = lastAutoTransform,
            aeFpsRange = videoFpsRange
        )
        val preview = previewBuilder.build().apply {
            setSurfaceProvider { request ->
                _surfaceRequest.value = request
            }
        }

        stopLiveRecordingQuietly()
        detachObservers()
        imageCapture = null
        videoCapture = null
        livePhotoVideoCapture = null

        try {
            provider.unbindAll()
            val camera = if (config.mode == CaptureMode.VIDEO && inspectedCaps?.supportsVideo != false) {
                val resolvedQuality = resolveQuality(config.videoQuality, inspectedCaps)
                val resolvedFps = inspectedCaps?.let {
                    VideoMath.fpsFor(config.videoFps, it.supportedVideoFps)
                } ?: 30
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(
                            resolvedQuality,
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)
                        )
                    )
                    .setAspectRatio(toCameraXAspect(config.aspectMode))
                    .build()
                val videoBuilder = VideoCapture.Builder(recorder)
                    .setTargetRotation(targetRotation)
                    .setTargetFrameRate(Range(resolvedFps, resolvedFps))
                    .setMirrorMode(
                        if (config.frontMirrorSave) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY
                        else MirrorMode.MIRROR_MODE_OFF
                    )
                    .setVideoStabilizationEnabled(false)
                PureCaptureConfig.applyToExtender(
                    extender = Camera2Interop.Extender(videoBuilder),
                    caps = inspectedCaps,
                    wb = wb,
                    autoBaselineGains = lastAutoGains,
                    autoTransform = lastAutoTransform,
                    aeFpsRange = videoFpsRange
                )
                val vc = videoBuilder.build()
                videoCapture = vc
                provider.bindToLifecycle(lifecycleOwner, selector, preview, vc)
            } else {
                val icBuilder = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(STILL_JPEG_QUALITY)
                    .setResolutionSelector(resolutionSelector)
                    .setTargetRotation(targetRotation)
                    .setFlashMode(
                        if (effectiveFlash) ImageCapture.FLASH_MODE_ON
                        else ImageCapture.FLASH_MODE_OFF
                    )
                PureCaptureConfig.applyToExtender(
                    extender = Camera2Interop.Extender(icBuilder),
                    caps = inspectedCaps,
                    wb = wb,
                    autoBaselineGains = lastAutoGains,
                    autoTransform = lastAutoTransform,
                    aeFpsRange = null
                )
                val ic = icBuilder.build()
                imageCapture = ic

                // Only attach the lightweight HD Motion Photo recorder when Live Photos is AUTO.
                if (config.livePhotoMode == LivePhotoMode.AUTO && inspectedCaps?.supportsVideo == true) {
                    val liveRecorder = Recorder.Builder()
                        .setQualitySelector(
                            QualitySelector.from(
                                Quality.HD,
                                FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)
                            )
                        )
                        .setAspectRatio(toCameraXAspect(config.aspectMode))
                        .build()
                    val liveVcBuilder = VideoCapture.Builder(liveRecorder)
                        .setTargetRotation(targetRotation)
                        .setMirrorMode(
                            if (config.frontMirrorSave) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY
                            else MirrorMode.MIRROR_MODE_OFF
                        )
                        .setVideoStabilizationEnabled(false)
                    PureCaptureConfig.applyToExtender(
                        extender = Camera2Interop.Extender(liveVcBuilder),
                        caps = inspectedCaps,
                        wb = wb,
                        autoBaselineGains = lastAutoGains,
                        autoTransform = lastAutoTransform,
                        aeFpsRange = null
                    )
                    val liveVc = liveVcBuilder.build()
                    try {
                        val cam = provider.bindToLifecycle(lifecycleOwner, selector, preview, ic, liveVc)
                        livePhotoVideoCapture = liveVc
                        cam
                    } catch (t: Throwable) {
                        Log.w(tag, "3-stream Live Photo bind unsupported on this lens; using standard still", t)
                        livePhotoVideoCapture = null
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, selector, preview, ic)
                    }
                } else {
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, ic)
                }
            }

            boundCamera = camera
            val finalCaps = CameraCapabilities.inspect(camera.cameraInfo, cameraManager, resolvedFacing)
            _capabilities.value = finalCaps
            attachObservers(lifecycleOwner, camera)

            if (finalCaps.hasFlash) {
                camera.cameraControl.enableTorch(config.mode == CaptureMode.VIDEO && effectiveFlash)
            }

            applyRuntimeCamera2Options(camera, finalCaps, wb, videoFpsRange)
            _isReady.value = true
            Log.i(
                tag,
                "Bound facing=$resolvedFacing mode=${config.mode} live=${livePhotoVideoCapture != null} " +
                    "manualPost=${finalCaps.supportsManualPostProcessing}"
            )
        } catch (t: Throwable) {
            Log.e(tag, "CameraX bindToLifecycle failed", t)
            _cameraError.value = "Could not open camera: ${t.message ?: "configuration error"}"
        }
    }

    // ------------------------------------------------------------------ live controls (no rebind)

    @OptIn(ExperimentalCamera2Interop::class)
    fun setWhiteBalance(wb: WhiteBalanceMode) {
        currentWb = wb
        val camera = boundCamera ?: return
        val caps = _capabilities.value ?: return
        val videoFpsRange = if (currentConfig.mode == CaptureMode.VIDEO) {
            val fps = VideoMath.fpsFor(currentConfig.videoFps, caps.supportedVideoFps)
            VideoMath.aeRangeFor(fps, caps.aeFpsRanges)
        } else {
            null
        }
        applyRuntimeCamera2Options(camera, caps, wb, videoFpsRange)
    }

    fun setFlash(on: Boolean) {
        val caps = _capabilities.value ?: return
        val effective = on && caps.hasFlash
        currentFlashOn = effective
        if (currentConfig.mode == CaptureMode.VIDEO) {
            boundCamera?.cameraControl?.enableTorch(effective)
        } else {
            boundCamera?.cameraControl?.enableTorch(false)
            imageCapture?.flashMode = if (effective) {
                ImageCapture.FLASH_MODE_ON
            } else {
                ImageCapture.FLASH_MODE_OFF
            }
        }
    }

    fun setZoomRatio(ratio: Float) {
        val caps = _capabilities.value ?: return
        val clamped = ratio.coerceIn(caps.minZoomRatio, caps.maxZoomRatio)
        boundCamera?.cameraControl?.setZoomRatio(clamped)
    }

    fun setExposureCompensation(ev: Float) {
        val caps = _capabilities.value ?: return
        if (!caps.supportsExposureCompensation) return
        val index = (ev / caps.exposureStepEv)
            .roundToInt()
            .coerceIn(caps.exposureIndexRange.first, caps.exposureIndexRange.last)
        boundCamera?.cameraControl?.setExposureCompensationIndex(index)
    }

    fun tapToFocus(point: MeteringPoint) {
        val control = boundCamera?.cameraControl ?: return
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        )
            .setAutoCancelDuration(4, TimeUnit.SECONDS)
            .build()
        control.startFocusAndMetering(action)
    }

    fun setTargetRotation(surfaceRotation: Int) {
        targetRotation = surfaceRotation
        imageCapture?.targetRotation = surfaceRotation
        videoCapture?.targetRotation = surfaceRotation
        livePhotoVideoCapture?.targetRotation = surfaceRotation
    }

    fun clearError() {
        _cameraError.value = null
    }

    // ------------------------------------------------------------------ photo + Live Photo capture

    fun capturePhoto(
        overlays: Set<OverlayStyle>,
        mirrorFrontPhotos: Boolean,
        onStarted: () -> Unit,
        onFinished: (error: String?) -> Unit
    ) {
        val ic = imageCapture ?: run {
            onFinished("Camera is not ready yet")
            return
        }
        val caps = _capabilities.value
        val facing = caps?.facing ?: currentConfig.facing
        val mirrorHorizontal = facing == Facing.FRONT && mirrorFrontPhotos

        val wantFlash = currentFlashOn && (caps?.hasFlash == true)
        ic.flashMode = if (wantFlash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF

        // Google Camera Auto behavior: skip Live Photo automatically when flash is active.
        val liveVc = livePhotoVideoCapture
        val canCaptureLive = currentConfig.livePhotoMode == LivePhotoMode.AUTO &&
            !wantFlash &&
            liveVc != null

        if (canCaptureLive && liveVc != null) {
            if (activeLiveRecording != null) {
                // User fired another shot while the previous shot's silent clip was still running.
                // Quietly cancel the previous clip and take this shot immediately with zero delay.
                stopLiveRecordingQuietly()
                captureStandardPhoto(ic, overlays, mirrorHorizontal, onStarted, onFinished)
            } else {
                captureLivePhoto(ic, liveVc, overlays, mirrorHorizontal, onStarted, onFinished)
            }
        } else {
            captureStandardPhoto(ic, overlays, mirrorHorizontal, onStarted, onFinished)
        }
    }

    private fun captureStandardPhoto(
        ic: ImageCapture,
        overlays: Set<OverlayStyle>,
        mirrorHorizontal: Boolean,
        onStarted: () -> Unit,
        onFinished: (error: String?) -> Unit
    ) {
        ic.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureStarted() {
                    mainExecutor.execute(onStarted)
                }

                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        val width = image.width
                        val height = image.height
                        image.close()

                        runCatching {
                            previewFromJpeg(bytes, width, height, mirrorHorizontal)
                        }.getOrNull()?.let { thumb ->
                            mainExecutor.execute { onPhotoPreview(thumb) }
                        }

                        photoSaver.save(
                            jpeg = bytes,
                            width = width,
                            height = height,
                            overlays = overlays,
                            mirrorHorizontal = mirrorHorizontal
                        )
                        mainExecutor.execute { onFinished(null) }
                    } catch (t: Throwable) {
                        runCatching { image.close() }
                        Log.e(tag, "Failed reading captured JPEG", t)
                        mainExecutor.execute { onFinished("Could not read captured photo") }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e(tag, "ImageCapture failed: ${exception.imageCaptureError}", exception)
                    mainExecutor.execute { onFinished(exception.message ?: "Capture failed") }
                }
            }
        )
    }

    /**
     * Captures the still JPEG and saves it to MediaStore IMMEDIATELY (zero gallery or shutter
     * delay), while silently recording a short 1.5 s HD clip in the background. Once the clip
     * finishes, runs strict scene motion detection; only if deliberate subject movement occurred
     * does it silently upgrade the already-saved MediaStore entry in place into a `.MP.jpg`
     * Motion Photo and show the brief post-save notice.
     */
    private fun captureLivePhoto(
        ic: ImageCapture,
        liveVc: VideoCapture<Recorder>,
        overlays: Set<OverlayStyle>,
        mirrorHorizontal: Boolean,
        onStarted: () -> Unit,
        onFinished: (error: String?) -> Unit
    ) {
        val token = liveSessionSeq.incrementAndGet()
        val captureTs = System.currentTimeMillis()
        val overlaySeed = System.nanoTime()
        val tempFile = File(context.cacheDir, "motion_${captureTs}.mp4")
        val overlaidTempFile = File(context.cacheDir, "motion_ov_${captureTs}.mp4")

        val lock = Any()
        var savedUri: Uri? = null
        var savedWidth = 0
        var savedHeight = 0
        var preparedJpeg: ByteArray? = null
        var mp4Bytes: ByteArray? = null
        var clipFinished = false
        val upgraded = AtomicBoolean(false)

        fun tryUpgrade() {
            val targetUri: Uri
            val w: Int
            val h: Int
            val jpegToMux: ByteArray
            val clipToMux: ByteArray
            synchronized(lock) {
                if (liveSessionSeq.get() != token) {
                    preparedJpeg = null
                    mp4Bytes = null
                    return
                }
                if (clipFinished && mp4Bytes == null) {
                    // No significant motion or clip failed: release retained JPEG memory immediately.
                    preparedJpeg = null
                    return
                }
                val u = savedUri ?: return
                val j = preparedJpeg ?: return
                val m = mp4Bytes ?: return
                if (!upgraded.compareAndSet(false, true)) return
                targetUri = u
                w = savedWidth
                h = savedHeight
                jpegToMux = j
                clipToMux = m
                preparedJpeg = null
                mp4Bytes = null
            }
            photoSaver.upgradeToMotionPhoto(
                originalUri = targetUri,
                orientedJpeg = jpegToMux,
                width = w,
                height = h,
                motionMp4 = clipToMux,
                timestamp = captureTs,
                onUpgraded = { newUri -> onLivePhotoSaved(targetUri, newUri) }
            )
        }

        val stopRunnable = Runnable {
            if (liveSessionSeq.get() == token) {
                runCatching { activeLiveRecording?.stop() }
            }
        }
        val watchdogRunnable = Runnable {
            if (liveSessionSeq.get() == token) {
                synchronized(lock) {
                    clipFinished = true
                    mp4Bytes = null
                    preparedJpeg = null
                }
                stopLiveRecordingQuietly()
                runCatching { tempFile.delete() }
                runCatching { overlaidTempFile.delete() }
            }
        }
        activeLiveStopRunnable = stopRunnable
        activeLiveWatchdogRunnable = watchdogRunnable

        try {
            val outputOptions = FileOutputOptions.Builder(tempFile).build()
            activeLiveRecording = liveVc.output.prepareRecording(context, outputOptions)
                .start(mainExecutor) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            if (liveSessionSeq.get() == token) {
                                mainHandler.postDelayed(stopRunnable, LIVE_PHOTO_DURATION_MS)
                            }
                        }
                        is VideoRecordEvent.Finalize -> {
                            mainHandler.removeCallbacks(stopRunnable)
                            mainHandler.removeCallbacks(watchdogRunnable)
                            if (liveSessionSeq.get() == token) {
                                activeLiveRecording = null
                                activeLiveStopRunnable = null
                                activeLiveWatchdogRunnable = null
                            }
                            val stillValid = liveSessionSeq.get() == token
                            val hasClip = stillValid &&
                                !event.hasError() &&
                                tempFile.exists() &&
                                tempFile.length() > 4_096L
                            if (hasClip) {
                                livePostExecutor.execute {
                                    val clipBytes = try {
                                        if (liveSessionSeq.get() == token &&
                                            MotionDetector.hasSignificantMotion(tempFile)
                                        ) {
                                            val sourceFile = if (overlays.isNotEmpty() &&
                                                liveSessionSeq.get() == token &&
                                                MotionClipOverlay.apply(
                                                    inputFile = tempFile,
                                                    outputFile = overlaidTempFile,
                                                    styles = overlays,
                                                    seed = overlaySeed
                                                )
                                            ) {
                                                overlaidTempFile
                                            } else {
                                                tempFile
                                            }
                                            if (liveSessionSeq.get() == token) {
                                                sourceFile.readBytes()
                                            } else {
                                                null
                                            }
                                        } else {
                                            null
                                        }
                                    } catch (t: Throwable) {
                                        Log.w(tag, "Live Photo clip processing failed", t)
                                        null
                                    } finally {
                                        runCatching { tempFile.delete() }
                                        runCatching { overlaidTempFile.delete() }
                                    }
                                    synchronized(lock) {
                                        mp4Bytes = clipBytes
                                        clipFinished = true
                                    }
                                    tryUpgrade()
                                }
                            } else {
                                runCatching { tempFile.delete() }
                                runCatching { overlaidTempFile.delete() }
                                synchronized(lock) {
                                    mp4Bytes = null
                                    clipFinished = true
                                }
                                tryUpgrade()
                            }
                        }
                    }
                }
            mainHandler.postDelayed(watchdogRunnable, LIVE_PHOTO_WATCHDOG_MS)
        } catch (t: Throwable) {
            Log.w(tag, "Live Photo background clip could not start; standard still only", t)
            mainHandler.removeCallbacks(stopRunnable)
            mainHandler.removeCallbacks(watchdogRunnable)
            activeLiveStopRunnable = null
            activeLiveWatchdogRunnable = null
            runCatching { tempFile.delete() }
            runCatching { overlaidTempFile.delete() }
            synchronized(lock) {
                clipFinished = true
                mp4Bytes = null
            }
        }

        ic.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureStarted() {
                    mainExecutor.execute(onStarted)
                }

                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        val width = image.width
                        val height = image.height
                        image.close()

                        // Instant gallery preview thumbnail with zero delay.
                        runCatching {
                            previewFromJpeg(bytes, width, height, mirrorHorizontal)
                        }.getOrNull()?.let { thumb ->
                            mainExecutor.execute { onPhotoPreview(thumb) }
                        }

                        // Save standard JPEG immediately so gallery & shutter feel instantaneous.
                        photoSaver.save(
                            jpeg = bytes,
                            width = width,
                            height = height,
                            timestamp = captureTs,
                            overlays = overlays,
                            overlaySeed = overlaySeed,
                            mirrorHorizontal = mirrorHorizontal,
                            onPrepared = { uri, oriented, _ ->
                                synchronized(lock) {
                                    if (!clipFinished || mp4Bytes != null) {
                                        savedUri = uri
                                        savedWidth = width
                                        savedHeight = height
                                        preparedJpeg = oriented
                                    }
                                }
                                tryUpgrade()
                            }
                        )
                        // Unlock shutter right away without waiting for background Live Photo clip.
                        mainExecutor.execute { onFinished(null) }
                    } catch (t: Throwable) {
                        runCatching { image.close() }
                        stopLiveRecordingQuietly()
                        runCatching { tempFile.delete() }
                        runCatching { overlaidTempFile.delete() }
                        Log.e(tag, "Failed reading captured JPEG", t)
                        mainExecutor.execute { onFinished("Could not read captured photo") }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    stopLiveRecordingQuietly()
                    runCatching { tempFile.delete() }
                    runCatching { overlaidTempFile.delete() }
                    Log.e(tag, "Live Photo ImageCapture failed: ${exception.imageCaptureError}", exception)
                    mainExecutor.execute { onFinished(exception.message ?: "Capture failed") }
                }
            }
        )
    }

    private fun stopLiveRecordingQuietly() {
        liveSessionSeq.incrementAndGet()
        activeLiveStopRunnable?.let { mainHandler.removeCallbacks(it) }
        activeLiveWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        activeLiveStopRunnable = null
        activeLiveWatchdogRunnable = null
        runCatching { activeLiveRecording?.stop() }
        activeLiveRecording = null
    }

    // ------------------------------------------------------------------ video capture

    @SuppressLint("MissingPermission")
    fun startRecording(withAudio: Boolean) {
        val vc = videoCapture ?: run {
            onRecordingFinished(null, "Video recorder is not ready")
            return
        }
        if (activeRecording != null) return
        beginRecording(vc, withAudio, allowSilentFallback = withAudio)
    }

    @SuppressLint("MissingPermission")
    private fun beginRecording(
        vc: VideoCapture<Recorder>,
        withAudio: Boolean,
        allowSilentFallback: Boolean
    ) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "VID_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Camera")
        }
        val outputOptions = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )
            .setContentValues(contentValues)
            .build()

        val pending = vc.output.prepareRecording(context, outputOptions).apply {
            if (withAudio) withAudioEnabled()
        }

        activeRecording = pending.start(mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    onRecordingStarted(withAudio)
                }
                is VideoRecordEvent.Status -> {
                    val ms = event.recordingStats.recordedDurationNanos / 1_000_000L
                    onRecordingDuration(ms)
                }
                is VideoRecordEvent.Finalize -> {
                    activeRecording = null
                    if (event.hasError()) {
                        val isAudioInitError = event.error == VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR ||
                            event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
                        if (allowSilentFallback && isAudioInitError &&
                            event.recordingStats.recordedDurationNanos == 0L
                        ) {
                            Log.w(tag, "Audio recording failed; retrying silently")
                            beginRecording(vc, withAudio = false, allowSilentFallback = false)
                            return@start
                        }
                        if (event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) {
                            onRecordingFinished(null, null)
                        } else {
                            Log.e(tag, "Video finalize error=${event.error}", event.cause)
                            onRecordingFinished(null, "Could not save video")
                        }
                    } else {
                        onRecordingFinished(event.outputResults.outputUri, null)
                    }
                }
            }
        }
    }

    fun stopRecording() {
        activeRecording?.stop()
    }

    fun shutdown() {
        activeRecording?.stop()
        activeRecording = null
        stopLiveRecordingQuietly()
        detachObservers()
        runCatching { cameraProvider?.unbindAll() }
        _surfaceRequest.value = null
        captureExecutor.shutdown()
        livePostExecutor.shutdown()
        photoSaver.shutdown()
    }

    // ------------------------------------------------------------------ helpers

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyRuntimeCamera2Options(
        camera: Camera,
        caps: CameraCapabilities,
        wb: WhiteBalanceMode,
        aeFpsRange: IntRange?
    ) {
        val options = PureCaptureConfig.buildRuntimeOptions(
            caps = caps,
            wb = wb,
            autoBaselineGains = lastAutoGains,
            autoTransform = lastAutoTransform,
            aeFpsRange = aeFpsRange
        )
        runCatching {
            Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(options)
        }.onFailure {
            Log.w(tag, "Failed to apply Camera2 runtime options", it)
        }
    }

    private fun attachObservers(lifecycleOwner: LifecycleOwner, camera: Camera) {
        observedCamera = camera
        camera.cameraInfo.zoomState.observe(lifecycleOwner, zoomObserver)
        camera.cameraInfo.cameraState.observe(lifecycleOwner, cameraStateObserver)
    }

    private fun detachObservers() {
        observedCamera?.let { cam ->
            cam.cameraInfo.zoomState.removeObserver(zoomObserver)
            cam.cameraInfo.cameraState.removeObserver(cameraStateObserver)
        }
        observedCamera = null
    }

    private fun buildResolutionSelector(aspectMode: CaptureAspectMode): ResolutionSelector {
        val strategy = when (aspectMode) {
            CaptureAspectMode.PORTRAIT_9_16 -> AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            CaptureAspectMode.ORIGINAL -> AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }
        return ResolutionSelector.Builder()
            .setAspectRatioStrategy(strategy)
            .build()
    }

    private fun toCameraXAspect(aspectMode: CaptureAspectMode): Int = when (aspectMode) {
        CaptureAspectMode.PORTRAIT_9_16 -> AspectRatio.RATIO_16_9
        CaptureAspectMode.ORIGINAL -> AspectRatio.RATIO_4_3
    }

    private fun resolveQuality(
        preferred: VideoQualityOption,
        caps: CameraCapabilities?
    ): Quality {
        val chosen = if (caps != null && preferred in caps.supportedVideoQualities) {
            preferred
        } else {
            VideoMath.defaultQuality(caps?.supportedVideoQualities.orEmpty()) ?: preferred
        }
        return when (chosen) {
            VideoQualityOption.UHD_4K -> Quality.UHD
            VideoQualityOption.FHD_1080P -> Quality.FHD
            VideoQualityOption.HD_720P -> Quality.HD
        }
    }

    private companion object {
        const val STILL_JPEG_QUALITY = 85
        const val WB_SAMPLE_INTERVAL_MS = 600L
        const val LIVE_PHOTO_DURATION_MS = 1_500L
        const val LIVE_PHOTO_WATCHDOG_MS = 2_800L
    }
}
