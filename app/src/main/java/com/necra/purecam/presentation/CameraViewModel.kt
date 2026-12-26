package com.necra.purecam.presentation

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.view.Surface
import androidx.annotation.StringRes
import androidx.camera.core.MeteringPoint
import androidx.camera.core.SurfaceRequest
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.necra.purecam.R
import com.necra.purecam.camera.CameraBindConfig
import com.necra.purecam.camera.CameraCapabilities
import com.necra.purecam.camera.PureCameraEngine
import com.necra.purecam.core.CaptureAspectMode
import com.necra.purecam.core.CaptureMode
import com.necra.purecam.core.Facing
import com.necra.purecam.core.LensStop
import com.necra.purecam.core.LivePhotoMode
import com.necra.purecam.core.OverlayStyle
import com.necra.purecam.core.TimerMode
import com.necra.purecam.core.VideoMath
import com.necra.purecam.core.VideoQualityOption
import com.necra.purecam.core.WbPreset
import com.necra.purecam.core.WhiteBalanceMode
import com.necra.purecam.data.UiPreferences
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = UiPreferences(application)

    private val engine = PureCameraEngine(
        context = application,
        onPhotoPreview = { bmp ->
            _captureUi.update {
                it.copy(instantPreview = bmp, instantPreviewBaseUri = it.lastMediaUri)
            }
        },
        onPhotoSaved = { uri, error ->
            if (uri != null) {
                prefs.lastPhoto = uri
                prefs.lastMediaIsVideo = false
                _captureUi.update {
                    it.copy(lastMediaUri = uri, lastMediaIsVideo = false)
                }
            } else if (error != null) {
                _captureUi.update { it.copy(instantPreview = null, instantPreviewBaseUri = null) }
                emitStatus(error)
            }
        },
        onLivePhotoSaved = { oldUri, newUri ->
            if (prefs.lastPhoto == oldUri) {
                prefs.lastPhoto = newUri
            }
            _captureUi.update { state ->
                if (state.lastMediaUri == oldUri) {
                    state.copy(lastMediaUri = newUri)
                } else {
                    state
                }
            }
            emitStatus(str(R.string.live_photo_saved))
        },
        onRecordingStarted = { withAudio ->
            _captureUi.update { it.copy(recording = true, recordingDurationMs = 0L) }
            syncBusyFlag()
            if (!withAudio) emitStatus(str(R.string.recording_without_audio))
        },
        onRecordingDuration = { durationMs ->
            _captureUi.update { it.copy(recordingDurationMs = durationMs) }
        },
        onRecordingFinished = { uri, error ->
            _captureUi.update { it.copy(recording = false, recordingDurationMs = 0L) }
            syncBusyFlag()
            if (uri != null) {
                prefs.lastPhoto = uri
                prefs.lastMediaIsVideo = true
                _captureUi.update {
                    it.copy(
                        lastMediaUri = uri,
                        lastMediaIsVideo = true,
                        instantPreview = null,
                        instantPreviewBaseUri = null
                    )
                }
                emitStatus(str(R.string.video_saved))
            } else if (error != null) {
                emitStatus(error)
            }
        }
    )

    val surfaceRequest: StateFlow<SurfaceRequest?> = engine.surfaceRequest
    val zoomRatio: StateFlow<Float> = engine.zoomRatio

    private val _deviceRotation = MutableStateFlow(0)
    val deviceRotation: StateFlow<Int> = _deviceRotation.asStateFlow()

    private val _permissionUi = MutableStateFlow(
        PermissionUiState(hasCameraPermission = hasCameraPermission())
    )
    val permissionUi: StateFlow<PermissionUiState> = _permissionUi.asStateFlow()

    private val _viewfinderUi = MutableStateFlow(
        ViewfinderUiState(
            aspectRatio = prefs.aspectMode.portraitAspect,
            facing = Facing.BACK,
            gridVisible = prefs.gridVisible
        )
    )
    val viewfinderUi: StateFlow<ViewfinderUiState> = _viewfinderUi.asStateFlow()

    private val _controlsUi = MutableStateFlow(
        ControlsUiState(
            captureMode = CaptureMode.PHOTO,
            timer = prefs.timer,
            gridVisible = prefs.gridVisible,
            livePhotoMode = prefs.livePhotoMode,
            wbMode = prefs.whiteBalance,
            steadySpecLabel = buildSpecLabel(
                mode = CaptureMode.PHOTO,
                aspectMode = prefs.aspectMode,
                livePhotoMode = prefs.livePhotoMode,
                flashOn = false,
                overlays = prefs.enabledOverlays,
                videoQuality = prefs.videoQuality,
                videoFps = prefs.videoFps
            )
        )
    )
    val controlsUi: StateFlow<ControlsUiState> = _controlsUi.asStateFlow()

    private val _captureUi = MutableStateFlow(
        CaptureUiState(
            captureMode = CaptureMode.PHOTO,
            lastMediaUri = prefs.lastPhoto,
            lastMediaIsVideo = prefs.lastMediaIsVideo
        )
    )
    val captureUi: StateFlow<CaptureUiState> = _captureUi.asStateFlow()

    private val _settingsUi = MutableStateFlow(
        SettingsUiState(
            aspectMode = prefs.aspectMode,
            livePhotoMode = prefs.livePhotoMode,
            enabledWbPresets = prefs.enabledWbPresets,
            currentWbMode = prefs.whiteBalance,
            enabledOverlays = prefs.enabledOverlays,
            frontMirrorSave = prefs.frontCameraFlipSave,
            videoQuality = prefs.videoQuality,
            videoFps = prefs.videoFps
        )
    )
    val settingsUi: StateFlow<SettingsUiState> = _settingsUi.asStateFlow()

    private val _bindConfig = MutableStateFlow(
        CameraBindConfig(
            facing = Facing.BACK,
            mode = CaptureMode.PHOTO,
            aspectMode = prefs.aspectMode,
            videoQuality = prefs.videoQuality,
            videoFps = prefs.videoFps,
            frontMirrorSave = prefs.frontCameraFlipSave,
            livePhotoMode = prefs.livePhotoMode
        )
    )
    val bindConfig: StateFlow<CameraBindConfig> = _bindConfig.asStateFlow()

    private val _signals = MutableSharedFlow<CameraSignal>(extraBufferCapacity = 16)
    val signals: SharedFlow<CameraSignal> = _signals.asSharedFlow()

    var exposureCompensationEv: Float = 0f
        private set

    private var countdownJob: Job? = null
    private var audioPermissionAsked = false
    private var pendingRecordAfterAudio = false

    init {
        viewModelScope.launch {
            combine(
                engine.capabilities,
                engine.hasBackCamera,
                engine.hasFrontCamera,
                engine.isReady
            ) { caps, hasBack, hasFront, ready ->
                EngineSnapshot(caps, hasBack, hasFront, ready)
            }.collect { snap ->
                applyCapabilities(snap)
            }
        }
        viewModelScope.launch {
            engine.cameraError.collect { err ->
                _permissionUi.update { it.copy(cameraError = err) }
            }
        }
    }

    private data class EngineSnapshot(
        val caps: CameraCapabilities?,
        val hasBack: Boolean,
        val hasFront: Boolean,
        val ready: Boolean
    )

    private fun applyCapabilities(snap: EngineSnapshot) {
        val caps = snap.caps
        val canFlip = snap.hasBack && snap.hasFront
        val supportedWb = caps?.supportedWbPresets ?: emptySet()
        val orderedWb = WbPreset.CYCLE_ORDER.filter { it in supportedWb }
        val enabledWb = _settingsUi.value.enabledWbPresets
        val wbCycleEnabled = orderedWb.any { it in enabledWb }

        val currentWb = _controlsUi.value.wbMode
        val validWb = when (currentWb) {
            WhiteBalanceMode.Auto -> WhiteBalanceMode.Auto
            is WhiteBalanceMode.Preset ->
                if (caps == null || currentWb.preset in supportedWb) currentWb else WhiteBalanceMode.Auto
        }

        val supportedQualities = caps?.supportedVideoQualities.orEmpty()
        val supportedFps = caps?.supportedVideoFps.orEmpty()
        val effectiveQuality = if (supportedQualities.isEmpty()) {
            _settingsUi.value.videoQuality
        } else if (_settingsUi.value.videoQuality in supportedQualities) {
            _settingsUi.value.videoQuality
        } else {
            VideoMath.defaultQuality(supportedQualities) ?: _settingsUi.value.videoQuality
        }
        val effectiveFps = if (supportedFps.isEmpty()) {
            _settingsUi.value.videoFps
        } else {
            VideoMath.fpsFor(_settingsUi.value.videoFps, supportedFps)
        }

        val supportsVideo = caps?.supportsVideo ?: true
        if (!supportsVideo && _controlsUi.value.captureMode == CaptureMode.VIDEO) {
            _controlsUi.update { it.copy(captureMode = CaptureMode.PHOTO) }
            _captureUi.update { it.copy(captureMode = CaptureMode.PHOTO) }
            _bindConfig.update { it.copy(mode = CaptureMode.PHOTO) }
            emitStatus(str(R.string.video_unavailable))
        }

        val flashAvailable = caps?.hasFlash == true
        val flashOn = _controlsUi.value.flashOn && flashAvailable

        _viewfinderUi.update {
            it.copy(
                facing = caps?.facing ?: _bindConfig.value.facing,
                supportsExposureCompensation = caps?.supportsExposureCompensation ?: true
            )
        }
        _settingsUi.update {
            it.copy(
                supportedWbPresets = orderedWb,
                currentWbMode = validWb,
                supportsVideo = supportsVideo,
                videoQuality = effectiveQuality,
                availableVideoQualities = supportedQualities,
                videoFps = effectiveFps,
                availableVideoFps = supportedFps
            )
        }
        _controlsUi.update {
            it.copy(
                ready = snap.ready,
                supportsVideo = supportsVideo,
                canFlip = canFlip,
                flashAvailable = flashAvailable,
                flashOn = flashOn,
                lensStops = caps?.lensStops.orEmpty(),
                minZoomRatio = caps?.minZoomRatio ?: 1f,
                maxZoomRatio = caps?.maxZoomRatio ?: 5f,
                wbMode = validWb,
                wbCycleEnabled = wbCycleEnabled,
                steadySpecLabel = buildSpecLabel(
                    mode = it.captureMode,
                    aspectMode = _settingsUi.value.aspectMode,
                    livePhotoMode = _settingsUi.value.livePhotoMode,
                    flashOn = flashOn,
                    overlays = _settingsUi.value.enabledOverlays,
                    videoQuality = effectiveQuality,
                    videoFps = effectiveFps
                )
            )
        }
    }

    // ------------------------------------------------------------------ lifecycle & binding

    suspend fun bindCamera(lifecycleOwner: LifecycleOwner, config: CameraBindConfig) {
        engine.bind(
            lifecycleOwner = lifecycleOwner,
            config = config,
            wb = _controlsUi.value.wbMode,
            flashOn = _controlsUi.value.flashOn
        )
    }

    fun onResume() {
        _permissionUi.update { it.copy(hasCameraPermission = hasCameraPermission()) }
    }

    fun onPause() {
        cancelCountdown()
        if (_captureUi.value.recording) {
            engine.stopRecording()
        }
    }

    fun resetSession() {
        if (pendingRecordAfterAudio) return
        cancelCountdown()
        if (_captureUi.value.recording) engine.stopRecording()
        exposureCompensationEv = 0f
        engine.setExposureCompensation(0f)
        engine.setZoomRatio(1f)
        engine.setFlash(false)
        _viewfinderUi.update {
            it.copy(
                facing = Facing.BACK,
                countdown = null,
                sessionGeneration = it.sessionGeneration + 1
            )
        }
        _controlsUi.update {
            it.copy(
                captureMode = CaptureMode.PHOTO,
                flashOn = false,
                steadySpecLabel = buildSpecLabel(
                    mode = CaptureMode.PHOTO,
                    aspectMode = _settingsUi.value.aspectMode,
                    livePhotoMode = _settingsUi.value.livePhotoMode,
                    flashOn = false,
                    overlays = _settingsUi.value.enabledOverlays,
                    videoQuality = _settingsUi.value.videoQuality,
                    videoFps = _settingsUi.value.videoFps
                )
            )
        }
        _captureUi.update { it.copy(captureMode = CaptureMode.PHOTO) }
        _bindConfig.update {
            it.copy(
                facing = Facing.BACK,
                mode = CaptureMode.PHOTO
            )
        }
    }

    fun setPermission(granted: Boolean) {
        _permissionUi.update {
            it.copy(
                hasCameraPermission = granted,
                cameraPermissionDenied = it.cameraPermissionDenied && !granted
            )
        }
    }

    fun onPermissionDenied() {
        _permissionUi.update { it.copy(cameraPermissionDenied = true) }
    }

    fun setDeviceRotation(degrees: Int) {
        _deviceRotation.value = degrees
        val surfaceRot = when (degrees) {
            90 -> Surface.ROTATION_270
            180 -> Surface.ROTATION_180
            270 -> Surface.ROTATION_90
            else -> Surface.ROTATION_0
        }
        engine.setTargetRotation(surfaceRot)
    }

    fun dismissError() {
        engine.clearError()
        _permissionUi.update { it.copy(cameraError = null) }
    }

    fun retryCamera() {
        engine.clearError()
        _permissionUi.update { it.copy(cameraError = null) }
        _bindConfig.value = _bindConfig.value.copy()
    }

    // ------------------------------------------------------------------ camera actions

    fun onShutter(): Boolean {
        if (_viewfinderUi.value.countdown != null) {
            cancelCountdown()
            return true
        }
        if (_controlsUi.value.captureMode == CaptureMode.VIDEO) {
            if (_captureUi.value.recording) {
                engine.stopRecording()
            } else {
                requestRecording()
            }
            return true
        }
        if (_captureUi.value.capturing) return false
        val seconds = _controlsUi.value.timer.seconds
        if (seconds == 0) firePhotoCapture() else startCountdown(seconds)
        return true
    }

    private fun firePhotoCapture() {
        if (_captureUi.value.capturing) return
        _captureUi.update { it.copy(capturing = true) }
        syncBusyFlag()
        engine.capturePhoto(
            overlays = _settingsUi.value.enabledOverlays,
            mirrorFrontPhotos = _settingsUi.value.frontMirrorSave,
            onStarted = {
                _signals.tryEmit(CameraSignal.CaptureFlash)
            },
            onFinished = { error ->
                _captureUi.update { it.copy(capturing = false) }
                syncBusyFlag()
                if (error != null) emitStatus(error)
            }
        )
    }

    private fun requestRecording() {
        if (_captureUi.value.recording || _captureUi.value.capturing) return
        if (!_controlsUi.value.supportsVideo) {
            emitStatus(str(R.string.video_unavailable))
            return
        }
        if (!hasAudioPermission() && !audioPermissionAsked) {
            audioPermissionAsked = true
            pendingRecordAfterAudio = true
            _signals.tryEmit(CameraSignal.RequestAudioPermission)
            return
        }
        engine.startRecording(withAudio = hasAudioPermission())
    }

    fun onAudioPermissionResult(granted: Boolean) {
        audioPermissionAsked = true
        if (!pendingRecordAfterAudio) return
        pendingRecordAfterAudio = false
        if (!granted) emitStatus(str(R.string.recording_without_audio))
        engine.startRecording(withAudio = granted)
    }

    fun setCaptureMode(mode: CaptureMode) {
        if (_controlsUi.value.captureMode == mode || _captureUi.value.recording || _captureUi.value.capturing) {
            return
        }
        if (mode == CaptureMode.VIDEO && !_controlsUi.value.supportsVideo) {
            emitStatus(str(R.string.video_unavailable))
            return
        }
        cancelCountdown()
        _controlsUi.update {
            it.copy(
                captureMode = mode,
                steadySpecLabel = buildSpecLabel(
                    mode = mode,
                    aspectMode = _settingsUi.value.aspectMode,
                    livePhotoMode = _settingsUi.value.livePhotoMode,
                    flashOn = it.flashOn,
                    overlays = _settingsUi.value.enabledOverlays,
                    videoQuality = _settingsUi.value.videoQuality,
                    videoFps = _settingsUi.value.videoFps
                )
            )
        }
        _captureUi.update { it.copy(captureMode = mode) }
        _bindConfig.update { it.copy(mode = mode) }
    }

    fun flipCamera() {
        if (_captureUi.value.recording || _captureUi.value.capturing || !_controlsUi.value.canFlip) return
        cancelCountdown()
        exposureCompensationEv = 0f
        val nextFacing = if (_bindConfig.value.facing == Facing.BACK) Facing.FRONT else Facing.BACK
        _viewfinderUi.update { it.copy(facing = nextFacing) }
        _controlsUi.update { it.copy(flashOn = false) }
        _bindConfig.update { it.copy(facing = nextFacing) }
    }

    fun selectLensStop(stop: LensStop) {
        if (_captureUi.value.capturing) return
        engine.setZoomRatio(stop.zoomRatio)
    }

    fun zoomBy(factor: Float) {
        engine.setZoomRatio(zoomRatio.value * factor)
    }

    fun toggleDoubleTapZoom() {
        val current = zoomRatio.value
        val max = _controlsUi.value.maxZoomRatio
        val target = if (current > 1.4f) 1f else 2f.coerceAtMost(max)
        engine.setZoomRatio(target)
    }

    fun tapToFocus(meteringPoint: MeteringPoint) {
        engine.tapToFocus(meteringPoint)
    }

    fun setExposureCompensation(ev: Float) {
        exposureCompensationEv = ev
        engine.setExposureCompensation(ev)
    }

    fun toggleFlash() {
        if (!_controlsUi.value.flashAvailable) {
            emitStatus(str(R.string.no_flash))
            return
        }
        val next = !_controlsUi.value.flashOn
        _controlsUi.update {
            it.copy(
                flashOn = next,
                steadySpecLabel = buildSpecLabel(
                    mode = it.captureMode,
                    aspectMode = _settingsUi.value.aspectMode,
                    livePhotoMode = _settingsUi.value.livePhotoMode,
                    flashOn = next,
                    overlays = _settingsUi.value.enabledOverlays,
                    videoQuality = _settingsUi.value.videoQuality,
                    videoFps = _settingsUi.value.videoFps
                )
            )
        }
        engine.setFlash(next)
        emitStatus(str(if (next) R.string.flash_on else R.string.flash_off))
    }

    fun toggleLivePhoto() {
        setLivePhotoMode(_settingsUi.value.livePhotoMode.toggle())
    }

    fun setLivePhotoMode(mode: LivePhotoMode) {
        if (_settingsUi.value.livePhotoMode == mode || _captureUi.value.recording) return
        prefs.livePhotoMode = mode
        _settingsUi.update { it.copy(livePhotoMode = mode) }
        _controlsUi.update {
            it.copy(
                livePhotoMode = mode,
                steadySpecLabel = buildSpecLabel(
                    mode = it.captureMode,
                    aspectMode = _settingsUi.value.aspectMode,
                    livePhotoMode = mode,
                    flashOn = it.flashOn,
                    overlays = _settingsUi.value.enabledOverlays,
                    videoQuality = _settingsUi.value.videoQuality,
                    videoFps = _settingsUi.value.videoFps
                )
            )
        }
        _bindConfig.update { it.copy(livePhotoMode = mode) }
        emitStatus(
            str(
                if (mode == LivePhotoMode.AUTO) R.string.live_photo_auto else R.string.live_photo_off
            )
        )
    }

    fun cycleTimer() {
        if (_captureUi.value.recording) return
        cancelCountdown()
        val next = _controlsUi.value.timer.next()
        prefs.timer = next
        _controlsUi.update { it.copy(timer = next) }
        emitStatus(
            str(
                when (next) {
                    TimerMode.OFF -> R.string.timer_off
                    TimerMode.THREE -> R.string.timer_3s_set
                    TimerMode.TEN -> R.string.timer_10s_set
                }
            )
        )
    }

    fun toggleGrid() {
        val next = !_controlsUi.value.gridVisible
        prefs.gridVisible = next
        _controlsUi.update { it.copy(gridVisible = next) }
        _viewfinderUi.update { it.copy(gridVisible = next) }
    }

    fun cycleWhiteBalance() {
        val enabled = _settingsUi.value.enabledWbPresets
        val options = _settingsUi.value.supportedWbPresets
            .filter { it in enabled }
            .map { WhiteBalanceMode.Preset(it) }
        val current = _controlsUi.value.wbMode
        val next = when (current) {
            WhiteBalanceMode.Auto -> options.firstOrNull() ?: WhiteBalanceMode.Auto
            is WhiteBalanceMode.Preset -> {
                val index = options.indexOf(current)
                when {
                    index == -1 -> options.firstOrNull() ?: WhiteBalanceMode.Auto
                    index == options.lastIndex -> WhiteBalanceMode.Auto
                    else -> options[index + 1]
                }
            }
        }
        if (next == current) return
        prefs.whiteBalance = next
        _controlsUi.update { it.copy(wbMode = next) }
        _settingsUi.update { it.copy(currentWbMode = next) }
        engine.setWhiteBalance(next)
        val label = when (next) {
            WhiteBalanceMode.Auto -> "WB · ${str(R.string.auto)}"
            is WhiteBalanceMode.Preset -> "WB · ${next.preset.label}"
        }
        emitStatus(label)
    }

    // ------------------------------------------------------------------ settings intents

    fun setCaptureAspectMode(mode: CaptureAspectMode) {
        if (_settingsUi.value.aspectMode == mode || _captureUi.value.recording) return
        prefs.aspectMode = mode
        _viewfinderUi.update { it.copy(aspectRatio = mode.portraitAspect) }
        _settingsUi.update { it.copy(aspectMode = mode) }
        _controlsUi.update {
            it.copy(
                steadySpecLabel = buildSpecLabel(
                    mode = it.captureMode,
                    aspectMode = mode,
                    livePhotoMode = _settingsUi.value.livePhotoMode,
                    flashOn = it.flashOn,
                    overlays = _settingsUi.value.enabledOverlays,
                    videoQuality = _settingsUi.value.videoQuality,
                    videoFps = _settingsUi.value.videoFps
                )
            )
        }
        _bindConfig.update { it.copy(aspectMode = mode) }
    }

    fun setWbPresetEnabled(preset: WbPreset, enabled: Boolean) {
        val current = _settingsUi.value.enabledWbPresets
        val next = if (enabled) current + preset else current - preset
        if (next == current) return
        prefs.enabledWbPresets = next
        val supported = _settingsUi.value.supportedWbPresets
        val cycleEnabled = supported.any { it in next }
        val activeWb = _controlsUi.value.wbMode
        val newWb = if (!enabled && (activeWb as? WhiteBalanceMode.Preset)?.preset == preset) {
            prefs.whiteBalance = WhiteBalanceMode.Auto
            engine.setWhiteBalance(WhiteBalanceMode.Auto)
            WhiteBalanceMode.Auto
        } else {
            activeWb
        }
        _settingsUi.update { it.copy(enabledWbPresets = next, currentWbMode = newWb) }
        _controlsUi.update { it.copy(wbMode = newWb, wbCycleEnabled = cycleEnabled) }
    }

    fun setOverlayEnabled(style: OverlayStyle, enabled: Boolean) {
        val current = _settingsUi.value.enabledOverlays
        val next = if (enabled) current + style else current - style
        if (next == current) return
        prefs.enabledOverlays = next
        _settingsUi.update { it.copy(enabledOverlays = next) }
        _controlsUi.update {
            it.copy(
                steadySpecLabel = buildSpecLabel(
                    mode = it.captureMode,
                    aspectMode = _settingsUi.value.aspectMode,
                    livePhotoMode = _settingsUi.value.livePhotoMode,
                    flashOn = it.flashOn,
                    overlays = next,
                    videoQuality = _settingsUi.value.videoQuality,
                    videoFps = _settingsUi.value.videoFps
                )
            )
        }
    }

    fun setFrontMirrorSave(enabled: Boolean) {
        if (_settingsUi.value.frontMirrorSave == enabled) return
        prefs.frontCameraFlipSave = enabled
        _settingsUi.update { it.copy(frontMirrorSave = enabled) }
        if (_controlsUi.value.captureMode == CaptureMode.VIDEO ||
            _settingsUi.value.livePhotoMode == LivePhotoMode.AUTO
        ) {
            _bindConfig.update { it.copy(frontMirrorSave = enabled) }
        }
    }

    fun setVideoQuality(quality: VideoQualityOption) {
        if (_captureUi.value.recording || quality !in _settingsUi.value.availableVideoQualities) return
        prefs.videoQuality = quality
        _settingsUi.update { it.copy(videoQuality = quality) }
        _controlsUi.update {
            it.copy(
                steadySpecLabel = buildSpecLabel(
                    mode = it.captureMode,
                    aspectMode = _settingsUi.value.aspectMode,
                    livePhotoMode = _settingsUi.value.livePhotoMode,
                    flashOn = it.flashOn,
                    overlays = _settingsUi.value.enabledOverlays,
                    videoQuality = quality,
                    videoFps = _settingsUi.value.videoFps
                )
            )
        }
        if (_controlsUi.value.captureMode == CaptureMode.VIDEO) {
            _bindConfig.update { it.copy(videoQuality = quality) }
        }
    }

    fun setVideoFps(fps: Int) {
        if (_captureUi.value.recording || fps !in _settingsUi.value.availableVideoFps) return
        prefs.videoFps = fps
        _settingsUi.update { it.copy(videoFps = fps) }
        _controlsUi.update {
            it.copy(
                steadySpecLabel = buildSpecLabel(
                    mode = it.captureMode,
                    aspectMode = _settingsUi.value.aspectMode,
                    livePhotoMode = _settingsUi.value.livePhotoMode,
                    flashOn = it.flashOn,
                    overlays = _settingsUi.value.enabledOverlays,
                    videoQuality = _settingsUi.value.videoQuality,
                    videoFps = fps
                )
            )
        }
        if (_controlsUi.value.captureMode == CaptureMode.VIDEO) {
            _bindConfig.update { it.copy(videoFps = fps) }
        }
    }

    // ------------------------------------------------------------------ internals

    private fun startCountdown(seconds: Int) {
        countdownJob?.cancel()
        countdownJob = viewModelScope.launch {
            for (remaining in seconds downTo 1) {
                _viewfinderUi.update { it.copy(countdown = remaining) }
                delay(1_000)
            }
            _viewfinderUi.update { it.copy(countdown = null) }
            firePhotoCapture()
        }
    }

    private fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        if (_viewfinderUi.value.countdown != null) {
            _viewfinderUi.update { it.copy(countdown = null) }
        }
    }

    private fun syncBusyFlag() {
        val busy = _captureUi.value.capturing || _captureUi.value.recording
        _controlsUi.update { it.copy(busy = busy) }
        _settingsUi.update { it.copy(recordingBusy = _captureUi.value.recording) }
    }

    private fun buildSpecLabel(
        mode: CaptureMode,
        aspectMode: CaptureAspectMode,
        livePhotoMode: LivePhotoMode,
        flashOn: Boolean,
        overlays: Set<OverlayStyle>,
        videoQuality: VideoQualityOption,
        videoFps: Int
    ): String = if (mode == CaptureMode.VIDEO) {
        "${videoQuality.label} · $videoFps fps"
    } else {
        val ratio = when (aspectMode) {
            CaptureAspectMode.PORTRAIT_9_16 -> "9:16"
            CaptureAspectMode.ORIGINAL -> "4:3"
        }
        if (overlays.isEmpty()) "JPG · $ratio" else "JPG · $ratio · Film"
    }

    private fun emitStatus(text: String) {
        _signals.tryEmit(CameraSignal.StatusPill(text))
    }

    private fun str(@StringRes id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)

    private fun hasCameraPermission(): Boolean = getApplication<Application>()
        .checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasAudioPermission(): Boolean = getApplication<Application>()
        .checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onCleared() {
        countdownJob?.cancel()
        engine.shutdown()
        super.onCleared()
    }
}
