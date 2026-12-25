package com.necra.purecam

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import com.necra.purecam.core.OrientationMath

/**
 * Rock-solid physical orientation detector using the 3D gravity (or accelerometer) sensor.
 *
 * Unlike `OrientationEventListener`, this explicitly rejects flat/table-top angles (Z-axis
 * pitch guard), low-pass filters hand tremor, enforces a strict ±18° cardinal lock-in band
 * (so casual tilts up to ~71° never trigger rotation), and requires the new orientation to
 * remain steady for 500 ms before committing.
 */
class OrientationHelper(context: Context, private val onRotationChanged: (Int) -> Unit) {

    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val handler = Handler(Looper.getMainLooper())

    private var committed = 0
    private var pending = -1
    private var hasFilterState = false
    private var fgx = 0f
    private var fgy = 9.81f
    private var fgz = 0f

    private val commitRunnable = Runnable {
        if (pending >= 0 && pending != committed) {
            committed = pending
            onRotationChanged(committed)
        }
        pending = -1
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val gx = event.values[0]
            val gy = event.values[1]
            val gz = event.values[2]
            if (!hasFilterState) {
                fgx = gx
                fgy = gy
                fgz = gz
                hasFilterState = true
            } else {
                fgx += FILTER_ALPHA * (gx - fgx)
                fgy += FILTER_ALPHA * (gy - fgy)
                fgz += FILTER_ALPHA * (gz - fgz)
            }

            val next = OrientationMath.quantizeGravity(fgx, fgy, fgz, committed)
            if (next == committed) {
                if (pending != -1) {
                    pending = -1
                    handler.removeCallbacks(commitRunnable)
                }
                return
            }
            if (next != pending) {
                pending = next
                handler.removeCallbacks(commitRunnable)
                handler.postDelayed(commitRunnable, HOLD_DEBOUNCE_MS)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun enable() {
        val s = sensor ?: return
        hasFilterState = false
        sensorManager?.registerListener(listener, s, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun disable() {
        handler.removeCallbacks(commitRunnable)
        pending = -1
        sensorManager?.unregisterListener(listener)
    }

    private companion object {
        const val FILTER_ALPHA = 0.22f
        const val HOLD_DEBOUNCE_MS = 500L
    }
}
