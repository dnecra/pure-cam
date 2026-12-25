package com.necra.purecam.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

object OrientationMath {

    /**
     * Strict cardinal lock-in half-band (degrees).
     *
     * To switch from portrait (0°) to landscape (90°), the phone must be turned deliberately to
     * 72°..108° (at least 72° past upright). Casual tilts up to 71° never trigger rotation.
     */
    const val CARDINAL_LOCK_BAND_DEGREES = 18

    /**
     * Minimum in-plane gravity fraction `hypot(gx, gy) / |g|`.
     *
     * Below 0.58 (phone tilted flatter than ~55° from vertical — e.g. shooting down at a table
     * or holding loosely in a lap), the 2D screen angle becomes noisy, so orientation stays
     * completely frozen on its last committed value.
     */
    const val MIN_UPRIGHT_GRAVITY_RATIO = 0.58f

    fun normalizeDegrees(degrees: Int): Int = ((degrees % 360) + 360) % 360

    /** Quantizes an angle to 0/90/180/270. Returns -1 when unknown. */
    fun quantizeDeviceOrientation(degrees: Int): Int {
        if (degrees < 0) return -1
        return (normalizeDegrees(degrees) + 45) / 90 % 4 * 90
    }

    /**
     * Quantizes a 3D gravity vector `(gx, gy, gz)` (Android sensor coordinates, m/s²) with
     * flatness rejection and strict ±[lockBandDegrees] cardinal hysteresis.
     *
     * Matches Android's clockwise orientation convention:
     * - Upright portrait: `(0, +9.8, 0)` -> `0°`
     * - Left-edge up (landscape): `(-9.8, 0, 0)` -> `90°`
     * - Upside-down portrait: `(0, -9.8, 0)` -> `180°`
     * - Right-edge up (landscape): `(+9.8, 0, 0)` -> `270°`
     */
    fun quantizeGravity(
        gx: Float,
        gy: Float,
        gz: Float,
        current: Int,
        lockBandDegrees: Int = CARDINAL_LOCK_BAND_DEGREES
    ): Int {
        val total = sqrt(gx * gx + gy * gy + gz * gz)
        if (total < 1f) return current
        val xy = hypot(gx, gy)
        // Phone is tilted too flat (looking down/up) — freeze current orientation.
        if (xy / total < MIN_UPRIGHT_GRAVITY_RATIO) return current

        // Compute clockwise rotation in degrees matching OrientationEventListener.
        val rawDegrees = Math.toDegrees(atan2(-gx.toDouble(), gy.toDouble())).roundToInt()
        return quantizeWithHysteresis(normalizeDegrees(rawDegrees), current, lockBandDegrees)
    }

    /**
     * Quantizes [degrees] with strong hysteresis relative to [current].
     *
     * Stays locked on [current] until the phone enters within ±[lockBandDegrees] of a different
     * cardinal angle. Returns [current] when [degrees] is unknown (-1).
     */
    fun quantizeWithHysteresis(
        degrees: Int,
        current: Int,
        lockBandDegrees: Int = CARDINAL_LOCK_BAND_DEGREES
    ): Int {
        if (degrees < 0) return current
        val norm = normalizeDegrees(degrees)
        val band = lockBandDegrees.coerceIn(5, 44)
        val cardinals = intArrayOf(0, 90, 180, 270)
        for (cardinal in cardinals) {
            if (angularDistance(norm, cardinal) <= band) {
                return cardinal
            }
        }
        return current
    }

    fun angularDistance(a: Int, b: Int): Int {
        val diff = abs(normalizeDegrees(a) - normalizeDegrees(b))
        return if (diff > 180) 360 - diff else diff
    }

    fun displayRotation(deviceOrientation: Int): Int = normalizeDegrees(-deviceOrientation)

    fun iconRotation(deviceOrientation: Int): Float = -normalizeDegrees(deviceOrientation).toFloat()

    /**
     * Computes a continuous target angle closest to [currentAngle] that represents
     * [targetDegrees], so rotating across the 270° ↔ 0° boundary turns 90° instead of 270°.
     */
    fun shortestAngleTarget(currentAngle: Float, targetDegrees: Float): Float {
        var delta = (targetDegrees - currentAngle) % 360f
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        return currentAngle + delta
    }
}
