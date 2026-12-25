package com.necra.purecam.core

import org.junit.Assert.assertEquals
import org.junit.Test

class PureCamModelTest {

    @Test
    fun timerModeCyclesOffThreeTenOff() {
        assertEquals(TimerMode.THREE, TimerMode.OFF.next())
        assertEquals(TimerMode.TEN, TimerMode.THREE.next())
        assertEquals(TimerMode.OFF, TimerMode.TEN.next())
    }

    @Test
    fun wbCycleOrderCoversAllPresetsCoolToWarm() {
        assertEquals(WbPreset.entries.size, WbPreset.CYCLE_ORDER.size)
        val ccts = WbPreset.CYCLE_ORDER.map { it.cct }
        assertEquals(ccts.sorted(), ccts)
    }
}
