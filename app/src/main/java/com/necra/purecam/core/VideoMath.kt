package com.necra.purecam.core

import java.util.Locale
import kotlin.math.abs

/**
 * Pure helpers for video frame-rate selection, quality defaults, and duration formatting.
 */
object VideoMath {

    val CANDIDATE_FPS = listOf(24, 30, 60)
    const val DEFAULT_FPS = 60

    /** Prefer 1080p, then 720p, then 4K. */
    fun defaultQuality(available: List<VideoQualityOption>): VideoQualityOption? =
        listOf(
            VideoQualityOption.FHD_1080P,
            VideoQualityOption.HD_720P,
            VideoQualityOption.UHD_4K
        ).firstOrNull { it in available } ?: available.firstOrNull()

    /**
     * Frame rates advertised by the sensor's AE ranges. Fixed ranges win because they can be
     * pinned cleanly; bounded ranges still expose matching candidate rates.
     */
    fun supportedFps(ranges: List<IntRange>): List<Int> {
        if (ranges.isEmpty()) return listOf(30)
        val exact = ranges.filter { it.first == it.last }.map { it.first }.toSet()
        val candidateExact = CANDIDATE_FPS.filter { it in exact }
        if (candidateExact.isNotEmpty()) return candidateExact
        val exactOptions = exact.filter { it in 5..240 }.sorted()
        if (exactOptions.isNotEmpty()) return exactOptions
        val containing = CANDIDATE_FPS.filter { fps -> ranges.any { fps in it } }
        if (containing.isNotEmpty()) return containing
        return listOf(ranges.maxOf { it.last }.coerceIn(5, 240))
    }

    /** Picks the advertised AE range closest to [fps], preferring a fixed range `[fps..fps]`. */
    fun aeRangeFor(fps: Int, ranges: List<IntRange>): IntRange? {
        if (ranges.isEmpty()) return null
        ranges.firstOrNull { it.first == fps && it.last == fps }?.let { return it }
        return ranges.filter { fps in it }.minByOrNull { it.last - it.first }
    }

    /**
     * Fastest advertised AE range for silky-smooth 60 fps viewfinder preview where supported.
     */
    fun previewAeRange(ranges: List<IntRange>): IntRange? {
        if (ranges.isEmpty()) return null
        val maxFps = ranges.maxOf { it.last }.coerceAtMost(60)
        if (maxFps < 30) {
            return ranges.minWithOrNull(compareBy({ it.first }, { -it.last }))
        }
        return ranges.firstOrNull { it.first == maxFps && it.last == maxFps }
            ?: ranges.filter { it.last == maxFps }.minByOrNull { it.first }
    }

    fun fpsFor(requested: Int, supported: List<Int>): Int {
        if (supported.isEmpty()) return 30
        if (requested in supported) return requested
        return supported.minByOrNull { abs(it - requested) } ?: supported.first()
    }

    /** Formats elapsed milliseconds as `"0:07"` or `"12:34"`. */
    fun formatDuration(elapsedMs: Long): String {
        val seconds = (elapsedMs / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%d:%02d", seconds / 60L, seconds % 60L)
    }
}
