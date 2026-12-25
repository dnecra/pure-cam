package com.necra.purecam.core

import org.junit.Assert.assertEquals
import org.junit.Test

class OrientationMathTest {

    @Test
    fun normalizeWrapsNegativesAndOver360() {
        assertEquals(0, OrientationMath.normalizeDegrees(0))
        assertEquals(270, OrientationMath.normalizeDegrees(-90))
        assertEquals(90, OrientationMath.normalizeDegrees(450))
        assertEquals(180, OrientationMath.normalizeDegrees(-180))
    }

    @Test
    fun quantizeDeviceOrientationSnapsToQuarterTurns() {
        assertEquals(-1, OrientationMath.quantizeDeviceOrientation(-1))
        assertEquals(0, OrientationMath.quantizeDeviceOrientation(0))
        assertEquals(0, OrientationMath.quantizeDeviceOrientation(44))
        assertEquals(90, OrientationMath.quantizeDeviceOrientation(45))
        assertEquals(180, OrientationMath.quantizeDeviceOrientation(180))
        assertEquals(270, OrientationMath.quantizeDeviceOrientation(270))
    }

    @Test
    fun quantizeWithHysteresisRequiresDeliberateTurn() {
        // Holding portrait (0°), tilting up to 71° must stay portrait.
        assertEquals(0, OrientationMath.quantizeWithHysteresis(35, current = 0))
        assertEquals(0, OrientationMath.quantizeWithHysteresis(60, current = 0))
        assertEquals(0, OrientationMath.quantizeWithHysteresis(71, current = 0))
        assertEquals(0, OrientationMath.quantizeWithHysteresis(289, current = 0))

        // Deliberately rotating into 72°..108° switches to 90°.
        assertEquals(90, OrientationMath.quantizeWithHysteresis(72, current = 0))
        assertEquals(90, OrientationMath.quantizeWithHysteresis(90, current = 0))

        // Once in landscape (90°), tilting back to 30° stays locked in 90°.
        assertEquals(90, OrientationMath.quantizeWithHysteresis(30, current = 90))
        assertEquals(90, OrientationMath.quantizeWithHysteresis(19, current = 90))

        // Turning upright within ±18° of 0° switches back to portrait.
        assertEquals(0, OrientationMath.quantizeWithHysteresis(18, current = 90))
        assertEquals(0, OrientationMath.quantizeWithHysteresis(350, current = 90))
    }

    @Test
    fun quantizeGravityFreezesOrientationWhenPhoneIsFlat() {
        // Phone nearly flat on table (mostly Z gravity), slightly angled sideways -> stays frozen!
        assertEquals(0, OrientationMath.quantizeGravity(gx = -3.0f, gy = 0.2f, gz = 9.3f, current = 0))
        assertEquals(90, OrientationMath.quantizeGravity(gx = 0.5f, gy = 3.2f, gz = 9.2f, current = 90))

        // Phone held upright in portrait (0, +9.8, 0) -> 0°.
        assertEquals(0, OrientationMath.quantizeGravity(gx = 0f, gy = 9.8f, gz = 0f, current = 90))
        // Phone held upright tilted 45° sideways -> stays portrait (0°)!
        assertEquals(0, OrientationMath.quantizeGravity(gx = -6.9f, gy = 6.9f, gz = 0f, current = 0))
        // Phone held upright fully landscape (-9.8, 0, 0) -> switches to 90°.
        assertEquals(90, OrientationMath.quantizeGravity(gx = -9.8f, gy = 0.5f, gz = 0f, current = 0))
        // Phone held upright right-edge up (+9.8, 0, 0) -> switches to 270°.
        assertEquals(270, OrientationMath.quantizeGravity(gx = 9.8f, gy = 0.2f, gz = 0f, current = 0))
    }

    @Test
    fun shortestAngleTargetTakesQuarterTurnAcrossZeroBoundary() {
        assertEquals(-360f, OrientationMath.shortestAngleTarget(-270f, 0f), 0.01f)
        assertEquals(90f, OrientationMath.shortestAngleTarget(0f, -270f), 0.01f)
        assertEquals(-180f, OrientationMath.shortestAngleTarget(-90f, -180f), 0.01f)
    }
}
