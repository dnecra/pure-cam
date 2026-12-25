package com.necra.purecam.camera

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.util.Range
import android.util.Rational
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import com.necra.purecam.core.WbMath
import com.necra.purecam.core.WbPreset
import com.necra.purecam.core.WhiteBalanceMode
import kotlin.math.roundToInt

/**
 * Applies Pure Cam's zero-processing Camera2 overrides and distinct RGGB white-balance looks.
 *
 * Uses `CONTROL_AWB_MODE_OFF` + `COLOR_CORRECTION_MODE_TRANSFORM_MATRIX` + calibrated
 * `RggbChannelVector` gains (anchored to the camera's live Auto baseline) whenever
 * `MANUAL_POST_PROCESSING` is supported, so every WB preset produces an unmistakable color
 * shift in live preview, still photos, and videos — while never touching CameraX AE/flash keys.
 */
@OptIn(ExperimentalCamera2Interop::class)
object PureCaptureConfig {

    private val IDENTITY_COLOR_TRANSFORM: ColorSpaceTransform =
        WbMath.IDENTITY_TRANSFORM.toColorSpaceTransform()

    fun <T> applyToExtender(
        extender: Camera2Interop.Extender<T>,
        caps: CameraCapabilities?,
        wb: WhiteBalanceMode,
        autoBaselineGains: FloatArray?,
        autoTransform: ColorSpaceTransform?,
        aeFpsRange: IntRange? = null
    ) {
        extender.setCaptureRequestOption(
            CaptureRequest.CONTROL_EFFECT_MODE,
            CameraMetadata.CONTROL_EFFECT_MODE_OFF
        )
        if (caps == null || caps.noiseReductionOff) {
            extender.setCaptureRequestOption(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CameraMetadata.NOISE_REDUCTION_MODE_OFF
            )
        }
        if (caps == null || caps.edgeOff) {
            extender.setCaptureRequestOption(
                CaptureRequest.EDGE_MODE,
                CameraMetadata.EDGE_MODE_OFF
            )
        }
        if (caps == null || caps.hotPixelOff) {
            extender.setCaptureRequestOption(
                CaptureRequest.HOT_PIXEL_MODE,
                CameraMetadata.HOT_PIXEL_MODE_OFF
            )
        }
        if (caps == null || caps.aberrationOff) {
            extender.setCaptureRequestOption(
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF
            )
        }
        if (caps == null || caps.distortionOff) {
            extender.setCaptureRequestOption(
                CaptureRequest.DISTORTION_CORRECTION_MODE,
                CameraMetadata.DISTORTION_CORRECTION_MODE_OFF
            )
        }
        if (caps == null || caps.videoStabilizationOff) {
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
        }
        if (caps?.tonemapPresetCurve == true) {
            extender.setCaptureRequestOption(
                CaptureRequest.TONEMAP_MODE,
                CameraMetadata.TONEMAP_MODE_PRESET_CURVE
            )
            extender.setCaptureRequestOption(
                CaptureRequest.TONEMAP_PRESET_CURVE,
                CameraMetadata.TONEMAP_PRESET_CURVE_SRGB
            )
        } else {
            extender.setCaptureRequestOption(
                CaptureRequest.TONEMAP_MODE,
                CameraMetadata.TONEMAP_MODE_FAST
            )
        }

        applyWhiteBalanceToExtender(extender, caps, wb, autoBaselineGains, autoTransform)

        aeFpsRange?.let { range ->
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(range.first, range.last)
            )
        }
    }

    fun buildRuntimeOptions(
        caps: CameraCapabilities,
        wb: WhiteBalanceMode,
        autoBaselineGains: FloatArray?,
        autoTransform: ColorSpaceTransform?,
        aeFpsRange: IntRange? = null
    ): CaptureRequestOptions {
        val builder = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(
                CaptureRequest.CONTROL_EFFECT_MODE,
                CameraMetadata.CONTROL_EFFECT_MODE_OFF
            )

        if (caps.noiseReductionOff) {
            builder.setCaptureRequestOption(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CameraMetadata.NOISE_REDUCTION_MODE_OFF
            )
        }
        if (caps.edgeOff) {
            builder.setCaptureRequestOption(
                CaptureRequest.EDGE_MODE,
                CameraMetadata.EDGE_MODE_OFF
            )
        }
        if (caps.hotPixelOff) {
            builder.setCaptureRequestOption(
                CaptureRequest.HOT_PIXEL_MODE,
                CameraMetadata.HOT_PIXEL_MODE_OFF
            )
        }
        if (caps.aberrationOff) {
            builder.setCaptureRequestOption(
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF
            )
        }
        if (caps.distortionOff) {
            builder.setCaptureRequestOption(
                CaptureRequest.DISTORTION_CORRECTION_MODE,
                CameraMetadata.DISTORTION_CORRECTION_MODE_OFF
            )
        }
        if (caps.videoStabilizationOff) {
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
        }
        if (caps.tonemapPresetCurve) {
            builder.setCaptureRequestOption(
                CaptureRequest.TONEMAP_MODE,
                CameraMetadata.TONEMAP_MODE_PRESET_CURVE
            )
            builder.setCaptureRequestOption(
                CaptureRequest.TONEMAP_PRESET_CURVE,
                CameraMetadata.TONEMAP_PRESET_CURVE_SRGB
            )
        } else {
            builder.setCaptureRequestOption(
                CaptureRequest.TONEMAP_MODE,
                CameraMetadata.TONEMAP_MODE_FAST
            )
        }

        when (wb) {
            WhiteBalanceMode.Auto -> {
                builder.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AWB_MODE,
                    CameraMetadata.CONTROL_AWB_MODE_AUTO
                )
                builder.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_MODE,
                    CameraMetadata.COLOR_CORRECTION_MODE_FAST
                )
            }
            is WhiteBalanceMode.Preset -> {
                if (caps.supportsManualPostProcessing) {
                    val gains = WbMath.computeRggbGains(wb.preset, autoBaselineGains)
                    builder.setCaptureRequestOption(
                        CaptureRequest.CONTROL_AWB_MODE,
                        CameraMetadata.CONTROL_AWB_MODE_OFF
                    )
                    builder.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_MODE,
                        CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
                    )
                    builder.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_GAINS,
                        RggbChannelVector(gains[0], gains[1], gains[2], gains[3])
                    )
                    builder.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_TRANSFORM,
                        autoTransform ?: IDENTITY_COLOR_TRANSFORM
                    )
                } else {
                    builder.setCaptureRequestOption(
                        CaptureRequest.CONTROL_AWB_MODE,
                        toCamera2AwbMode(wb.preset)
                    )
                    builder.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_MODE,
                        CameraMetadata.COLOR_CORRECTION_MODE_FAST
                    )
                }
            }
        }

        aeFpsRange?.let { range ->
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(range.first, range.last)
            )
        }

        return builder.build()
    }

    private fun <T> applyWhiteBalanceToExtender(
        extender: Camera2Interop.Extender<T>,
        caps: CameraCapabilities?,
        wb: WhiteBalanceMode,
        autoBaselineGains: FloatArray?,
        autoTransform: ColorSpaceTransform?
    ) {
        when (wb) {
            WhiteBalanceMode.Auto -> {
                extender.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AWB_MODE,
                    CameraMetadata.CONTROL_AWB_MODE_AUTO
                )
                extender.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_MODE,
                    CameraMetadata.COLOR_CORRECTION_MODE_FAST
                )
            }
            is WhiteBalanceMode.Preset -> {
                if (caps?.supportsManualPostProcessing == true) {
                    val gains = WbMath.computeRggbGains(wb.preset, autoBaselineGains)
                    extender.setCaptureRequestOption(
                        CaptureRequest.CONTROL_AWB_MODE,
                        CameraMetadata.CONTROL_AWB_MODE_OFF
                    )
                    extender.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_MODE,
                        CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
                    )
                    extender.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_GAINS,
                        RggbChannelVector(gains[0], gains[1], gains[2], gains[3])
                    )
                    extender.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_TRANSFORM,
                        autoTransform ?: IDENTITY_COLOR_TRANSFORM
                    )
                } else {
                    extender.setCaptureRequestOption(
                        CaptureRequest.CONTROL_AWB_MODE,
                        toCamera2AwbMode(wb.preset)
                    )
                    extender.setCaptureRequestOption(
                        CaptureRequest.COLOR_CORRECTION_MODE,
                        CameraMetadata.COLOR_CORRECTION_MODE_FAST
                    )
                }
            }
        }
    }

    fun toCamera2AwbMode(preset: WbPreset): Int = when (preset) {
        WbPreset.INCANDESCENT -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
        WbPreset.FLUORESCENT -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
        WbPreset.DAYLIGHT -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
        WbPreset.CLOUDY_DAYLIGHT -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
        WbPreset.TWILIGHT -> CameraMetadata.CONTROL_AWB_MODE_TWILIGHT
        WbPreset.MOONLIGHT -> CameraMetadata.CONTROL_AWB_MODE_SHADE
    }

    private fun FloatArray.toColorSpaceTransform(): ColorSpaceTransform {
        val elements = Array(9) { i ->
            val v = if (i < size) this[i] else 0f
            Rational((v * 10000f).roundToInt(), 10000)
        }
        return ColorSpaceTransform(elements)
    }
}
