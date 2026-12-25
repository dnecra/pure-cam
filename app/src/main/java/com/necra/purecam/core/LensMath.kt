package com.necra.purecam.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Pure zoom & optical-lens math for building the lens switcher pill and formatting zoom badges.
 */
object LensMath {

    /**
     * Builds clean optical / quick-zoom stops for the active camera from its physical 35mm-eq
     * focal lengths (if exposed) and logical zoom ratio bounds.
     *
     * Always includes `1×`. Adds an ultra-wide stop when [minZoomRatio] is below `0.85×`,
     * any optical telephoto stops discovered from physical lenses, and a `2×` quick-crop stop
     * when the camera supports at least `2×` zoom.
     */
    fun buildLensStops(
        physicalFocalEquivalentsMm: List<Float>,
        minZoomRatio: Float,
        maxZoomRatio: Float
    ): List<LensStop> {
        val safeMin = minZoomRatio.coerceIn(0.25f, 1f)
        val safeMax = maxZoomRatio.coerceAtLeast(1f)
        val ratios = mutableListOf<Float>()

        if (safeMin < 0.85f) {
            ratios.add(roundToTenth(safeMin))
        }
        ratios.add(1f)

        val validFocals = physicalFocalEquivalentsMm.filter { it > 0f }
        if (validFocals.size > 1) {
            val mainEq = validFocals.minByOrNull { abs(it - 26f) } ?: 26f
            for (focal in validFocals) {
                val ratio = focal / mainEq
                if (ratio > 1.35f && ratio <= safeMax + 0.05f) {
                    ratios.add(ratio.coerceAtMost(safeMax))
                }
            }
        }

        if (safeMax >= 2f && ratios.none { abs(it - 2f) < 0.25f }) {
            ratios.add(2f)
        }

        // Deduplicate stops that are too close together (within 15% of each other).
        val deduped = mutableListOf<Float>()
        for (ratio in ratios.sorted()) {
            val clamped = ratio.coerceIn(safeMin, safeMax)
            if (deduped.none { abs(ln(it / clamped)) < 0.14f }) {
                deduped.add(clamped)
            }
        }

        return deduped.map { ratio ->
            val label = formatStopLabel(ratio)
            LensStop(
                id = "zoom_${(ratio * 100).roundToInt()}",
                label = label,
                zoomRatio = ratio
            )
        }
    }

    /** Compact label for the lens switcher pill (e.g. `.6×`, `1×`, `2×`). */
    fun formatStopLabel(ratio: Float): String {
        if (ratio <= 0f || ratio in 0.95f..1.05f) return "1×"
        val rounded = ratio.roundToInt()
        if (rounded >= 1 && abs(ratio - rounded) < 0.08f) return "${rounded}×"
        val tenths = (ratio * 10f).roundToInt()
        return if (tenths < 10) ".${tenths}×" else String.format(Locale.US, "%.1f×", tenths / 10f)
    }

    /** Crisp badge label while pinching (e.g. `0.6×`, `1.4×`, `2.0×`). */
    fun formatZoomBadge(ratio: Float): String {
        val clamped = ratio.coerceAtLeast(0.1f)
        val rounded = clamped.roundToInt()
        return if (rounded >= 1 && abs(clamped - rounded) < 0.04f) {
            "${rounded}×"
        } else {
            String.format(Locale.US, "%.1f×", clamped)
        }
    }

    /** Index of the stop closest to [zoomRatio] in perceptual (logarithmic) zoom space. */
    fun nearestStopIndex(stops: List<LensStop>, zoomRatio: Float): Int {
        if (stops.isEmpty()) return -1
        val safeZoom = zoomRatio.coerceAtLeast(0.1f)
        return stops.indices.minByOrNull { i ->
            abs(ln(stops[i].zoomRatio.coerceAtLeast(0.1f) / safeZoom))
        } ?: 0
    }

    private fun roundToTenth(value: Float): Float = (value * 10f).roundToInt() / 10f
}
