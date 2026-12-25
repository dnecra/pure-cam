package com.necra.purecam.core

import kotlin.math.abs

/**
 * Tight, illumination-invariant frame-difference motion detector for Auto Live Photos.
 *
 * Designed to ignore handheld micro-sway, sensor noise, and auto-exposure shifts while
 * reliably catching deliberate subject/object movement (people waving, walking, pets, action).
 */
object MotionMath {

    /** Strong per-pixel normalized luma delta (0..255) needed to count a block as moved. */
    const val PIXEL_DELTA_THRESHOLD = 28

    /** Minimum fraction of blocks that must visibly move to qualify as significant motion. */
    const val MIN_CHANGED_PIXEL_FRACTION = 0.16f

    /** Minimum average normalized luma delta across the frame alongside changed fraction. */
    const val MIN_MEAN_ABS_DIFF = 10.5f

    /** Single-interval burst threshold for fast, dramatic motion across one interval. */
    const val BURST_CHANGED_PIXEL_FRACTION = 0.28f

    data class MotionScore(
        val maxChangedFraction: Float,
        val maxMeanAbsDiff: Float,
        val activeIntervals: Int
    ) {
        /**
         * Requires either sustained movement across at least 2 intervals (eliminates single
         * shutter-press hand bumps) OR a dramatic high-motion burst in one interval.
         */
        val hasSignificantMotion: Boolean
            get() {
                val meetsBase = maxChangedFraction >= MIN_CHANGED_PIXEL_FRACTION &&
                    maxMeanAbsDiff >= MIN_MEAN_ABS_DIFF
                val isSustained = meetsBase && activeIntervals >= 2
                val isStrongBurst = maxChangedFraction >= BURST_CHANGED_PIXEL_FRACTION &&
                    maxMeanAbsDiff >= MIN_MEAN_ABS_DIFF
                return isSustained || isStrongBurst
            }
    }

    /**
     * Evaluates motion across [lumaFrames] (each an equal-length 0..255 grayscale array).
     */
    fun analyze(lumaFrames: List<IntArray>): MotionScore {
        if (lumaFrames.size < 2) return MotionScore(0f, 0f, 0)
        val size = lumaFrames[0].size
        if (size == 0 || lumaFrames.any { it.size != size }) return MotionScore(0f, 0f, 0)

        val normalized = lumaFrames.map { frame -> zeroMean(frame) }
        var peakFraction = 0f
        var peakMeanDiff = 0f
        var activeIntervals = 0

        fun compare(a: FloatArray, b: FloatArray): Boolean {
            var changed = 0
            var sumAbs = 0f
            for (i in a.indices) {
                val d = abs(a[i] - b[i])
                sumAbs += d
                if (d >= PIXEL_DELTA_THRESHOLD) changed++
            }
            val fraction = changed.toFloat() / a.size
            val meanDiff = sumAbs / a.size
            if (fraction > peakFraction) peakFraction = fraction
            if (meanDiff > peakMeanDiff) peakMeanDiff = meanDiff
            return fraction >= MIN_CHANGED_PIXEL_FRACTION && meanDiff >= MIN_MEAN_ABS_DIFF
        }

        for (i in 0 until normalized.lastIndex) {
            if (compare(normalized[i], normalized[i + 1])) {
                activeIntervals++
            }
        }
        // Also compare first-to-last to measure total net displacement (catches steady slow
        // motion across the clip via the burst threshold without double-counting a single bump).
        if (normalized.size > 2) {
            compare(normalized.first(), normalized.last())
        }

        return MotionScore(peakFraction, peakMeanDiff, activeIntervals)
    }

    private fun zeroMean(frame: IntArray): FloatArray {
        var sum = 0L
        for (v in frame) sum += v
        val mean = sum.toFloat() / frame.size
        return FloatArray(frame.size) { i -> frame[i] - mean }
    }
}
