package io.nonfinite.faceplate.device

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import io.nonfinite.faceplate.ha.Discovery

/**
 * The tablet's hardware sensors that Home Assistant gets as entities, beyond the light sensor the screen already
 * uses: whichever of accelerometer, proximity, air pressure, temperature and humidity this tablet has. A Fire HD 10
 * has the accelerometer; the others are picked up on tablets that have them and left out everywhere else.
 */
class SensorHub(
    context: Context,
    /** Called (on the sensor thread) with the time when the tablet was bumped or picked up. */
    private val onMoved: (timeMs: Long) -> Unit,
    /** Called (on the sensor thread) when a reading changed that Home Assistant should see right away. */
    private val onChange: () -> Unit,
) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val accelerometer: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val proximity: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val pressure: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private val temperature: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_AMBIENT_TEMPERATURE)
    private val humidity: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_RELATIVE_HUMIDITY)
    private val bumps = BumpDetector()
    private var started = false

    /** The [Discovery] keys of the optional sensors this tablet has. */
    val available: Set<String> = buildSet {
        if (accelerometer != null) { add(Discovery.TILT); add(Discovery.MOVED) }
        if (proximity != null) add(Discovery.NEAR)
        if (pressure != null) add(Discovery.PRESSURE)
        if (temperature != null) add(Discovery.AMBIENT_TEMPERATURE)
        if (humidity != null) add(Discovery.HUMIDITY)
    }

    /** See [Posture.tiltDegrees]; null without an accelerometer or before its first reading. */
    val tiltDegrees: Double?
        get() = synchronized(bumps) { bumps.gravity }?.let { (x, y, z) -> Posture.tiltDegrees(x, y, z) }

    /** Something is right in front of the tablet; null without a proximity sensor or before its first reading. */
    @Volatile var near: Boolean? = null
        private set
    @Volatile var pressureHpa: Double? = null
        private set
    @Volatile var temperatureC: Double? = null
        private set
    @Volatile var humidityPercent: Double? = null
        private set

    @Synchronized
    fun start() {
        if (started) return
        started = true
        // The slowest rate: a wall tablet's posture and its room change in seconds, not milliseconds.
        for (s in listOfNotNull(accelerometer, proximity, pressure, temperature, humidity)) {
            manager?.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        manager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values[0].toDouble()
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val now = SystemClock.elapsedRealtime()
                val bumped = synchronized(bumps) { bumps.process(v, event.values[1].toDouble(), event.values[2].toDouble(), now) }
                if (bumped) onMoved(now)
            }
            Sensor.TYPE_PROXIMITY -> {
                // Most proximity sensors only tell near from far: anything under the maximum range is "near".
                val isNear = v < event.sensor.maximumRange
                if (near != isNear) {
                    near = isNear
                    onChange()
                }
            }
            Sensor.TYPE_PRESSURE -> pressureHpa = v
            Sensor.TYPE_AMBIENT_TEMPERATURE -> temperatureC = v
            Sensor.TYPE_RELATIVE_HUMIDITY -> humidityPercent = v
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
