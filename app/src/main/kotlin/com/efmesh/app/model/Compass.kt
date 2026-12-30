// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app.model

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Which way the phone's top points, in degrees from true-ish north (the rotation-vector sensor), so the place and
 * friend cards can show an arrow that points the way to walk (UX-2 N05). Null on phones without the sensor: the
 * cards then say the arrow points from map north. Rounded to 5 degrees so the map isn't redrawn on every jitter.
 */
class Compass(private val context: Context) : SensorEventListener {
    private val sm get() = context.getSystemService(SensorManager::class.java)
    private val _heading = MutableStateFlow<Double?>(null)
    val heading: StateFlow<Double?> = _heading
    private var running = false
    private val rot = FloatArray(9); private val out = FloatArray(9); private val o = FloatArray(3)

    fun start() {
        if (running) return
        val s = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        running = sm?.registerListener(this, s, SensorManager.SENSOR_DELAY_UI) == true
    }

    fun stop() { if (running) { sm?.unregisterListener(this); running = false } }

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        @Suppress("DEPRECATION")
        val r = context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val (x, y) = when (r) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(rot, x, y, out)
        SensorManager.getOrientation(out, o)
        _heading.value = roundHeading(Math.toDegrees(o[0].toDouble()))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        /** 0..355 in steps of 5. */
        fun roundHeading(deg: Double): Double = ((Math.round(((deg % 360) + 360) % 360 / 5.0) * 5) % 360).toDouble()
    }
}
