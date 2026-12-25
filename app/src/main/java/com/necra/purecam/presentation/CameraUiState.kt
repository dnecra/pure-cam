package com.necra.purecam.presentation

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable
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

@Immutable
data class PermissionUiState(
    val hasCameraPermission: Boolean = false,
    val cameraPermissionDenied: Boolean = false,
    val cameraError: String? = null
)

@Immutable
data class ViewfinderUiState(
    val aspectRatio: Float = CaptureAspectMode.PORTRAIT_9_16.portraitAspect,
    val facing: Facing = Facing.BACK,
    val gridVisible: Boolean = false,
    val countdown: Int? = null,
    val supportsExposureCompensation: Boolean = true,
    val sessionGeneration: Int = 0
)

@Immutable
data class ControlsUiState(
    val ready: Boolean = false,
    val captureMode: CaptureMode = CaptureMode.PHOTO,
    val supportsVideo: Boolean = true,
    val canFlip: Boolean = false,
    val flashOn: Boolean = false,
    val flashAvailable: Boolean = false,
    val timer: TimerMode = TimerMode.OFF,
    val gridVisible: Boolean = false,
    val livePhotoMode: LivePhotoMode = LivePhotoMode.OFF,
    val lensStops: List<LensStop> = emptyList(),
    val minZoomRatio: Float = 1f,
    val maxZoomRatio: Float = 5f,
    val wbMode: WhiteBalanceMode = WhiteBalanceMode.Auto,
    val wbCycleEnabled: Boolean = false,
    val steadySpecLabel: String = "JPG · 9:16",
    val busy: Boolean = false
)

@Immutable
data class CaptureUiState(
    val capturing: Boolean = false,
    val recording: Boolean = false,
    val recordingDurationMs: Long = 0L,
    val captureMode: CaptureMode = CaptureMode.PHOTO,
    val lastMediaUri: Uri? = null,
    val lastMediaIsVideo: Boolean = false,
    val instantPreview: Bitmap? = null,
    val instantPreviewBaseUri: Uri? = null
)

@Immutable
data class SettingsUiState(
    val aspectMode: CaptureAspectMode = CaptureAspectMode.PORTRAIT_9_16,
    val livePhotoMode: LivePhotoMode = LivePhotoMode.OFF,
    val supportedWbPresets: List<WbPreset> = emptyList(),
    val enabledWbPresets: Set<WbPreset> = setOf(
        WbPreset.INCANDESCENT,
        WbPreset.CLOUDY_DAYLIGHT,
        WbPreset.TWILIGHT
    ),
    val currentWbMode: WhiteBalanceMode = WhiteBalanceMode.Auto,
    val enabledOverlays: Set<OverlayStyle> = emptySet(),
    val frontMirrorSave: Boolean = true,
    val supportsVideo: Boolean = true,
    val videoQuality: VideoQualityOption = VideoQualityOption.FHD_1080P,
    val availableVideoQualities: List<VideoQualityOption> = emptyList(),
    val videoFps: Int = VideoMath.DEFAULT_FPS,
    val availableVideoFps: List<Int> = emptyList(),
    val recordingBusy: Boolean = false
)

sealed interface CameraSignal {
    data object CaptureFlash : CameraSignal
    data object RequestAudioPermission : CameraSignal
    data class StatusPill(val text: String) : CameraSignal
}
