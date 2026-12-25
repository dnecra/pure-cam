package com.necra.purecam.core

/**
 * Computes Camera2 RGGB color-correction gains for each [WbPreset] anchored to the sensor's
 * live Auto AWB baseline so presets shift color dramatically without introducing green casts.
 */
object WbMath {

    /** Safe D65 fallback sensor gains (R, Ge, Go, B) before the first Auto frame is sampled. */
    private val DEFAULT_BASELINE = floatArrayOf(1.80f, 1.00f, 1.00f, 1.55f)

    /** Identity 3x3 sensor->sRGB transform used if the camera has not yet reported one. */
    val IDENTITY_TRANSFORM = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    /**
     * Returns `[red, greenEven, greenOdd, blue]` gains clamped to safe hardware bounds.
     *
     * Normalizes [autoBaselineRggb] so the average green channel is `1.0`, preserving the
     * camera sensor's native R/B Bayer sensitivity ratio before applying [preset]'s deliberate
     * cool/warm shift.
     */
    fun computeRggbGains(preset: WbPreset, autoBaselineRggb: FloatArray?): FloatArray {
        val base = if (autoBaselineRggb != null && autoBaselineRggb.size == 4 &&
            autoBaselineRggb.all { it.isFinite() && it > 0.1f }
        ) {
            val gAvg = ((autoBaselineRggb[1] + autoBaselineRggb[2]) * 0.5f).coerceAtLeast(0.1f)
            floatArrayOf(
                (autoBaselineRggb[0] / gAvg).coerceIn(1.0f, 3.2f),
                1.0f,
                1.0f,
                (autoBaselineRggb[3] / gAvg).coerceIn(1.0f, 3.2f)
            )
        } else {
            DEFAULT_BASELINE
        }

        val r = (base[0] * preset.redScale).coerceIn(0.6f, 4.5f)
        val g = (base[1] * preset.greenScale).coerceIn(0.75f, 1.35f)
        val b = (base[3] * preset.blueScale).coerceIn(0.55f, 4.5f)
        return floatArrayOf(r, g, g, b)
    }
}
