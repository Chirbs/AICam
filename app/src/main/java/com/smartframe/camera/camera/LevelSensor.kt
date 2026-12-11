package com.smartframe.camera.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.smartframe.camera.ai.Tilt
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/** Roll (horizon tilt), pitch (+ = camera looking down) and gyro-based shake. Phone is held in portrait. */
class LevelSensor(ctx: Context) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    @Volatile private var roll = 0f
    @Volatile private var pitch = 0f
    @Volatile private var motion = 0f

    fun start() {
        (sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))
            ?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }
    fun stop() = sm.unregisterListener(this)
    fun tilt() = Tilt(roll, pitch, motion)

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                val gx = e.values[0]; val gy = e.values[1]; val gz = e.values[2]
                val p = Math.toDegrees(atan2(gz.toDouble(), hypot(gx, gy).toDouble())).toFloat()
                val r = if (kotlin.math.abs(p) > 60f) 0f else Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
                pitch = 0.85f * pitch + 0.15f * p
                roll = 0.85f * roll + 0.15f * r
            }
            Sensor.TYPE_GYROSCOPE -> {
                val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                motion = 0.8f * motion + 0.2f * m
            }
        }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}
