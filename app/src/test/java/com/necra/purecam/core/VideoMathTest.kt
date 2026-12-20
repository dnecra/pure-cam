package com.necra.purecam.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoMathTest {

    private val lens = TestProfiles.lens()

    @Test
    fun recordableSizes_keepLandscapeBuffersAtAnyAspectRatio() {
        val sizes = listOf(
            SizeI(1920, 1080),
            SizeI(1080, 1920),
            SizeI(4000, 3000),
            SizeI(3840, 2160),
            SizeI(1920, 1088),
            SizeI(8192, 4320)
        )

        assertEquals(
            listOf(SizeI(4000, 3000), SizeI(3840, 2160), SizeI(1920, 1088), SizeI(1920, 1080)),
            VideoMath.recordableSizes(sizes)
        )
    }

    @Test
    fun sizeFor_matchesQualityByWidthWithinTolerance() {
        val sizes = listOf(SizeI(3840, 2160), SizeI(1920, 1080), SizeI(1280, 720))

        assertEquals(SizeI(3840, 2160), VideoMath.sizeFor(VideoQuality.UHD_4K, sizes))
        assertEquals(SizeI(1920, 1080), VideoMath.sizeFor(VideoQuality.FHD_1080P, sizes))
        assertEquals(SizeI(1280, 720), VideoMath.sizeFor(VideoQuality.HD_720P, sizes))
        assertNull(VideoMath.sizeFor(VideoQuality.UHD_4K, listOf(SizeI(1920, 1080))))
    }

    @Test
    fun sizeFor_prefersNativeAspectWithinEachQualityTier() {
        val sizes = listOf(
            SizeI(3840, 2160), SizeI(3840, 2880),
            SizeI(1920, 1080), SizeI(1920, 1440),
            SizeI(1280, 720), SizeI(1280, 960)
        )

        assertEquals(SizeI(3840, 2880), VideoMath.sizeFor(VideoQuality.UHD_4K, sizes, 4f / 3f))
        assertEquals(SizeI(1920, 1440), VideoMath.sizeFor(VideoQuality.FHD_1080P, sizes, 4f / 3f))
        assertEquals(SizeI(1280, 960), VideoMath.sizeFor(VideoQuality.HD_720P, sizes, 4f / 3f))
    }

    @Test
    fun sizeFor_prefersCanonicalEncoderSizeOverASensorCrop() {
        // Pixel-style map: the 4:3 sensor's 16:9 crop is listed before the standard 4K buffer.
        val sizes = listOf(SizeI(4032, 3024), SizeI(4032, 2268), SizeI(3840, 2160), SizeI(1920, 1080))

        assertEquals(SizeI(3840, 2160), VideoMath.sizeFor(VideoQuality.UHD_4K, sizes))

        // When only the crop exists, it is still recordable.
        val cropOnly = listOf(SizeI(4032, 3024), SizeI(4032, 2268), SizeI(1920, 1080))
        assertEquals(SizeI(4032, 2268), VideoMath.sizeFor(VideoQuality.UHD_4K, cropOnly))
    }

    @Test
    fun availableQualities_andDefaultPreference() {
        val sizes = listOf(SizeI(1920, 1080), SizeI(1280, 720))

        assertEquals(
            listOf(VideoQuality.FHD_1080P, VideoQuality.HD_720P),
            VideoMath.availableQualities(sizes)
        )
        assertEquals(VideoQuality.FHD_1080P, VideoMath.defaultQuality(VideoMath.availableQualities(sizes)))
        assertEquals(
            VideoQuality.HD_720P,
            VideoMath.defaultQuality(listOf(VideoQuality.HD_720P, VideoQuality.UHD_4K))
        )
        assertNull(VideoMath.defaultQuality(emptyList()))
        assertEquals(
            listOf(VideoQuality.UHD_4K),
            VideoMath.availableQualities(listOf(SizeI(4000, 3000)))
        )
    }

    @Test
    fun supportedFps_prefersFixedRanges() {
        assertEquals(
            listOf(24, 30),
            VideoMath.supportedFps(listOf(15..15, 24..24, 30..30, 30..60))
        )
        // No 24/30/60 range: the device's own fixed rate is offered instead.
        assertEquals(listOf(25), VideoMath.supportedFps(listOf(25..25)))
        // Only bounded ranges: candidate rates inside them are still usable.
        assertEquals(listOf(24, 30), VideoMath.supportedFps(listOf(15..30)))
        assertEquals(listOf(VideoMath.DEFAULT_FPS), VideoMath.supportedFps(emptyList()))
    }

    @Test
    fun fpsFor_clampsToNearestAdvertisedRate() {
        assertEquals(30, VideoMath.fpsFor(30, listOf(24, 30, 60)))
        assertEquals(24, VideoMath.fpsFor(25, listOf(24, 30)))
        assertEquals(60, VideoMath.fpsFor(120, listOf(30, 60)))
        assertEquals(VideoMath.DEFAULT_FPS, VideoMath.fpsFor(30, emptyList()))
    }

    @Test
    fun aeRangeFor_neverInventsARange() {
        assertEquals(30..30, VideoMath.aeRangeFor(30, listOf(24..24, 30..30)))
        assertEquals(15..30, VideoMath.aeRangeFor(30, listOf(15..30, 60..60)))
        assertNull(VideoMath.aeRangeFor(30, listOf(24..24, 60..60)))
        assertNull(VideoMath.aeRangeFor(30, emptyList()))
    }

    @Test
    fun previewAeRange_runsAtTheFastestAdvertisedRate() {
        // The viewfinder should not drop to 30 fps when the lens can pin 60 fps.
        assertEquals(
            60..60,
            VideoMath.previewAeRange(listOf(15..15, 15..30, 30..30, 60..60))
        )
        // A fixed 60 fps range wins over a variable range that can also reach it.
        assertEquals(
            60..60,
            VideoMath.previewAeRange(listOf(15..30, 30..30, 30..60, 60..60))
        )
        // Without a 60 fps range, the fastest advertised rate is still preferred.
        assertEquals(15..30, VideoMath.previewAeRange(listOf(15..15, 15..30)))
        // If nothing can sustain 30 fps, keep the most exposure headroom available.
        assertEquals(15..15, VideoMath.previewAeRange(listOf(15..15, 24..24)))
        assertEquals(60..60, VideoMath.previewAeRange(listOf(24..24, 60..60)))
        assertNull(VideoMath.previewAeRange(emptyList()))
    }

    @Test
    fun stillAeRange_usesTheSlowestFloorForTheLongestExposure() {
        // The still is a single frame, so it can use the 15 fps floor without stuttering.
        assertEquals(
            15..30,
            VideoMath.stillAeRange(listOf(15..15, 15..30, 30..30, 60..60))
        )
        assertEquals(10..15, VideoMath.stillAeRange(listOf(10..15, 15..30, 60..60)))
        // A night range is capped at 1/10 s so the shot does not become a multi-second exposure.
        assertEquals(10..30, VideoMath.stillAeRange(listOf(1..30, 10..30, 30..30)))
        assertEquals(30..30, VideoMath.stillAeRange(listOf(30..30, 60..60)))
        assertNull(VideoMath.stillAeRange(emptyList()))
    }

    @Test
    fun frameDuration_isOneOverFps() {
        assertEquals(33_333_333L, VideoMath.frameDurationNs(30))
        assertEquals(41_666_666L, VideoMath.frameDurationNs(24))
        assertEquals(16_666_666L, VideoMath.frameDurationNs(60))
        assertEquals(1_000_000_000L, VideoMath.frameDurationNs(1))
    }

    @Test
    fun clampExposure_shortensShutterAndRaisesIsoToKeepBrightness() {
        val within = ExposureValues(400, 8_000_000L)
        assertEquals(within, VideoMath.clampExposure(within, 30, lens))
        assertFalse(VideoMath.isExposureClamped(within, 30))

        val long = ExposureValues(100, 100_000_000L)
        val clamped = VideoMath.clampExposure(long, 30, lens)

        assertEquals(33_333_333L, clamped.shutterNs)
        assertEquals(300, clamped.iso)
        assertTrue(VideoMath.isExposureClamped(long, 30))
    }

    @Test
    fun clampExposure_respectsTheLensIsoRange() {
        val tiny = TestProfiles.lens(isoRange = RangeI(50, 200))

        val clamped = VideoMath.clampExposure(ExposureValues(150, 100_000_000L), 30, tiny)

        assertEquals(200, clamped.iso)
    }

    @Test
    fun bitRate_scalesWithPixelsAndFps() {
        val hd = VideoMath.bitRate(SizeI(1280, 720), 30)
        val uhd = VideoMath.bitRate(SizeI(3840, 2160), 30)
        val uhd60 = VideoMath.bitRate(SizeI(3840, 2160), 60)

        assertTrue(uhd > hd)
        assertTrue(uhd60 > uhd)
        assertEquals(2_000_000, VideoMath.bitRate(SizeI(16, 16), 1))
    }

    @Test
    fun rebaseTimestamp_startsAtZeroAndKeepsSpacing() {
        val first = 123_993_700_000_000L
        assertEquals(0L, VideoMath.rebaseTimestamp(first, first))
        assertEquals(33_333_333L, VideoMath.rebaseTimestamp(first + 33_333_333L, first))
        // A frame older than the first one clamps to zero instead of going negative.
        assertEquals(0L, VideoMath.rebaseTimestamp(first - 5_000_000L, first))
    }

    @Test
    fun monotonicTimestamp_isStrictlyIncreasing() {
        assertEquals(1_000L, VideoMath.monotonicTimestamp(1_000L, -1L))
        assertEquals(2_000L, VideoMath.monotonicTimestamp(2_000L, 1_000L))
        // Repeated or backwards timestamps advance by one microsecond instead of colliding.
        assertEquals(3_000L, VideoMath.monotonicTimestamp(2_000L, 2_000L))
        assertEquals(3_000L, VideoMath.monotonicTimestamp(1_500L, 2_000L))
    }

    @Test
    fun mirrorAxis_dependsOnTheContainerRotation() {
        // 0/180: display axes match the stored frame, so the stored X axis is flipped.
        assertTrue(VideoMath.mirrorFlipsX(0))
        assertTrue(VideoMath.mirrorFlipsX(180))
        assertFalse(VideoMath.mirrorFlipsY(0))
        assertFalse(VideoMath.mirrorFlipsY(180))

        // 90/270: the player rotates the frame, so a display left/right mirror is a stored Y flip.
        assertFalse(VideoMath.mirrorFlipsX(90))
        assertFalse(VideoMath.mirrorFlipsX(270))
        assertTrue(VideoMath.mirrorFlipsY(90))
        assertTrue(VideoMath.mirrorFlipsY(270))

        // Degrees are normalised before choosing the axis.
        assertFalse(VideoMath.mirrorFlipsX(450))
        assertFalse(VideoMath.mirrorFlipsX(-90))
        assertTrue(VideoMath.mirrorFlipsY(-90))
    }

    @Test
    fun formatting_isStable() {
        assertEquals("0:00", VideoMath.formatDuration(0))
        assertEquals("0:07", VideoMath.formatDuration(7_999))
        assertEquals("12:34", VideoMath.formatDuration(((12 * 60) + 34) * 1_000L))
        assertEquals("5.0 Mbps", VideoMath.formatBitRate(5_000_000))
    }
}
