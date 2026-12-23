package com.drivermonitor.mvp.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.drivermonitor.core.model.ImuSample
import kotlin.math.abs

data class ImuInventory(
    val hasAccelerometer: Boolean,
    val hasGyroscope: Boolean,
    val hasGravity: Boolean,
    val accelMaxRangeMps2: Float,
    val accelMinDelayUs: Int
)

class ImuSource(context: Context) {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val gravitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)

    private var listener: SensorEventListener? = null
    private var lastGyro: FloatArray? = null
    private var lastGravity: FloatArray? = null
    private var sampleCount = 0L
    private var firstTsNs = 0L
    private var lastTsNs = 0L

    fun inventory(): ImuInventory = ImuInventory(
        hasAccelerometer = accelSensor != null,
        hasGyroscope = gyroSensor != null,
        hasGravity = gravitySensor != null,
        accelMaxRangeMps2 = accelSensor?.maximumRange ?: 0f,
        accelMinDelayUs = accelSensor?.minDelay ?: 0
    )

    fun observedHz(): Float {
        val elapsedNs = lastTsNs - firstTsNs
        return if (sampleCount < 2 || elapsedNs <= 0L) 0f
        else (sampleCount - 1) * 1_000_000_000f / elapsedNs.toFloat()
    }

    fun start(targetHz: Int, onSample: (ImuSample) -> Unit, onUnavailable: (String) -> Unit) {
        stop()
        val accel = accelSensor
        if (accel == null) {
            onUnavailable("no_accelerometer")
            return
        }
        sampleCount = 0L
        firstTsNs = 0L
        lastTsNs = 0L
        lastGyro = null
        lastGravity = null

        val periodUs = (1_000_000 / targetHz.coerceIn(20, 200))
        val saturationLimit = accel.maximumRange * 0.98f

        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_GYROSCOPE -> lastGyro = event.values.clone()
                    Sensor.TYPE_GRAVITY -> lastGravity = event.values.clone()
                    Sensor.TYPE_ACCELEROMETER -> {
                        if (firstTsNs == 0L) firstTsNs = event.timestamp
                        lastTsNs = event.timestamp
                        sampleCount++
                        val ax = event.values[0]
                        val ay = event.values[1]
                        val az = event.values[2]
                        val saturated = abs(ax) >= saturationLimit ||
                            abs(ay) >= saturationLimit ||
                            abs(az) >= saturationLimit
                        val g = lastGyro
                        val grav = lastGravity
                        onSample(
                            ImuSample(
                                timestampNs = event.timestamp,
                                accelX = ax,
                                accelY = ay,
                                accelZ = az,
                                gyroX = g?.get(0),
                                gyroY = g?.get(1),
                                gyroZ = g?.get(2),
                                gravityX = grav?.get(0),
                                gravityY = grav?.get(1),
                                gravityZ = grav?.get(2),
                                saturated = saturated
                            )
                        )
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        listener = l
        sensorManager.registerListener(l, accel, periodUs)
        gyroSensor?.let { sensorManager.registerListener(l, it, periodUs) }
        gravitySensor?.let { sensorManager.registerListener(l, it, periodUs) }
    }

    fun stop() {
        listener?.let { sensorManager.unregisterListener(it) }
        listener = null
    }
}
