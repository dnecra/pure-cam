package com.necra.purecam.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionMathTest {

    private fun frameOf(size: Int, valueAt: (Int) -> Int): IntArray = IntArray(size, valueAt)

    @Test
    fun staticSceneWithLightSensorNoiseDoesNotTriggerMotion() {
        val base = frameOf(200) { (it * 7) % 200 }
        val noisy = frameOf(200) { (base[it] + ((it % 5) - 2)).coerceIn(0, 255) }
        val score = MotionMath.analyze(listOf(base, noisy, base))
        assertFalse("Static noisy scene should not trigger Live Photo", score.hasSignificantMotion)
    }

    @Test
    fun uniformExposureBrightnessShiftDoesNotTriggerMotion() {
        val base = frameOf(200) { 60 + (it % 80) }
        val brighter = frameOf(200) { (base[it] + 28).coerceAtMost(255) }
        val score = MotionMath.analyze(listOf(base, brighter))
        assertFalse("Uniform AE brightness shift should not trigger Live Photo", score.hasSignificantMotion)
    }

    @Test
    fun subtleSingleIntervalJitterDoesNotTriggerMotion() {
        // Simulates a single handheld bump at the start (~18% pixels shifted) then settling still.
        val bumped = frameOf(200) { if (it in 20..50) 200 else 50 }
        val settled = frameOf(200) { if (it in 38..68) 200 else 50 }
        val score = MotionMath.analyze(listOf(bumped, settled, settled))
        assertFalse(
            "Single-interval minor bump should not trigger Auto Live Photo",
            score.hasSignificantMotion
        )
    }

    @Test
    fun sustainedMovingSubjectAcrossIntervalsTriggersMotion() {
        val f1 = frameOf(200) { if (it in 10..48) 225 else 35 }
        val f2 = frameOf(200) { if (it in 52..90) 225 else 35 }
        val f3 = frameOf(200) { if (it in 95..133) 225 else 35 }
        val score = MotionMath.analyze(listOf(f1, f2, f3))
        assertTrue(
            "Sustained moving subject across intervals should trigger Live Photo",
            score.hasSignificantMotion
        )
    }

    @Test
    fun dramaticBurstMovementTriggersMotion() {
        val f1 = frameOf(200) { if (it in 10..80) 230 else 30 }
        val f2 = frameOf(200) { if (it in 100..170) 230 else 30 }
        val score = MotionMath.analyze(listOf(f1, f2))
        assertTrue(
            "Dramatic high-area burst movement should trigger Live Photo",
            score.hasSignificantMotion
        )
    }
}
