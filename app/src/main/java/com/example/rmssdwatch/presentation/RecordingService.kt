package com.example.rmssdwatch.presentation

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import com.example.rmssdwatch.health.AlertFeedbackStore
import com.example.rmssdwatch.health.BaselineCalibrator
import com.example.rmssdwatch.health.BaselineLoadResult
import com.example.rmssdwatch.health.BaselineObservation
import com.example.rmssdwatch.health.BaselineStore
import com.example.rmssdwatch.health.BaselineWarmup
import com.example.rmssdwatch.health.Measurement
import com.example.rmssdwatch.health.MeasurementStore
import com.example.rmssdwatch.health.ParticipantId
import com.example.rmssdwatch.health.SessionStore
import com.example.rmssdwatch.health.SessionSummary
import com.example.rmssdwatch.health.SamsungSensorController
import com.example.rmssdwatch.health.SensorReading
import com.example.rmssdwatch.health.StoredBaseline
import com.example.rmssdwatch.health.WarningBaseline
import com.example.rmssdwatch.health.WarningLevel
import com.example.rmssdwatch.health.WarningSample
import com.example.rmssdwatch.health.WarningStateMachine
import com.example.rmssdwatch.health.WarningTransition
import com.example.rmssdwatch.health.WearMeasurementSender
import com.example.rmssdwatch.sync.WearSyncClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Owns an active watch session while the UI sleeps or is temporarily left.
 * The service is only promoted after an explicit action from the visible activity.
 */
class RecordingService : Service() {
    inner class LocalBinder : Binder() {
        val service: RecordingService get() = this@RecordingService
    }

    private val binder = LocalBinder()
    private var foregroundActive = false
    private lateinit var sensors: SamsungSensorController
    private var sensorConnected = false
    private var sensorConnectionRequested = false
    private var pendingSensorAction: String? = null
    private val observers = mutableSetOf<(HealthUiState) -> Unit>()
    private var uiState = HealthUiState()
        set(value) {
            field = value
            observers.toList().forEach { it(value) }
        }

    fun observe(observer: (HealthUiState) -> Unit) {
        observers += observer
        observer(uiState)
    }

    fun removeObserver(observer: (HealthUiState) -> Unit) {
        observers -= observer
    }

    fun currentState(): HealthUiState = uiState

    fun selectParticipant(id: String): Boolean {
        if (uiState.isRecording || uiState.feedbackPrompt || uiState.warningLevel == 3) return false
        val validId = if (id == "LEGACY") id else
            runCatching { ParticipantId(id).value }.getOrNull() ?: return false
        val saved = getSharedPreferences("participant_selection", MODE_PRIVATE)
            .edit().putString("active_id", validId).commit()
        if (!saved) return false
        participantId = validId
        baseline = null
        warningMachine.resetSession()
        val baselineStatus = if (validId == "LEGACY") {
            "Unassigned legacy history is read-only. Select P01–P05 to record."
        } else when (val loaded = baselineStore.load(validId)) {
            is BaselineLoadResult.Loaded -> {
                baseline = loaded.record.baseline
                "Saved baseline: ${loaded.record.observationCount} samples"
            }
            is BaselineLoadResult.Outdated -> "Previous ${loaded.observationCount}-sample baseline needs recalibration"
            is BaselineLoadResult.Corrupt -> "Saved baseline could not be read: ${loaded.reason}"
            BaselineLoadResult.Missing -> "No baseline for $validId. Calibrate before recording."
        }
        val history = measurementStore.load(validId)
        uiState = uiState.copy(
            participantId = validId,
            baselineStatus = baselineStatus,
            history = history.orEmpty(),
            sessionResult = null,
            error = if (history == null) "Participant history could not be read; existing data was preserved" else null,
        )
        history?.let { WearMeasurementSender.sendHistory(this, it) }
        return history != null
    }

    fun clearSessionResult() { uiState = uiState.copy(sessionResult = null) }

    private lateinit var measurementStore: MeasurementStore
    private lateinit var sessionStore: SessionStore
    private lateinit var baselineStore: BaselineStore
    private var participantId = ParticipantId.DEFAULT.value
    private var baseline: WarningBaseline? = null
    private var calibrator: BaselineCalibrator? = null
    private val baselineWarmup = BaselineWarmup()
    private var lastStableMeasurement: Measurement? = null
    private val warningMachine = WarningStateMachine()
    private var lastEvaluationAtElapsed = 0L
    private var lastCalibrationAtElapsed = 0L
    private lateinit var feedbackStore: AlertFeedbackStore
    private lateinit var syncClient: WearSyncClient
    private var sessionId = UUID.randomUUID().toString()
    private var sessionStartedAtMillis = 0L
    private var heartRateTotal = 0L
    private var rmssdTotal = 0.0
    private var validSessionReadings = 0
    private var lastReading: SensorReading? = null
    private val telemetrySamples = mutableListOf<JSONObject>()
    private var lastTelemetrySampleAtElapsed = 0L
    private var telemetryBatchStartedAtElapsed = 0L
    private val timerHandler = Handler(Looper.getMainLooper())
    private val retryPendingEvents = object : Runnable {
        override fun run() {
            syncClient.flush()
            timerHandler.postDelayed(this, 30_000L)
        }
    }
    private var feedbackDeadlineMillis: Long? = null
    private var feedbackTimerEventId: String? = null
    private var feedbackTimerLevel = 0
    private var feedbackEventId = ""
    private var latestBaselineDeviation: Double? = null
    private var persistedSosActive = false
    // Keep a separate simulation record per participant; leave the old global record untouched.
    private val sosPreferences get() = getSharedPreferences("manual_sos_simulation:$participantId", MODE_PRIVATE)
    private val feedbackTimer = object : Runnable {
        override fun run() {
            val deadline = feedbackDeadlineMillis ?: return
            val seconds = ((deadline - System.currentTimeMillis() + 999) / 1000).toInt().coerceAtLeast(0)
            uiState = uiState.copy(feedbackSecondsRemaining = seconds)
            if (seconds > 0) {
                timerHandler.postDelayed(this, 1_000)
            } else {
                val eventId = feedbackTimerEventId.orEmpty()
                val level = feedbackTimerLevel
                val expiredAt = System.currentTimeMillis()
                if (level == 3 && persistedSosActive) {
                    if (!saveSosSimulationState("fallback_pending", "timeout", expiredAt)) {
                        timerHandler.postDelayed(this, 1_000L)
                        return
                    }
                }
                feedbackDeadlineMillis = null
                feedbackTimerEventId = null
                uiState = uiState.copy(feedbackPrompt = false, feedbackSecondsRemaining = 0)
                if (level == 3) {
                    finishSosFallback(eventId, expiredAt)
                    uiState = uiState.copy(sosFallbackTriggered = true)
                    showAlertNotification(3, fallbackTriggered = true)
                } else {
                    saveAndForwardFeedback(level, eventId, "timeout", expiredAt)
                    clearAlertNotification()
                }
                endForegroundIfIdle()
            }
        }
    }
    private fun onSensorReading(reading: SensorReading) {
        if (!uiState.isRecording) return
        lastReading = reading
        uiState = uiState.copy(
            heartRate = reading.heartRateBpm,
            rmssd = reading.rmssdMs,
            validIbiSampleCount = reading.validIbiSampleCount,
            skinTemperatureC = reading.skinTemperatureC,
            ambientTemperatureC = reading.ambientTemperatureC,
        )
        val now = SystemClock.elapsedRealtime()
        collectTelemetry(reading, now)

        if (calibrator == null) {
            val rmssd = reading.rmssdMs
            val heartRate = reading.heartRateBpm
            if (rmssd != null && rmssd > 0.0 && heartRate != null &&
                reading.validIbiSampleCount >= 10) {
                lastStableMeasurement = Measurement(reading.timestampMillis, heartRate, rmssd)
                uiState = uiState.copy(signalStatus = "Reading ready for History")
            } else {
                uiState = uiState.copy(signalStatus = if (lastStableMeasurement != null) {
                    "IBI signal lost; last stable reading available"
                } else {
                    "Waiting for stable IBI signal (10+ samples)"
                })
            }
        }

        val calibration = calibrator
        if (calibration != null) {
            val rmssd = reading.rmssdMs ?: return
            if (rmssd <= 0.0) {
                uiState = uiState.copy(baselineStatus = "Calibration waiting for RMSSD above 0 ms")
                return
            }
            val heartRate = reading.heartRateBpm ?: return
            if (reading.validIbiSampleCount < 10) return
            val warmup = baselineWarmup.observeUsable(now)
            if (warmup.restartedAfterGap) {
                calibration.reset()
                lastCalibrationAtElapsed = 0L
            }
            if (!warmup.ready) {
                uiState = uiState.copy(
                    baselineStatus = "Settling RMSSD: ${warmup.secondsRemaining}s; " +
                        "${calibration.collectedObservations}/${calibration.requiredObservations} samples",
                )
                return
            }
            if (lastCalibrationAtElapsed > 0L &&
                now - lastCalibrationAtElapsed < CALIBRATION_INTERVAL_MILLIS) return
            lastCalibrationAtElapsed = now
            val progress = calibration.add(BaselineObservation(
                rmssdMs = rmssd,
                heartRateBpm = heartRate.toDouble(),
                skinTemperatureC = reading.skinTemperatureC,
                ambientTemperatureC = reading.ambientTemperatureC,
            ))
            uiState = uiState.copy(
                isCalibrating = true,
                calibrationCount = progress.collected,
                calibrationTarget = progress.required,
                baselineStatus = "Calibrating: ${progress.collected}/${progress.required} accepted readings",
            )
            progress.completedBaseline?.let { completed ->
                val saved = baselineStore.save(StoredBaseline(
                    baseline = completed,
                    createdAtMillis = reading.timestampMillis,
                    observationCount = progress.collected,
                    participantId = participantId,
                ))
                if (saved) {
                    baseline = completed
                    calibrator = null
                    warningMachine.resetSession()
                    uiState = uiState.copy(
                        isCalibrating = false,
                        calibrationCount = progress.collected,
                        baselineStatus = "New baseline saved (${progress.collected} samples)",
                        signalStatus = "Baseline saved; live recording started",
                    )
                    sessionStartedAtMillis = reading.timestampMillis
                    heartRateTotal = 0L
                    rmssdTotal = 0.0
                    validSessionReadings = 0
                } else {
                    uiState = uiState.copy(error = "Could not save resting baseline; retry calibration")
                }
            }
            return
        }

        // Keep the countdown/fallback visible until the user dismisses the Level 3 simulation.
        // Telemetry above still records incoming readings during this period.
        if (uiState.warningLevel == 3) return
        val currentBaseline = baseline ?: return
        if (now - lastEvaluationAtElapsed < EVALUATION_INTERVAL_MILLIS) return
        if (lastEvaluationAtElapsed > 0L &&
            now - lastEvaluationAtElapsed > MAX_EVALUATION_GAP_MILLIS) {
            warningMachine.onInsufficientSignal()
        }
        lastEvaluationAtElapsed = now
        val rmssd = reading.rmssdMs
        val heartRate = reading.heartRateBpm
        if (rmssd == null || heartRate == null || reading.validIbiSampleCount < 10) {
            warningMachine.onInsufficientSignal()
            latestBaselineDeviation = null
            return
        }
        heartRateTotal += heartRate.toLong()
        rmssdTotal += rmssd
        validSessionReadings += 1
        val evaluation = warningMachine.evaluate(WarningSample(
            timestampMillis = reading.timestampMillis,
            rmssdMs = rmssd,
            heartRateBpm = heartRate.toDouble(),
            validIbiSampleCount = reading.validIbiSampleCount,
            skinTemperatureC = reading.skinTemperatureC,
            ambientTemperatureC = reading.ambientTemperatureC,
        ), currentBaseline)
        latestBaselineDeviation = evaluation.metrics?.rmssdDropPercent
        evaluation.transition?.let { transition ->
            val eventId = UUID.randomUUID().toString()
            recordTransition(transition, eventId)
            uiState = uiState.copy(
                warningLevel = transition.to.value,
                warningMessage = if (transition.to == WarningLevel.NORMAL) "" else
                    "Demo ${transition.to.name.lowercase()} deviation; this is not a diagnosis.",
            )
            if (transition.shouldNotifyUser) {
                vibrateForLevel(transition.to.value)
                startFeedbackPrompt(
                    level = transition.to.value,
                    eventId = eventId,
                    rmssd = rmssd,
                    skinTemperature = reading.skinTemperatureC,
                    deviationPercent = evaluation.metrics?.rmssdDropPercent,
                    timestamp = reading.timestampMillis,
                )
                if (transition.to == WarningLevel.SOS_SIMULATION) {
                    persistedSosActive = true
                    saveSosSimulationState("countdown")
                }
            }
        }
    }


    override fun onCreate() {
        super.onCreate()
        measurementStore = MeasurementStore(this)
        sessionStore = SessionStore(this)
        feedbackStore = AlertFeedbackStore(this)
        syncClient = WearSyncClient(this)
        baselineStore = BaselineStore(this)
        participantId = getSharedPreferences("participant_selection", MODE_PRIVATE)
            .getString("active_id", ParticipantId.DEFAULT.value)
            ?.let { if (it == "LEGACY") it else runCatching { ParticipantId(it).value }.getOrDefault(ParticipantId.DEFAULT.value) }
            ?: ParticipantId.DEFAULT.value
        uiState = uiState.copy(participantId = participantId)
        if (participantId == "LEGACY") {
            uiState = uiState.copy(baselineStatus = "Unassigned legacy history is read-only. Select P01–P05 to record.")
        }
        when (val loaded = if (participantId == "LEGACY") BaselineLoadResult.Missing else baselineStore.load(participantId)) {
            is BaselineLoadResult.Loaded -> {
                baseline = loaded.record.baseline
                uiState = uiState.copy(baselineStatus = "Saved baseline: ${loaded.record.observationCount} samples")
            }
            is BaselineLoadResult.Outdated -> uiState = uiState.copy(
                baselineStatus = "Previous ${loaded.observationCount}-sample baseline needs recalibration",
            )
            is BaselineLoadResult.Corrupt -> uiState = uiState.copy(error = "Saved baseline could not be read: ${loaded.reason}")
            BaselineLoadResult.Missing -> Unit
        }
        sensors = SamsungSensorController(
            context = this,
            onConnection = { status ->
                sensorConnected = status == "Connected"
                sensorConnectionRequested = sensorConnected
                if (!sensorConnected) {
                    pendingSensorAction = null
                    if (uiState.isRecording) flushTelemetry()
                    if (calibrator != null) {
                        calibrator = null
                        uiState = uiState.copy(isCalibrating = false, baselineStatus = "Calibration interrupted by sensor disconnection")
                    }
                }
                uiState = uiState.copy(connection = status, isRecording = sensors.isRecording)
                if (sensorConnected) {
                    val action = pendingSensorAction
                    pendingSensorAction = null
                    when (action) {
                        ACTION_START -> setRecording(true)
                        ACTION_CALIBRATE -> startCalibration()
                    }
                }
                endForegroundIfIdle()
            },
            onReading = ::onSensorReading,
            onError = { message ->
                if (uiState.isRecording && !sensors.isRecording) flushTelemetry()
                if (!sensors.isRecording && calibrator != null) {
                    calibrator = null
                    uiState = uiState.copy(isCalibrating = false, baselineStatus = "Calibration interrupted by sensor error")
                }
                uiState = uiState.copy(error = message, isRecording = sensors.isRecording)
                endForegroundIfIdle()
            },
        )
        val savedMeasurements = measurementStore.load(participantId)
        if (savedMeasurements == null) {
            uiState = uiState.copy(error = "Saved measurement history cannot be read; existing data was preserved")
        } else {
            uiState = uiState.copy(history = savedMeasurements)
            WearMeasurementSender.sendHistory(this, savedMeasurements)
        }

        restoreSosSimulation()

        retryPendingEvents.run()
    }

    override fun onBind(intent: Intent?): IBinder {
        if (persistedSosActive && uiState.feedbackPrompt && !foregroundActive) beginForeground(false)
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        if (action !in setOf(ACTION_START, ACTION_CALIBRATE, ACTION_MANUAL_SOS)) return START_NOT_STICKY
        if (uiState.warningLevel == 3) return START_NOT_STICKY
        if (!beginForeground(action != ACTION_MANUAL_SOS)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (action == ACTION_MANUAL_SOS) {
            sendManualSos()
        } else if (sensorConnected) {
            when (action) {
                ACTION_START -> setRecording(true)
                ACTION_CALIBRATE -> startCalibration()
            }
        } else {
            pendingSensorAction = action
            uiState = uiState.copy(connection = "Connecting to Samsung Health Sensor Service")
            if (!sensorConnectionRequested) {
                sensorConnectionRequested = true
                runCatching { sensors.connect() }.onFailure {
                    sensorConnectionRequested = false
                    pendingSensorAction = null
                    uiState = uiState.copy(error = "Could not connect to sensors: ${it.message}")
                }
            }
        }
        endForegroundIfIdle()
        return START_NOT_STICKY
    }

    fun stopRecording() {
        pendingSensorAction = null
        setRecording(false)
        if (calibrator != null) {
            calibrator = null
            uiState = uiState.copy(
                baselineStatus = if (baseline == null)
                    "Calibration interrupted. Start again while resting."
                else "Resting baseline ready; calibration interrupted.",
            )
        }
        endForegroundIfIdle()
    }

    fun dismissSos() {
        clearSosSimulation()
        endForegroundIfIdle()
    }

    fun respond(response: String) {
        if (!uiState.feedbackPrompt) return
        respondToFeedback(response)
        endForegroundIfIdle()
    }

    private fun beginForeground(requiresSensors: Boolean): Boolean {
        if (foregroundActive) return true
        val permission = if (Build.VERSION.SDK_INT >= 36)
            "android.permission.health.READ_HEART_RATE" else Manifest.permission.BODY_SENSORS
        if (requiresSensors && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            uiState = uiState.copy(error = "Heart-rate permission is required to record")
            return false
        }
        val channel = NotificationChannel(CHANNEL_ID, "Active measurement", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val launchIntent = Intent(this, MainActivity::class.java)
        val contentIntent = PendingIntent.getActivity(
            this, 0, launchIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.example.rmssdwatch.R.mipmap.ic_launcher)
            .setContentTitle("RMSSD Watch")
            .setContentText("Active measurement or SOS simulation")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .build()
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    if (requiresSensors) ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                    else ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foregroundActive = true
            true
        } catch (exception: Exception) {
            uiState = uiState.copy(error = "Could not keep measurement active: ${exception.message}")
            false
        }
    }

    private fun endForegroundIfIdle() {
        if (foregroundActive && pendingSensorAction == null && !uiState.isRecording &&
            !uiState.feedbackPrompt && (uiState.warningLevel != 3 || persistedSosActive)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundActive = false
            stopSelf()
        }
    }

    override fun onTimeout(startId: Int) {
        finishTimedOutShortService()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        if (fgsType == ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE) {
            finishTimedOutShortService()
        }
    }

    private fun finishTimedOutShortService() {
        if (persistedSosActive && uiState.feedbackPrompt) {
            feedbackDeadlineMillis = System.currentTimeMillis()
            feedbackTimer.run()
        }
        if (foregroundActive && !uiState.isRecording) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundActive = false
        }
        stopSelf()
    }

    /** Opens the watch's in-app feedback screen; it never contacts another person or service. */
    private fun showAlertNotification(level: Int, fallbackTriggered: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            uiState = uiState.copy(error = "Enable watch notifications to see alerts outside the app")
            return
        }
        val manager = getSystemService(NotificationManager::class.java)
        val prominent = level >= 2
        val channelId = if (prominent) ALERT_CHANNEL_ID else MILD_CHANNEL_ID
        val channel = NotificationChannel(
            channelId,
            if (prominent) "Prominent demo alerts" else "Mild demo alerts",
            if (prominent) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW,
        )
            .apply {
                setSound(null, null)
                enableVibration(false) // Haptic patterns are controlled by the warning level.
            }
        manager.createNotificationChannel(channel)
        val openApp = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val message = when {
            fallbackTriggered -> "Simulated fallback recorded. Tap to dismiss the demo."
            level == 3 -> "SOS simulation countdown. Tap to cancel or respond."
            else -> "Tap to answer the watch self-assessment prompt."
        }
        val notification = Notification.Builder(this, channelId)
            .setSmallIcon(com.example.rmssdwatch.R.mipmap.ic_launcher)
            .setContentTitle("RMSSD Watch demo alert - Level $level")
            .setContentText(message)
            .setContentIntent(openApp)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(level < 3)
            .build()
        runCatching {
            manager.cancel(ALERT_NOTIFICATION_ID)
            manager.notify(ALERT_NOTIFICATION_ID, notification)
        }
            .onFailure { uiState = uiState.copy(error = "Could not show watch alert: ${it.message}") }
    }

    private fun clearAlertNotification() {
        getSystemService(NotificationManager::class.java).cancel(ALERT_NOTIFICATION_ID)
    }

    private fun sendManualSos() {
        pendingSensorAction = null
        activateSimulatedSos("User started the manual SOS demonstration.")
        persistedSosActive = true
        saveSosSimulationState("countdown")
    }

    private fun stableSosEventId(kind: String): String = UUID.nameUUIDFromBytes(
        "${feedbackEventId}:$kind".toByteArray(Charsets.UTF_8),
    ).toString()

    private fun saveSosSimulationState(
        status: String,
        response: String? = null,
        responseTimestampMillis: Long = 0L,
    ): Boolean {
        val reading = lastReading
        val saved = sosPreferences.edit()
            .putString("status", status)
            .putString("session_id", sessionId)
            .putString("alert_event_id", feedbackEventId)
            .putString("response", response)
            .putLong("response_timestamp", responseTimestampMillis)
            .putBoolean("response_committed", false)
            .putLong("deadline", feedbackDeadlineMillis ?: 0L)
            .putLong("feedback_timestamp", uiState.feedbackTimestamp ?: 0L)
            .putString("feedback_rmssd", uiState.feedbackRmssd?.toString())
            .putString("feedback_skin_temperature", uiState.feedbackSkinTemperature?.toString())
            .putString("feedback_deviation", uiState.feedbackDeviationPercent?.toString())
            .putLong("reading_timestamp", reading?.timestampMillis ?: 0L)
            .putInt("reading_heart_rate", reading?.heartRateBpm ?: 0)
            .putString("reading_rmssd", reading?.rmssdMs?.toString())
            .putInt("reading_ibi_count", reading?.validIbiSampleCount ?: 0)
            .putString("reading_skin_temperature", reading?.skinTemperatureC?.toString())
            .putString("reading_ambient_temperature", reading?.ambientTemperatureC?.toString())
            .commit()
        if (!saved) uiState = uiState.copy(error = "Could not save the SOS simulation state")
        return saved
    }

    private fun restoreSosSimulation() {
        val status = sosPreferences.getString("status", null) ?: return
        val alertId = sosPreferences.getString("alert_event_id", null) ?: return
        val savedSessionId = sosPreferences.getString("session_id", null) ?: return
        persistedSosActive = true
        sessionId = savedSessionId
        feedbackEventId = alertId
        val readingTimestamp = sosPreferences.getLong("reading_timestamp", 0L)
        if (readingTimestamp > 0L) {
            lastReading = SensorReading(
                timestampMillis = readingTimestamp,
                heartRateBpm = sosPreferences.getInt("reading_heart_rate", 0).takeIf { it > 0 },
                rmssdMs = sosPreferences.getString("reading_rmssd", null)?.toDoubleOrNull(),
                validIbiSampleCount = sosPreferences.getInt("reading_ibi_count", 0),
                skinTemperatureC = sosPreferences.getString("reading_skin_temperature", null)?.toDoubleOrNull(),
                ambientTemperatureC = sosPreferences.getString("reading_ambient_temperature", null)?.toDoubleOrNull(),
            )
        }
        warningMachine.activateManualSos(System.currentTimeMillis())
        val countdown = status == "countdown"
        val deadline = sosPreferences.getLong("deadline", 0L)
        uiState = uiState.copy(
            warningLevel = 3,
            warningMessage = "SOS SIMULATION only - no one is contacted.",
            feedbackPrompt = countdown,
            feedbackLevel = 3,
            feedbackTimestamp = sosPreferences.getLong("feedback_timestamp", 0L)
                .takeIf { it > 0L } ?: if (countdown) deadline - FEEDBACK_TIMEOUT_SECONDS * 1_000L else null,
            feedbackRmssd = sosPreferences.getString("feedback_rmssd", null)?.toDoubleOrNull(),
            feedbackSkinTemperature = sosPreferences.getString("feedback_skin_temperature", null)?.toDoubleOrNull(),
            feedbackDeviationPercent = sosPreferences.getString("feedback_deviation", null)?.toDoubleOrNull(),
            feedbackSecondsRemaining = if (countdown)
                ((deadline - System.currentTimeMillis() + 999) / 1_000).toInt().coerceAtLeast(0)
            else 0,
            sosFallbackTriggered = status == "fallback" || status == "fallback_pending",
        )
        if (countdown) {
            feedbackTimerLevel = 3
            feedbackTimerEventId = alertId
            feedbackDeadlineMillis = deadline
            timerHandler.post(feedbackTimer)
            showAlertNotification(3)
        } else if (status == "fallback") {
            showAlertNotification(3, fallbackTriggered = true)
        } else if (status == "fallback_pending") {
            val expiredAt = sosPreferences.getLong("response_timestamp", 0L)
                .takeIf { it > 0L } ?: System.currentTimeMillis()
            finishSosFallback(alertId, expiredAt)
            showAlertNotification(3, fallbackTriggered = true)
        } else if (status == "responded") {
            val response = sosPreferences.getString("response", null)
            val responseAt = sosPreferences.getLong("response_timestamp", 0L)
            if (response != null && responseAt > 0L &&
                !sosPreferences.getBoolean("response_committed", false)) {
                if (saveAndForwardFeedback(3, alertId, response, responseAt)) {
                    markSosResponseCommitted()
                }
            }
        } else if (status == "dismissed") {
            completeSosDismissal(
                sosPreferences.getString("response", null),
                sosPreferences.getLong("response_timestamp", 0L).takeIf { it > 0L }
                    ?: System.currentTimeMillis(),
            )
        }
    }

    private fun activateSimulatedSos(reason: String) {
        val transition = warningMachine.activateManualSos(System.currentTimeMillis())
        val eventId = UUID.randomUUID().toString()
        recordTransition(transition, eventId)
        uiState = uiState.copy(
            warningLevel = 3,
            warningMessage = "SOS SIMULATION only — no one is contacted. $reason",
            sosFallbackTriggered = false,
        )
        vibrateForLevel(3)
        startFeedbackPrompt(
            level = 3,
            eventId = eventId,
            rmssd = uiState.rmssd,
            skinTemperature = uiState.skinTemperatureC,
            deviationPercent = latestBaselineDeviation,
            timestamp = System.currentTimeMillis(),
        )
    }

    private fun finishSosFallback(alertId: String, expiredAt: Long) {
        val feedbackSaved = saveAndForwardFeedback(3, alertId, "timeout", expiredAt)
        val fallback = baseEvent(
            if (persistedSosActive) stableSosEventId("fallback") else UUID.randomUUID().toString(),
            "sos_simulation", expiredAt, 3,
        ).put("state_transition", "level_3_countdown_expired")
            .put("related_alert_event_id", alertId)
        val fallbackSaved = enqueueEvent(fallback)
        if (persistedSosActive && feedbackSaved && fallbackSaved) {
            saveSosSimulationState("fallback")
        }
    }

    private fun clearSosSimulation() {
        val response = if (uiState.feedbackPrompt) "dismissed" else null
        val dismissedAt = System.currentTimeMillis()
        if (persistedSosActive &&
            !saveSosSimulationState("dismissed", response, dismissedAt)) return
        completeSosDismissal(response, dismissedAt)
    }

    private fun completeSosDismissal(response: String?, dismissedAt: Long) {
        val feedbackSaved = response == null ||
            saveAndForwardFeedback(3, feedbackEventId, response, dismissedAt)
        cancelFeedbackTimer()
        val transition = warningMachine.clearSosSimulation(dismissedAt)
        val transitionSaved = recordTransition(
            transition,
            if (persistedSosActive) stableSosEventId("dismiss") else UUID.randomUUID().toString(),
        )
        uiState = uiState.copy(
            warningLevel = 0, warningMessage = "", feedbackPrompt = false,
            feedbackSecondsRemaining = 0, sosFallbackTriggered = false,
        )
        if (persistedSosActive && feedbackSaved && transitionSaved) {
            if (sosPreferences.edit().clear().commit()) persistedSosActive = false
            else uiState = uiState.copy(error = "Could not clear the saved SOS simulation state")
        }
        clearAlertNotification()
    }

    private fun startFeedbackPrompt(
        level: Int,
        eventId: String,
        rmssd: Double?,
        skinTemperature: Double?,
        deviationPercent: Double?,
        timestamp: Long,
    ) {
        if (uiState.feedbackPrompt) saveAndForwardFeedback(uiState.feedbackLevel, feedbackEventId, "superseded")
        cancelFeedbackTimer()
        feedbackEventId = eventId
        uiState = uiState.copy(
            feedbackPrompt = true,
            feedbackLevel = level,
            feedbackSecondsRemaining = FEEDBACK_TIMEOUT_SECONDS,
            feedbackRmssd = rmssd,
            feedbackSkinTemperature = skinTemperature,
            feedbackDeviationPercent = deviationPercent,
            feedbackTimestamp = timestamp,
            sosFallbackTriggered = false,
        )
        feedbackTimerLevel = level
        feedbackTimerEventId = eventId
        feedbackDeadlineMillis = System.currentTimeMillis() + FEEDBACK_TIMEOUT_SECONDS * 1_000L
        timerHandler.post(feedbackTimer)
        showAlertNotification(level)
    }

    private fun respondToFeedback(response: String) {
        val responseAt = System.currentTimeMillis()
        if (persistedSosActive &&
            !saveSosSimulationState("responded", response, responseAt)) return
        val recorded = saveAndForwardFeedback(uiState.feedbackLevel, feedbackEventId, response, responseAt)
        if (persistedSosActive && recorded) markSosResponseCommitted()
        cancelFeedbackTimer()
        uiState = uiState.copy(feedbackPrompt = false, feedbackSecondsRemaining = 0)
        clearAlertNotification()
    }

    private fun markSosResponseCommitted() {
        if (!sosPreferences.edit().putBoolean("response_committed", true).commit()) {
            uiState = uiState.copy(error = "Could not mark the SOS response as saved")
        }
    }

    private fun cancelFeedbackTimer() {
        timerHandler.removeCallbacks(feedbackTimer)
        feedbackDeadlineMillis = null
        feedbackTimerEventId = null
    }

    private fun saveAndForwardFeedback(
        level: Int,
        eventId: String,
        response: String,
        responseTimestampMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val event = JSONObject()
            .put("participant_id", participantId)
            .put("timestamp", uiState.feedbackTimestamp ?: System.currentTimeMillis())
            .put("response_timestamp", responseTimestampMillis)
            .put("warning_level", level)
            .put("rmssd_ms", uiState.feedbackRmssd ?: uiState.rmssd ?: JSONObject.NULL)
            .put("skin_temperature_c", uiState.feedbackSkinTemperature ?: uiState.skinTemperatureC ?: JSONObject.NULL)
            .put("ambient_temperature_c", uiState.ambientTemperatureC ?: JSONObject.NULL)
            .put("baseline_deviation_percent", uiState.feedbackDeviationPercent ?: JSONObject.NULL)
            .put("user_response", response)
            .put("event_id", eventId)
        val feedbackSaved = feedbackStore.append(event)
        if (!feedbackSaved) {
            uiState = uiState.copy(error = "Feedback history cannot be saved; existing data was preserved")
        }
        val responseId = if (persistedSosActive) stableSosEventId("feedback:$response")
        else UUID.randomUUID().toString()
        val responseEvent = baseEvent(responseId, "feedback", responseTimestampMillis, level)
            .put("state_transition", "feedback")
            .put("user_response", response)
            .put("response_timestamp", responseTimestampMillis)
            .put("related_alert_event_id", eventId)
        return enqueueEvent(responseEvent) && feedbackSaved
    }

    private fun recordTransition(transition: WarningTransition, eventId: String): Boolean {
        val event = baseEvent(eventId, "transition", transition.timestampMillis, transition.to.value)
            .put("state_transition", "${transition.from.name}->${transition.to.name}")
            .put("warning_reason", transition.reason.name)
            .put("prompt_requested", transition.shouldNotifyUser)
        return enqueueEvent(event)
    }

    private fun baseEvent(eventId: String, type: String, timestamp: Long, level: Int): JSONObject {
        val reading = lastReading
        val currentBaseline = baseline
        return JSONObject()
            .put("session_id", sessionId)
            .put("participant_id", participantId)
            .put("event_id", eventId)
            .put("event_type", type)
            .put("timestamp", timestamp)
            .put("warning_level", level)
            .put("rmssd_ms", reading?.rmssdMs ?: JSONObject.NULL)
            .put("heart_rate_bpm", reading?.heartRateBpm ?: JSONObject.NULL)
            .put("baseline_rmssd_ms", currentBaseline?.rmssdMs ?: JSONObject.NULL)
            .put("baseline_heart_rate_bpm", currentBaseline?.heartRateBpm ?: JSONObject.NULL)
            .put("baseline_skin_temperature_c", currentBaseline?.skinTemperatureC ?: JSONObject.NULL)
            .put("baseline_ambient_temperature_c", currentBaseline?.ambientTemperatureC ?: JSONObject.NULL)
            .put("valid_ibi_sample_count", reading?.validIbiSampleCount ?: 0)
            .put("skin_temperature_c", reading?.skinTemperatureC ?: JSONObject.NULL)
            .put("ambient_temperature_c", reading?.ambientTemperatureC ?: JSONObject.NULL)
            .put("user_response", JSONObject.NULL)
            .put("response_timestamp", JSONObject.NULL)
            .put("related_alert_event_id", JSONObject.NULL)
    }

    private fun enqueueEvent(event: JSONObject): Boolean {
        val saved = syncClient.enqueue(event)
        if (!saved) {
            uiState = uiState.copy(error = "Event outbox is full or unavailable; export data before continuing")
        }
        return saved
    }

    private fun collectTelemetry(reading: SensorReading, now: Long) {
        if (lastTelemetrySampleAtElapsed != 0L && now - lastTelemetrySampleAtElapsed < 5_000L) return
        lastTelemetrySampleAtElapsed = now
        if (telemetrySamples.size >= MAX_TELEMETRY_BATCH_SAMPLES) {
            flushTelemetry()
            // Keep the unsent batch intact and bounded; future snapshots are skipped until
            // storage becomes available. Alerts remain independently enqueueable.
            if (telemetrySamples.size >= MAX_TELEMETRY_BATCH_SAMPLES) return
            telemetryBatchStartedAtElapsed = now
        }
        telemetrySamples += JSONObject()
            .put("timestamp", reading.timestampMillis)
            .put("rmssd_ms", reading.rmssdMs ?: JSONObject.NULL)
            .put("heart_rate_bpm", reading.heartRateBpm ?: JSONObject.NULL)
            .put("valid_ibi_sample_count", reading.validIbiSampleCount)
            .put("skin_temperature_c", reading.skinTemperatureC ?: JSONObject.NULL)
            .put("ambient_temperature_c", reading.ambientTemperatureC ?: JSONObject.NULL)
        if (now - telemetryBatchStartedAtElapsed >= 20_000L ||
            telemetrySamples.size >= MAX_TELEMETRY_BATCH_SAMPLES) {
            flushTelemetry()
            telemetryBatchStartedAtElapsed = now
        }
    }

    private fun flushTelemetry() {
        if (telemetrySamples.isEmpty()) return
        val event = baseEvent(
            UUID.randomUUID().toString(), "telemetry_batch",
            telemetrySamples.last().getLong("timestamp"), uiState.warningLevel,
        ).put("state_transition", "none")
            .put("samples", JSONArray().also { array -> telemetrySamples.forEach(array::put) })
        if (syncClient.enqueue(event)) {
            telemetrySamples.clear()
        } else {
            uiState = uiState.copy(error = "Telemetry outbox is full; local batch cannot be saved")
        }
    }

    private fun vibrateForLevel(level: Int) {
        val vibrator = getSystemService(Vibrator::class.java) ?: return
        val pattern = when (level) {
            1 -> longArrayOf(0, 120)
            2 -> longArrayOf(0, 250, 120, 250)
            else -> longArrayOf(0, 350, 150, 350, 150, 350)
        }
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
    }

    private fun setRecording(recording: Boolean) {
        if (recording) {
            if (uiState.isRecording) return
            if (uiState.feedbackPrompt && uiState.feedbackLevel != 3) {
                saveAndForwardFeedback(uiState.feedbackLevel, feedbackEventId, "superseded")
                cancelFeedbackTimer()
                uiState = uiState.copy(feedbackPrompt = false, feedbackSecondsRemaining = 0)
                clearAlertNotification()
            }
            val permission = if (Build.VERSION.SDK_INT >= 36)
                "android.permission.health.READ_HEART_RATE" else Manifest.permission.BODY_SENSORS
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                uiState = uiState.copy(error = "Heart-rate permission is required to record")
                return
            }
            if (telemetrySamples.isNotEmpty()) {
                flushTelemetry()
                if (telemetrySamples.isNotEmpty()) return
            }
            warningMachine.resetSession()
            sessionId = UUID.randomUUID().toString()
            lastReading = null
            lastStableMeasurement = null
            lastTelemetrySampleAtElapsed = 0L
            telemetryBatchStartedAtElapsed = SystemClock.elapsedRealtime()
            lastEvaluationAtElapsed = 0L
            lastCalibrationAtElapsed = 0L
            if (sensors.start()) uiState = uiState.copy(
                isRecording = true, error = null, heartRate = null, rmssd = null,
                isCalibrating = calibrator != null,
                calibrationCount = calibrator?.collectedObservations ?: 0,
                sessionResult = null,
                validIbiSampleCount = 0, skinTemperatureC = null, ambientTemperatureC = null,
                signalStatus = if (calibrator == null)
                    "Waiting for stable IBI signal (10+ samples)" else "Calibrating resting baseline",
                warningLevel = 0, warningMessage = "",
            )
        } else {
            if (uiState.isRecording) flushTelemetry()
            val measurement = lastStableMeasurement
            if (uiState.isRecording && calibrator == null) {
                var measurementSaved = true
                if (measurement != null) {
                    val taggedMeasurement = measurement.copy(participantId = participantId, sessionId = sessionId)
                    val saved = measurementStore.save(taggedMeasurement, participantId)
                    if (saved == null) {
                        measurementSaved = false
                        uiState = uiState.copy(error = "Measurement history cannot be saved; existing data was preserved")
                    } else {
                        uiState = uiState.copy(history = saved, signalStatus = "Session saved to History")
                        WearMeasurementSender.sendHistory(this, saved)
                    }
                } else {
                    uiState = uiState.copy(signalStatus = "No stable RMSSD reading in this session")
                }
                val now = System.currentTimeMillis()
                val startedAt = sessionStartedAtMillis.takeIf { it > 0L } ?: now
                val summary = SessionSummary(
                    participantId = participantId,
                    sessionId = sessionId,
                    startedAtMillis = startedAt,
                    endedAtMillis = now.coerceAtLeast(startedAt),
                    averageHeartRateBpm = if (validSessionReadings > 0) heartRateTotal.toDouble() / validSessionReadings else null,
                    averageRmssdMs = if (validSessionReadings > 0) rmssdTotal / validSessionReadings else null,
                    validReadingCount = validSessionReadings,
                )
                val summarySaved = sessionStore.append(summary)
                if (measurementSaved && summarySaved) uiState = uiState.copy(sessionResult = summary)
                else if (!summarySaved) uiState = uiState.copy(error = "Could not save session summary; existing data was preserved")
            }
            sensors.stop()
            calibrator = null
            uiState = uiState.copy(isRecording = false, isCalibrating = false)
        }
    }

    private fun startCalibration() {
        if (participantId == "LEGACY") {
            uiState = uiState.copy(error = "Select a participant before recording")
            return
        }
        if (uiState.warningLevel == 3) return
        if (uiState.feedbackPrompt) {
            saveAndForwardFeedback(uiState.feedbackLevel, feedbackEventId, "superseded")
            cancelFeedbackTimer()
            uiState = uiState.copy(feedbackPrompt = false, feedbackSecondsRemaining = 0)
            clearAlertNotification()
        }
        calibrator = BaselineCalibrator()
        baselineWarmup.reset()
        warningMachine.resetSession()
        lastCalibrationAtElapsed = 0L
        uiState = uiState.copy(
            isCalibrating = true,
            calibrationCount = 0,
            sessionResult = null,
            baselineStatus = "Calibrating: 0/${calibrator?.requiredObservations} samples",
            warningLevel = 0, warningMessage = "",
        )
        if (!uiState.isRecording) setRecording(true)
        if (!uiState.isRecording) {
            calibrator = null
            uiState = uiState.copy(isCalibrating = false, baselineStatus = "Calibration could not start; check sensor connection and permission")
        }
    }


    override fun onDestroy() {
        timerHandler.removeCallbacks(feedbackTimer)
        timerHandler.removeCallbacks(retryPendingEvents)
        if (telemetrySamples.isNotEmpty()) flushTelemetry()
        sensors.close()
        if (!persistedSosActive) clearAlertNotification()
        observers.clear()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.rmssdwatch.action.START_RECORDING"
        const val ACTION_CALIBRATE = "com.example.rmssdwatch.action.START_CALIBRATION"
        const val ACTION_MANUAL_SOS = "com.example.rmssdwatch.action.MANUAL_SOS"
        private const val CHANNEL_ID = "active_measurement"
        private const val ALERT_CHANNEL_ID = "biofeedback_demo_alerts"
        private const val MILD_CHANNEL_ID = "mild_demo_alerts"
        private const val NOTIFICATION_ID = 1001
        private const val ALERT_NOTIFICATION_ID = 1002
    }
}

private const val FEEDBACK_TIMEOUT_SECONDS = 30
private const val MAX_TELEMETRY_BATCH_SAMPLES = 5
private const val EVALUATION_INTERVAL_MILLIS = 10_000L
private const val CALIBRATION_INTERVAL_MILLIS = 1_000L
private const val MAX_EVALUATION_GAP_MILLIS = EVALUATION_INTERVAL_MILLIS * 2
