package com.necra.purecam.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LensMathTest {

    @Test
    fun buildLensStopsIncludesUltrawideMainAndTele() {
        val stops = LensMath.buildLensStops(
            physicalFocalEquivalentsMm = listOf(15.6f, 26f, 130f),
            minZoomRatio = 0.6f,
            maxZoomRatio = 8f
        )
        assertEquals(listOf(".6×", "1×", "2×", "5×"), stops.map { it.label })
    }

    @Test
    fun buildLensStopsHandlesSingleLensWithDigitalZoom() {
        val stops = LensMath.buildLensStops(
            physicalFocalEquivalentsMm = emptyList(),
            minZoomRatio = 1f,
            maxZoomRatio = 5f
        )
        assertEquals(listOf("1×", "2×"), stops.map { it.label })
    }

    @Test
    fun buildLensStopsHandlesFixedZoomFrontCamera() {
        val stops = LensMath.buildLensStops(
            physicalFocalEquivalentsMm = emptyList(),
            minZoomRatio = 1f,
            maxZoomRatio = 1f
        )
        assertEquals(1, stops.size)
        assertEquals("1×", stops.first().label)
    }

    @Test
    fun nearestStopIndexUsesPerceptualLogDistance() {
        val stops = LensMath.buildLensStops(
            physicalFocalEquivalentsMm = listOf(15.6f, 26f),
            minZoomRatio = 0.6f,
            maxZoomRatio = 5f
        )
        assertEquals(0, LensMath.nearestStopIndex(stops, 0.65f))
        assertEquals(1, LensMath.nearestStopIndex(stops, 1.0f))
        assertEquals(1, LensMath.nearestStopIndex(stops, 1.3f))
        assertEquals(2, LensMath.nearestStopIndex(stops, 2.2f))
    }

    @Test
    fun formatZoomBadgeFormatsIntegersAndDecimalsCleanly() {
        assertEquals("0.6×", LensMath.formatZoomBadge(0.6f))
        assertEquals("1×", LensMath.formatZoomBadge(1.01f))
        assertEquals("1.4×", LensMath.formatZoomBadge(1.42f))
        assertEquals("2×", LensMath.formatZoomBadge(2.0f))
        assertTrue(LensMath.formatStopLabel(0.5f) == ".5×")
    }
}
