package com.necra.purecam.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoMathTest {

    @Test
    fun defaultQualityPrefers1080pThen720pThen4k() {
        assertEquals(
            VideoQualityOption.FHD_1080P,
            VideoMath.defaultQuality(listOf(VideoQualityOption.UHD_4K, VideoQualityOption.FHD_1080P, VideoQualityOption.HD_720P))
        )
        assertEquals(
            VideoQualityOption.HD_720P,
            VideoMath.defaultQuality(listOf(VideoQualityOption.UHD_4K, VideoQualityOption.HD_720P))
        )
        assertEquals(
            VideoQualityOption.UHD_4K,
            VideoMath.defaultQuality(listOf(VideoQualityOption.UHD_4K))
        )
        assertNull(VideoMath.defaultQuality(emptyList()))
    }

    @Test
    fun supportedFpsExtractsExactCandidateRates() {
        val ranges = listOf(15..30, 24..24, 30..30, 60..60)
        assertEquals(listOf(24, 30, 60), VideoMath.supportedFps(ranges))
    }

    @Test
    fun previewAeRangePrefers60FpsFixedRange() {
        val ranges = listOf(15..30, 30..30, 15..60, 60..60)
        assertEquals(60..60, VideoMath.previewAeRange(ranges))
    }

    @Test
    fun aeRangeForPrefersFixedMatch() {
        val ranges = listOf(15..60, 30..30, 60..60)
        assertEquals(30..30, VideoMath.aeRangeFor(30, ranges))
        assertEquals(60..60, VideoMath.aeRangeFor(60, ranges))
    }

    @Test
    fun formatDurationFormatsMinutesAndPaddedSeconds() {
        assertEquals("0:00", VideoMath.formatDuration(0L))
        assertEquals("0:07", VideoMath.formatDuration(7_400L))
        assertEquals("1:05", VideoMath.formatDuration(65_000L))
        assertEquals("12:34", VideoMath.formatDuration((12 * 60 + 34) * 1_000L))
    }
}
