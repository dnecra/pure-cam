package com.necra.purecam.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayTransformMathTest {

    @Test
    fun rotation90MapsEncodedCornersToUprightDisplayCorners() {
        // Rotating a landscape frame 90 deg CW sends encoded bottom-left (0, 1) to display top-left (0, 0).
        val (dx, dy) = OverlayTransformMath.bufferToDisplayUv(0f, 1f, 90)
        assertEquals(0f, dx, 0.0001f)
        assertEquals(0f, dy, 0.0001f)

        // Encoded top-left (0, 0) moves to display top-right (1, 0).
        val (dx2, dy2) = OverlayTransformMath.bufferToDisplayUv(0f, 0f, 90)
        assertEquals(1f, dx2, 0.0001f)
        assertEquals(0f, dy2, 0.0001f)
    }

    @Test
    fun rotation270MapsEncodedCornersToUprightDisplayCorners() {
        // Rotating 270 deg CW (90 CCW) sends encoded top-right (1, 0) to display top-left (0, 0).
        val (dx, dy) = OverlayTransformMath.bufferToDisplayUv(1f, 0f, 270)
        assertEquals(0f, dx, 0.0001f)
        assertEquals(0f, dy, 0.0001f)

        // Encoded top-left (0, 0) moves to display bottom-left (0, 1).
        val (dx2, dy2) = OverlayTransformMath.bufferToDisplayUv(0f, 0f, 270)
        assertEquals(0f, dx2, 0.0001f)
        assertEquals(1f, dy2, 0.0001f)
    }

    @Test
    fun displaySizeSwapsOnQuarterTurnsOnly() {
        assertEquals(720 to 1280, OverlayTransformMath.displaySizeForRotation(1280, 720, 90))
        assertEquals(720 to 1280, OverlayTransformMath.displaySizeForRotation(1280, 720, 270))
        assertEquals(1280 to 720, OverlayTransformMath.displaySizeForRotation(1280, 720, 0))
        assertEquals(1280 to 720, OverlayTransformMath.displaySizeForRotation(1280, 720, 180))
    }

    @Test
    fun exifOrientationAxisSwapMatchesSpecification() {
        assertFalse(OverlayTransformMath.swapsAxes(JpegExif.NORMAL))
        assertFalse(OverlayTransformMath.swapsAxes(JpegExif.FLIP_HORIZONTAL))
        assertFalse(OverlayTransformMath.swapsAxes(JpegExif.ROTATE_180))
        assertFalse(OverlayTransformMath.swapsAxes(JpegExif.FLIP_VERTICAL))
        assertTrue(OverlayTransformMath.swapsAxes(JpegExif.TRANSPOSE))
        assertTrue(OverlayTransformMath.swapsAxes(JpegExif.ROTATE_90))
        assertTrue(OverlayTransformMath.swapsAxes(JpegExif.TRANSVERSE))
        assertTrue(OverlayTransformMath.swapsAxes(JpegExif.ROTATE_270))
    }

    @Test
    fun displayToRawBitmapInvertsRotate90AndTranspose() {
        // Raw 4000x3000 with ROTATE_90 -> display is 3000x4000.
        // Display top-left (0, 0) must sit at raw bottom-left (0, 3000).
        val (rx, ry) = OverlayTransformMath.displayToRawBitmap(0f, 0f, 4000f, 3000f, JpegExif.ROTATE_90)
        assertEquals(0f, rx, 0.001f)
        assertEquals(3000f, ry, 0.001f)

        // Mirrored front selfie (TRANSPOSE = horizontal flip of ROTATE_90):
        // Display top-left (0, 0) maps to raw (0, 0), display top-right (3000, 0) maps to raw (0, 3000).
        val (tx, ty) = OverlayTransformMath.displayToRawBitmap(3000f, 0f, 4000f, 3000f, JpegExif.TRANSPOSE)
        assertEquals(0f, tx, 0.001f)
        assertEquals(3000f, ty, 0.001f)
    }
}
