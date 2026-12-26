package com.necra.purecam.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionMathTest {

    private val w = 24
    private val h = 14

    private fun frame(valueAt: (x: Int, y: Int) -> Int): IntArray =
        IntArray(w * h) { idx -> valueAt(idx % w, idx / w) }

    @Test
    fun staticSceneWithLightSensorNoiseDoesNotTriggerMotion() {
        val base = frame { x, y -> ((x * 11 + y * 17) % 180) + 30 }
        val noisy = frame { x, y ->
            (base[y * w + x] + (((x + y) % 5) - 2)).coerceIn(0, 255)
        }
        val score = MotionMath.analyze(listOf(base, noisy, base), w, h)
        assertFalse("Static noisy scene should not trigger Live Photo", score.hasSignificantMotion)
    }

    @Test
    fun uniformExposureBrightnessShiftDoesNotTriggerMotion() {
        val base = frame { x, y -> 40 + ((x * 9 + y * 13) % 100) }
        val brighter = frame { x, y -> (base[y * w + x] + 55).coerceAtMost(255) }
        val score = MotionMath.analyze(listOf(base, brighter, base), w, h)
        assertFalse("Uniform AE brightness shift should not trigger Live Photo", score.hasSignificantMotion)
    }

    @Test
    fun handheldCameraPanIsCancelledOut() {
        // High-contrast vertical stripes across the entire frame shifting 2 blocks per step (camera pan).
        val f1 = frame { x, _ -> if ((x / 3) % 2 == 0) 220 else 30 }
        val f2 = frame { x, _ -> if (((x + 2) / 3) % 2 == 0) 220 else 30 }
        val f3 = frame { x, _ -> if (((x + 4) / 3) % 2 == 0) 220 else 30 }
        val score = MotionMath.analyze(listOf(f1, f2, f3), w, h)
        assertFalse("Handheld camera pan should be cancelled out", score.hasSignificantMotion)
    }

    @Test
    fun moderateSubjectMovementDoesNotTriggerExtremeMotion() {
        // A moderate object (~14% of frame) moving gently while background stays static.
        val bg = { x: Int, y: Int -> if ((x + y) % 2 == 0) 50 else 70 }
        val f1 = frame { x, y -> if (x in 4..8 && y in 3..8) 210 else bg(x, y) }
        val f2 = frame { x, y -> if (x in 9..13 && y in 3..8) 210 else bg(x, y) }
        val f3 = frame { x, y -> if (x in 14..18 && y in 3..8) 210 else bg(x, y) }
        val score = MotionMath.analyze(listOf(f1, f2, f3), w, h)
        assertFalse("Moderate movement should not trigger extreme-only Auto Live Photo", score.hasSignificantMotion)
    }

    @Test
    fun sustainedExtremeMovementTriggersMotion() {
        // Large high-contrast subject moving dramatically across a textured static background.
        val bg = { x: Int, y: Int -> if (y < 7) 40 else 95 }
        val f1 = frame { x, y -> if (x in 1..8 && y in 1..12) 240 else bg(x, y) }
        val f2 = frame { x, y -> if (x in 9..16 && y in 1..12) 240 else bg(x, y) }
        val f3 = frame { x, y -> if (x in 16..23 && y in 1..12) 240 else bg(x, y) }
        val score = MotionMath.analyze(listOf(f1, f2, f3), w, h)
        assertTrue("Sustained extreme subject movement should trigger Live Photo", score.hasSignificantMotion)
    }

    @Test
    fun explosiveBurstMovementTriggersMotion() {
        val f1 = frame { x, y -> if (x < 12 && y in 1..12) 245 else 25 }
        val f2 = frame { x, y -> if (x >= 12 && y in 1..12) 245 else 25 }
        val score = MotionMath.analyze(listOf(f1, f2), w, h)
        assertTrue("Explosive full-frame burst movement should trigger Live Photo", score.hasSignificantMotion)
    }
}
