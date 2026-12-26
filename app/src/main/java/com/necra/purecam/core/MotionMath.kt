package com.necra.purecam.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Ultra-strict, camera-shake-compensated frame-difference motion detector for Auto Live Photos.
 *
 * Cancels global handheld pan/tilt via 2D block-shift alignment (`±MAX_CAMERA_SHIFT`) and normalizes
 * frame brightness so sensor noise, AE shifts, handheld sway, and mild/moderate motion are all
 * ignored. Only extreme, unmistakable subject movement triggers a Live Photo.
 */
object MotionMath {

    /** Global 2D shift radius (in coarse grid blocks) tested to cancel handheld camera pan/tilt. */
    const val MAX_CAMERA_SHIFT = 2

    /** Strong per-block normalized luma delta (0..255) required to mark a block as violently moved. */
    const val PIXEL_DELTA_THRESHOLD = 48

    /** Minimum fraction of aligned blocks that must change strongly per active interval. */
    const val MIN_CHANGED_PIXEL_FRACTION = 0.28f

    /** Minimum aligned average absolute luma delta required per active interval. */
    const val MIN_MEAN_ABS_DIFF = 22.0f

    /** Single-interval explosive burst thresholds for massive sudden action. */
    const val EXTREME_BURST_CHANGED_FRACTION = 0.45f
    const val EXTREME_BURST_MEAN_ABS_DIFF = 34.0f

    data class MotionScore(
        val maxChangedFraction: Float,
        val maxMeanAbsDiff: Float,
        val activeIntervals: Int
    ) {
        /**
         * Triggers ONLY on sustained extreme motion across >= 2 consecutive intervals, or a
         * massive single-interval burst changing nearly half the frame after camera-shift removal.
         */
        val hasSignificantMotion: Boolean
            get() {
                val isSustainedExtreme = activeIntervals >= 2 &&
                    maxChangedFraction >= MIN_CHANGED_PIXEL_FRACTION &&
                    maxMeanAbsDiff >= MIN_MEAN_ABS_DIFF
                val isExplosiveBurst = maxChangedFraction >= EXTREME_BURST_CHANGED_FRACTION &&
                    maxMeanAbsDiff >= EXTREME_BURST_MEAN_ABS_DIFF
                return isSustainedExtreme || isExplosiveBurst
            }
    }

    /**
     * Evaluates motion across [lumaFrames], each a row-major [width]×[height] grayscale array.
     */
    fun analyze(
        lumaFrames: List<IntArray>,
        width: Int,
        height: Int
    ): MotionScore {
        if (lumaFrames.size < 2 || width <= 0 || height <= 0) return MotionScore(0f, 0f, 0)
        val expectedSize = width * height
        if (lumaFrames.any { it.size != expectedSize }) return MotionScore(0f, 0f, 0)

        val normalized = lumaFrames.map { zeroMean(it) }
        val shiftRadius = MAX_CAMERA_SHIFT
            .coerceAtMost((width - 2) / 2)
            .coerceAtMost((height - 2) / 2)
            .coerceAtLeast(0)

        var peakFraction = 0f
        var peakMeanDiff = 0f
        var activeIntervals = 0

        for (i in 0 until normalized.lastIndex) {
            val (fraction, meanDiff) = bestAlignedDiff(
                a = normalized[i],
                b = normalized[i + 1],
                width = width,
                height = height,
                shiftRadius = shiftRadius
            )
            if (fraction > peakFraction) peakFraction = fraction
            if (meanDiff > peakMeanDiff) peakMeanDiff = meanDiff
            if (fraction >= MIN_CHANGED_PIXEL_FRACTION && meanDiff >= MIN_MEAN_ABS_DIFF) {
                activeIntervals++
            }
        }

        return MotionScore(peakFraction, peakMeanDiff, activeIntervals)
    }

    /**
     * Finds the 2D shift `(dx, dy)` within `[-shiftRadius, +shiftRadius]` that minimizes global
     * difference between [a] and [b], stripping out handheld pan/tilt before measuring true subject
     * motion.
     */
    private fun bestAlignedDiff(
        a: FloatArray,
        b: FloatArray,
        width: Int,
        height: Int,
        shiftRadius: Int
    ): Pair<Float, Float> {
        var bestMeanDiff = Float.MAX_VALUE
        var bestFraction = 0f

        for (dy in -shiftRadius..shiftRadius) {
            val yStart = max(0, -dy)
            val yEnd = min(height, height - dy)
            for (dx in -shiftRadius..shiftRadius) {
                val xStart = max(0, -dx)
                val xEnd = min(width, width - dx)
                var changed = 0
                var sumAbs = 0f
                var count = 0
                for (y in yStart until yEnd) {
                    val rowA = y * width
                    val rowB = (y + dy) * width
                    for (x in xStart until xEnd) {
                        val d = abs(a[rowA + x] - b[rowB + x + dx])
                        sumAbs += d
                        if (d >= PIXEL_DELTA_THRESHOLD) changed++
                        count++
                    }
                }
                if (count == 0) continue
                val meanDiff = sumAbs / count
                if (meanDiff < bestMeanDiff) {
                    bestMeanDiff = meanDiff
                    bestFraction = changed.toFloat() / count
                }
            }
        }

        return if (bestMeanDiff == Float.MAX_VALUE) 0f to 0f else bestFraction to bestMeanDiff
    }

    private fun zeroMean(frame: IntArray): FloatArray {
        var sum = 0L
        for (v in frame) sum += v
        val mean = sum.toFloat() / frame.size
        return FloatArray(frame.size) { i -> frame[i] - mean }
    }
}
