package com.necra.purecam.core

/**
 * Coordinate transforms aligning procedural overlays in display-upright space between
 * EXIF-oriented JPEGs and track-rotated MP4 video streams.
 */
object OverlayTransformMath {

    /**
     * Maps normalized encoded-buffer UV `(bx, by)` where `(0, 0)` is top-left and `(1, 1)` is
     * bottom-right into display-upright UV `(dx, dy)` after the player rotates the encoded video
     * clockwise by [rotationDegrees] (`0`, `90`, `180`, or `270`).
     */
    fun bufferToDisplayUv(bx: Float, by: Float, rotationDegrees: Int): Pair<Float, Float> {
        val norm = ((rotationDegrees % 360) + 360) % 360
        return when (norm) {
            90 -> (1f - by) to bx
            180 -> (1f - bx) to (1f - by)
            270 -> by to (1f - bx)
            else -> bx to by
        }
    }

    /**
     * Returns the display-upright dimensions `(displayW, displayH)` for an encoded frame of size
     * `(encodedW, encodedH)` with clockwise track rotation [rotationDegrees].
     */
    fun displaySizeForRotation(encodedW: Int, encodedH: Int, rotationDegrees: Int): Pair<Int, Int> {
        val norm = ((rotationDegrees % 360) + 360) % 360
        return if (norm == 90 || norm == 270) encodedH to encodedW else encodedW to encodedH
    }

    /**
     * Returns whether an EXIF orientation tag swaps width and height when displayed upright.
     */
    fun swapsAxes(exifOrientation: Int): Boolean =
        exifOrientation == JpegExif.TRANSPOSE ||
            exifOrientation == JpegExif.ROTATE_90 ||
            exifOrientation == JpegExif.TRANSVERSE ||
            exifOrientation == JpegExif.ROTATE_270

    /**
     * Maps a point `(dx, dy)` in display-upright coordinates `(0..dispW, 0..dispH)` back into
     * raw decoded JPEG bitmap coordinates `(0..rawW, 0..rawH)` for [exifOrientation].
     */
    fun displayToRawBitmap(
        dx: Float,
        dy: Float,
        rawW: Float,
        rawH: Float,
        exifOrientation: Int
    ): Pair<Float, Float> = when (exifOrientation) {
        JpegExif.FLIP_HORIZONTAL -> (rawW - dx) to dy
        JpegExif.ROTATE_180 -> (rawW - dx) to (rawH - dy)
        JpegExif.FLIP_VERTICAL -> dx to (rawH - dy)
        JpegExif.TRANSPOSE -> dy to dx
        JpegExif.ROTATE_90 -> dy to (rawH - dx)
        JpegExif.TRANSVERSE -> (rawW - dy) to (rawH - dx)
        JpegExif.ROTATE_270 -> (rawW - dy) to dx
        else -> dx to dy
    }
}
