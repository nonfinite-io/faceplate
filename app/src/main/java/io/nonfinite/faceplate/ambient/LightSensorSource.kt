package io.nonfinite.faceplate.ambient

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/** The tablet's ambient light sensor, if it has one (many cheap tablets don't). */
class LightSensorSource(context: Context, private val onLux: (Double) -> Unit) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    val available: Boolean get() = sensor != null

    fun start() {
        sensor?.let { manager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    fun stop() {
        manager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) = onLux(event.values[0].toDouble())
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
