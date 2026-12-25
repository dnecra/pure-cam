package com.necra.purecam.core

import org.junit.Assert.assertTrue
import org.junit.Test

class WbMathTest {

    @Test
    fun presetsProduceDistinctMonotonicallyWarmingRedToBlueRatios() {
        val baseline = floatArrayOf(1.9f, 1.0f, 1.0f, 1.6f)
        val ratios = WbPreset.CYCLE_ORDER.map { preset ->
            val gains = WbMath.computeRggbGains(preset, baseline)
            gains[0] / gains[3]
        }
        for (i in 1 until ratios.size) {
            assertTrue(
                "Expected preset ${WbPreset.CYCLE_ORDER[i]} to be distinctly warmer than ${WbPreset.CYCLE_ORDER[i - 1]}",
                ratios[i] > ratios[i - 1] * 1.12f
            )
        }
    }

    @Test
    fun gainsStayWithinSafeHardwareBoundsWithoutBaseline() {
        for (preset in WbPreset.entries) {
            val gains = WbMath.computeRggbGains(preset, autoBaselineRggb = null)
            assertTrue(gains[0] in 0.6f..4.5f)
            assertTrue(gains[1] in 0.75f..1.35f)
            assertTrue(gains[2] in 0.75f..1.35f)
            assertTrue(gains[3] in 0.55f..4.5f)
        }
    }
}
