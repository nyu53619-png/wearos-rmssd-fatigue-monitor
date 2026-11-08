package com.example.rmssdwatch.health

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.samsung.android.service.health.tracking.ConnectionListener
import com.samsung.android.service.health.tracking.HealthTracker
import com.samsung.android.service.health.tracking.HealthTrackerException
import com.samsung.android.service.health.tracking.HealthTrackingService
import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.HealthTrackerType
import com.samsung.android.service.health.tracking.data.ValueKey

data class SensorReading(
    val timestampMillis: Long,
    val heartRateBpm: Int?,
    val rmssdMs: Double?,
    val validIbiSampleCount: Int,
    val skinTemperatureC: Double?,
    val ambientTemperatureC: Double?,
)

/** Owns Samsung SDK listeners and reports neutral readings on the main thread. */
class SamsungSensorController(
    context: Context,
    private val onConnection: (String) -> Unit,
    private val onReading: (SensorReading) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val service = HealthTrackingService(object : ConnectionListener {
        override fun onConnectionSuccess() = onMain { onConnection("Connected") }
        override fun onConnectionEnded() = onMain {
            stop()
            onConnection("Disconnected")
        }
        override fun onConnectionFailed(exception: HealthTrackerException) = onMain {
            stop()
            onConnection("Connection failed")
            onError(exception.message ?: "Sensor connection failed")
        }
    }, context.applicationContext)

    private var heartTracker: HealthTracker? = null
    private var temperatureTracker: HealthTracker? = null
    private val ibiWindow = TimedIbiWindow()
    private var skinTemperatureC: Double? = null
    private var ambientTemperatureC: Double? = null
    private var lastTemperatureAtElapsed = 0L
    private var recording = false

    val isRecording: Boolean get() = recording

    private val heartListener = object : HealthTracker.TrackerEventListener {
        override fun onDataReceived(dataPoints: MutableList<DataPoint>) {
            if (dataPoints.isEmpty()) return
            val batch = dataPoints.toList().sortedBy { it.timestamp }
            onMain {
                if (!recording) return@onMain
                val now = SystemClock.elapsedRealtime()
                val nowWall = System.currentTimeMillis()
                batch.forEach { point ->
                    val pointElapsed = SensorTimestampMapper.toElapsedMillis(point.timestamp, nowWall, now)
                        ?: return@forEach
                    if (now - pointElapsed > ibiWindow.durationMillis) return@forEach
                    val values = IbiDataParser.validValues(
                        point.getValue(ValueKey.HeartRateSet.IBI_LIST),
                        point.getValue(ValueKey.HeartRateSet.IBI_STATUS_LIST),
                    )
                    if (values.isNotEmpty()) runCatching { ibiWindow.addAll(pointElapsed, values) }
                }
                val window = ibiWindow.snapshot(now)
                val latest = batch.last()
                val latestElapsed = SensorTimestampMapper.toElapsedMillis(latest.timestamp, nowWall, now)
                val hrFresh = latestElapsed != null && now - latestElapsed <= MAX_IBI_AGE_MILLIS
                val hr = latest.getValue(ValueKey.HeartRateSet.HEART_RATE)
                    ?.takeIf { hrFresh && latest.getValue(ValueKey.HeartRateSet.HEART_RATE_STATUS) == 1 && it > 0 }
                val ibiFresh = window.hasRecentSample(now, MAX_IBI_AGE_MILLIS)
                val temperatureFresh = lastTemperatureAtElapsed > 0L &&
                    now - lastTemperatureAtElapsed < 120_000L
                onReading(SensorReading(
                    timestampMillis = nowWall,
                    heartRateBpm = hr,
                    rmssdMs = window.rmssdMs.takeIf { ibiFresh },
                    validIbiSampleCount = if (ibiFresh) window.validSampleCount else 0,
                    skinTemperatureC = skinTemperatureC.takeIf { temperatureFresh },
                    ambientTemperatureC = ambientTemperatureC.takeIf { temperatureFresh },
                ))
            }
        }
        override fun onFlushCompleted() = Unit
        override fun onError(error: HealthTracker.TrackerError) = onMain {
            stop()
            onError("Heart-rate tracker: $error")
        }
    }

    private val temperatureListener = object : HealthTracker.TrackerEventListener {
        override fun onDataReceived(dataPoints: MutableList<DataPoint>) {
            val latest = dataPoints.maxByOrNull { it.timestamp } ?: return
            val parsed = SkinTemperatureParser.parse(latest) ?: return
            onMain {
                if (!recording) return@onMain
                val now = SystemClock.elapsedRealtime()
                val pointElapsed = SensorTimestampMapper.toElapsedMillis(
                    latest.timestamp, System.currentTimeMillis(), now,
                ) ?: return@onMain
                if (now - pointElapsed >= 120_000L) return@onMain
                if (pointElapsed < lastTemperatureAtElapsed) return@onMain
                skinTemperatureC = parsed.skinCelsius
                ambientTemperatureC = parsed.ambientCelsius
                lastTemperatureAtElapsed = pointElapsed
            }
        }
        override fun onFlushCompleted() = Unit
        override fun onError(error: HealthTracker.TrackerError) = onMain {
            temperatureTracker?.unsetEventListener()
            temperatureTracker = null
            onError("Skin temperature unavailable: $error")
        }
    }

    fun connect() = service.connectService()

    fun start(): Boolean {
        if (recording) return true
        val tracker = runCatching { service.getHealthTracker(HealthTrackerType.HEART_RATE_CONTINUOUS) }
            .getOrElse { onError(it.message ?: "Heart-rate tracker unavailable"); return false }
        ibiWindow.clear()
        skinTemperatureC = null
        ambientTemperatureC = null
        lastTemperatureAtElapsed = 0L
        recording = true
        heartTracker = tracker
        try {
            tracker.setEventListener(heartListener)
        } catch (exception: Exception) {
            stop()
            onError(exception.message ?: "Could not start heart-rate tracker")
            return false
        }
        runCatching {
            service.getHealthTracker(HealthTrackerType.SKIN_TEMPERATURE_CONTINUOUS).also {
                it.setEventListener(temperatureListener)
                temperatureTracker = it
            }
        }.onFailure { onError("Skin temperature unavailable; HR/RMSSD continue: ${it.message.orEmpty()}") }
        return true
    }

    fun stop() {
        recording = false
        runCatching { heartTracker?.unsetEventListener() }
        runCatching { temperatureTracker?.unsetEventListener() }
        heartTracker = null
        temperatureTracker = null
        ibiWindow.clear()
    }

    fun close() {
        stop()
        service.disconnectService()
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    private companion object {
        const val MAX_IBI_AGE_MILLIS = 15_000L
    }
}
