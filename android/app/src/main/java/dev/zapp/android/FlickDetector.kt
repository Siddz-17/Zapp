package dev.zapp.android

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs

/**
 * Detects a quick wrist flick: a sharp rotation of the phone about its horizontal (x) axis,
 * like tossing a paper plane forward. Uses the gyroscope; does nothing on phones without one.
 */
class FlickDetector(context: Context, private val onFlick: () -> Unit) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var lastFlick = 0L
    private var peakStart = 0L

    val available get() = gyro != null

    fun start() { gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) } }
    fun stop() { sm.unregisterListener(this) }

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
        val now = System.currentTimeMillis()
        val dominant = abs(x) > THRESHOLD && abs(x) > 1.8f * abs(y) && abs(x) > 1.8f * abs(z)
        if (dominant) {
            if (peakStart == 0L) peakStart = now
            // a real flick is short and sharp; a slow tilt never crosses the threshold
            if (now - peakStart < 250 && now - lastFlick > COOLDOWN_MS) {
                lastFlick = now
                peakStart = 0L
                onFlick()
            }
        } else peakStart = 0L
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        private const val THRESHOLD = 7.5f // rad/s
        private const val COOLDOWN_MS = 1500L
    }
}
