package com.necra.purecam.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.DynamicRange
import androidx.camera.video.Quality
import androidx.camera.video.Recorder
import com.necra.purecam.core.Facing
import com.necra.purecam.core.LensMath
import com.necra.purecam.core.LensStop
import com.necra.purecam.core.VideoMath
import com.necra.purecam.core.VideoQualityOption
import com.necra.purecam.core.WbPreset
import kotlin.math.sqrt

data class CameraCapabilities(
    val cameraId: String,
    val facing: Facing,
    val hasFlash: Boolean,
    val lensStops: List<LensStop>,
    val minZoomRatio: Float,
    val maxZoomRatio: Float,
    val exposureIndexRange: IntRange,
    val exposureStepEv: Float,
    val supportsManualPostProcessing: Boolean,
    val supportedWbPresets: Set<WbPreset>,
    val supportedVideoQualities: List<VideoQualityOption>,
    val supportedVideoFps: List<Int>,
    val aeFpsRanges: List<IntRange>,
    val noiseReductionOff: Boolean,
    val edgeOff: Boolean,
    val hotPixelOff: Boolean,
    val aberrationOff: Boolean,
    val distortionOff: Boolean,
    val videoStabilizationOff: Boolean,
    val tonemapPresetCurve: Boolean
) {
    val supportsVideo: Boolean get() = supportedVideoQualities.isNotEmpty()
    val supportsExposureCompensation: Boolean
        get() = exposureStepEv > 0f && exposureIndexRange.first < exposureIndexRange.last

    companion object {
        @OptIn(ExperimentalCamera2Interop::class)
        fun inspect(
            cameraInfo: CameraInfo,
            cameraManager: CameraManager,
            facing: Facing
        ): CameraCapabilities {
            val c2 = Camera2CameraInfo.from(cameraInfo)
            val cameraId = c2.cameraId
            val zoom = cameraInfo.zoomState.value
            val minZoom = (zoom?.minZoomRatio ?: 1f).coerceIn(0.25f, 1f)
            val maxZoom = (zoom?.maxZoomRatio ?: 1f).coerceIn(1f, 8f)

            val physicalFocals = readPhysicalFocalEquivalents(cameraManager, cameraId)
            val lensStops = LensMath.buildLensStops(physicalFocals, minZoom, maxZoom)

            val expState = cameraInfo.exposureState
            val expRange = if (expState.isExposureCompensationSupported) {
                expState.exposureCompensationRange.lower..expState.exposureCompensationRange.upper
            } else {
                0..0
            }
            val expStep = if (expState.isExposureCompensationSupported) {
                expState.exposureCompensationStep.toFloat()
            } else {
                0f
            }

            val reqCaps = c2.getCameraCharacteristic(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES
            ) ?: intArrayOf()
            val manualPost = reqCaps.contains(
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING
            )

            val awbModes = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
                ?: intArrayOf()
            // With MANUAL_POST_PROCESSING, all 6 custom RGGB color-correction WB looks work
            // regardless of which AWB presets the HAL advertises.
            val wbPresets = if (manualPost) {
                WbPreset.entries.toSet()
            } else {
                awbModes.toList().mapNotNull(::toWbPreset).toSet()
            }

            val aeRanges = c2.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
            )?.map { it.lower..it.upper }.orEmpty()

            val videoCaps = Recorder.getVideoCapabilities(cameraInfo)
            val supportedQualities = runCatching {
                videoCaps.getSupportedQualities(DynamicRange.SDR)
            }.getOrDefault(emptyList())
            val qualityOptions = buildList {
                if (Quality.UHD in supportedQualities) add(VideoQualityOption.UHD_4K)
                if (Quality.FHD in supportedQualities) add(VideoQualityOption.FHD_1080P)
                if (Quality.HD in supportedQualities) add(VideoQualityOption.HD_720P)
            }

            val nrModes = c2.getCameraCharacteristic(
                CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES
            ) ?: intArrayOf()
            val edgeModes = c2.getCameraCharacteristic(
                CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES
            ) ?: intArrayOf()
            val hotPixelModes = c2.getCameraCharacteristic(
                CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES
            ) ?: intArrayOf()
            val aberrationModes = c2.getCameraCharacteristic(
                CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES
            ) ?: intArrayOf()
            val distortionModes = c2.getCameraCharacteristic(
                CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES
            ) ?: intArrayOf()
            val stabModes = c2.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
            ) ?: intArrayOf()
            val tonemapModes = c2.getCameraCharacteristic(
                CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES
            ) ?: intArrayOf()

            return CameraCapabilities(
                cameraId = cameraId,
                facing = facing,
                hasFlash = cameraInfo.hasFlashUnit(),
                lensStops = lensStops,
                minZoomRatio = minZoom,
                maxZoomRatio = maxZoom,
                exposureIndexRange = expRange,
                exposureStepEv = expStep,
                supportsManualPostProcessing = manualPost,
                supportedWbPresets = wbPresets,
                supportedVideoQualities = qualityOptions,
                supportedVideoFps = VideoMath.supportedFps(aeRanges),
                aeFpsRanges = aeRanges,
                noiseReductionOff = nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_OFF),
                edgeOff = edgeModes.contains(CameraMetadata.EDGE_MODE_OFF),
                hotPixelOff = hotPixelModes.contains(CameraMetadata.HOT_PIXEL_MODE_OFF),
                aberrationOff = aberrationModes.contains(CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF),
                distortionOff = distortionModes.contains(CameraMetadata.DISTORTION_CORRECTION_MODE_OFF),
                videoStabilizationOff = stabModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF),
                tonemapPresetCurve = tonemapModes.contains(CameraMetadata.TONEMAP_MODE_PRESET_CURVE)
            )
        }

        private fun readPhysicalFocalEquivalents(
            cameraManager: CameraManager,
            cameraId: String
        ): List<Float> = runCatching {
            val ch = cameraManager.getCameraCharacteristics(cameraId)
            val pids = ch.physicalCameraIds
            if (pids.isEmpty()) return emptyList()
            pids.mapNotNull { pid ->
                runCatching {
                    equivalentFocalMm(cameraManager.getCameraCharacteristics(pid))
                }.getOrNull()?.takeIf { it > 0f }
            }
        }.getOrDefault(emptyList())

        private fun equivalentFocalMm(ch: CameraCharacteristics): Float {
            val focal = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                ?: return 0f
            val physical = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return 0f
            val diagonal = sqrt(physical.width * physical.width + physical.height * physical.height)
            return if (diagonal > 0f) focal * 43.27f / diagonal else 0f
        }

        private fun toWbPreset(mode: Int): WbPreset? = when (mode) {
            CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT -> WbPreset.INCANDESCENT
            CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT -> WbPreset.FLUORESCENT
            CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT -> WbPreset.DAYLIGHT
            CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> WbPreset.CLOUDY_DAYLIGHT
            CameraMetadata.CONTROL_AWB_MODE_TWILIGHT -> WbPreset.TWILIGHT
            CameraMetadata.CONTROL_AWB_MODE_SHADE -> WbPreset.MOONLIGHT
            else -> null
        }
    }
}
