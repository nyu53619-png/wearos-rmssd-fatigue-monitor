package com.example.rmssdwatch.presentation

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.os.VibrationEffect
import android.os.Vibrator
import com.example.rmssdwatch.health.AlertFeedbackStore
import com.example.rmssdwatch.health.BaselineCalibrator
import com.example.rmssdwatch.health.BaselineLoadResult
import com.example.rmssdwatch.health.BaselineObservation
import com.example.rmssdwatch.health.BaselineStore
import com.example.rmssdwatch.health.BaselineVersionRules
import com.example.rmssdwatch.health.BaselineRecalibrationRules
import com.example.rmssdwatch.health.SosSimulationRules
import com.example.rmssdwatch.health.BaselineWarmup
import com.example.rmssdwatch.health.Measurement
import com.example.rmssdwatch.health.MeasurementStore
import com.example.rmssdwatch.health.ParticipantId
import com.example.rmssdwatch.health.ParticipantRegistry
import com.example.rmssdwatch.health.ParticipantRegistryRules
import com.example.rmssdwatch.health.ResearchDemoSession
import com.example.rmssdwatch.health.WarningHapticPattern
import com.example.rmssdwatch.health.DeletedSessionStore
import com.example.rmssdwatch.health.SessionStore
import com.example.rmssdwatch.health.SessionDeletionSender
import com.example.rmssdwatch.health.SessionSummary
import com.example.rmssdwatch.health.SamsungSensorController
import com.example.rmssdwatch.health.SensorReading
import com.example.rmssdwatch.health.StoredBaseline
import com.example.rmssdwatch.health.WarningBaseline
import com.example.rmssdwatch.health.WarningLevel
import com.example.rmssdwatch.health.WarningSample
import com.example.rmssdwatch.health.WarningStateMachine
import com.example.rmssdwatch.health.WarningTransition
import com.example.rmssdwatch.health.WarningTriggerSource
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
            if (value.calibrationCount != field.calibrationCount) {
                Log.i("RmssdCalibrationDiag", "uiProgress=${value.calibrationCount}/${value.calibrationTarget} observers=${observers.size}")
            }
            field = value
            observers.toList().forEach { it(value) }
        }

    private var diagnosticReadings = 0
    private var diagnosticNoRmssd = 0
    private var diagnosticNonpositiveRmssd = 0
    private var diagnosticNoHr = 0
    private var diagnosticUnderTenIbi = 0
    private var diagnosticWarmup = 0
    private var diagnosticInterval = 0
    private var diagnosticAccepted = 0
    private var lastCalibrationDiagnosticAt = 0L

    private fun logCalibrationDiagnostics(now: Long, reason: String, validIbi: Int) {
        if (lastCalibrationDiagnosticAt != 0L && now - lastCalibrationDiagnosticAt < 10_000L) return
        lastCalibrationDiagnosticAt = now
        Log.i("RmssdCalibrationDiag", "readings=$diagnosticReadings noRmssd=$diagnosticNoRmssd " +
            "nonpositiveRmssd=$diagnosticNonpositiveRmssd noHr=$diagnosticNoHr " +
            "underTenIbi=$diagnosticUnderTenIbi warmup=$diagnosticWarmup " +
            "interval=$diagnosticInterval accepted=$diagnosticAccepted " +
            "windowValid=$validIbi/10 progress=${uiState.calibrationCount}/${uiState.calibrationTarget} " +
            "lastGate=$reason observers=${observers.size}")
    }

    fun observe(observer: (HealthUiState) -> Unit) {
        observers += observer
        observer(uiState)
    }

    fun removeObserver(observer: (HealthUiState) -> Unit) {
        observers -= observer
    }

    fun currentState(): HealthUiState = uiState

    /** Runs synthetic warning windows without starting or changing sensor recording. */
    fun startResearchDemo(level: Int): Boolean {
        if (!isDebugBuild()) return false
        if (uiState.isCalibrating || uiState.isRecording || uiState.feedbackPrompt ||
            uiState.warningLevel != 0 || persistedSosActive) return false
        researchDemoSession.cleanup()
        val alert = researchDemoSession.run(level, System.currentTimeMillis()) ?: return false
        researchDemoActive = true
        uiState = uiState.copy(
            isResearchDemo = true,
            warningLevel = alert.level,
            warningMessage = "DEMO — SIMULATED DATA",
            rmssd = alert.rmssdMs,
            heartRate = null,
            validIbiSampleCount = 10,
            error = null,
        )
        startFeedbackPrompt(
            level = alert.level,
            eventId = "research-demo-${UUID.randomUUID()}",
            rmssd = alert.rmssdMs,
            skinTemperature = null,
            deviationPercent = alert.deviationPercent,
            timestamp = alert.timestampMillis,
        )
        return true
    }

    fun selectParticipant(id: String): Boolean {
        if (!ParticipantRegistryRules.canSwitch(uiState.isRecording, uiState.feedbackPrompt, uiState.warningLevel == 3)) return false
        val validId = if (id == "LEGACY") id else
            runCatching { ParticipantId(id).value }.getOrNull() ?: return false
        if (validId != "LEGACY" && validId !in (participantRegistry.ids() ?: emptyList())) return false
        val saved = getSharedPreferences("participant_selection", MODE_PRIVATE)
            .edit().putString("active_id", validId).commit()
        if (!saved) return false
        participantId = validId
        if (validId != "LEGACY") cleanupDeletedSessions(validId)
        baseline = null
        activeBaselineRecord = null
        sessionBaseline = null
        warningMachine.resetSession()
        warningTriggerSource = WarningTriggerSource.LIVE_SENSOR
        val baselineStatus = if (validId == "LEGACY") {
            "Unassigned legacy history is read-only. Select P01–P05 to record."
        } else when (val loaded = baselineStore.load(validId)) {
            is BaselineLoadResult.Loaded -> {
                baseline = loaded.record.baseline
                activeBaselineRecord = loaded.record
                "Saved baseline: ${loaded.record.observationCount} samples"
            }
            is BaselineLoadResult.Outdated -> "Previous ${loaded.observationCount}-sample baseline needs recalibration"
            is BaselineLoadResult.Corrupt -> "Saved baseline could not be read: ${loaded.reason}"
            BaselineLoadResult.Missing -> "No baseline for $validId. Calibrate before recording."
        }
        val history = measurementStore.load(validId)
        uiState = uiState.copy(
            participantId = validId,
            isParticipantConfirmed = false,
            baselineStatus = baselineStatus,
            hasValidBaseline = baseline != null,
            baselineVersionId = activeBaselineRecord?.versionId?.takeUnless { it == "legacy" },
            history = history.orEmpty(),
            sessions = if (validId == "LEGACY") emptyList() else sessionStore.load(validId).orEmpty(),
            sessionResult = null,
            error = if (history == null) "Participant history could not be read; existing data was preserved" else null,
        )
        history?.let { WearMeasurementSender.sendHistory(this, it) }
        return history != null
    }

    fun clearSessionResult() { uiState = uiState.copy(sessionResult = null) }

    fun requireParticipantConfirmation() {
        if (!uiState.isRecording && !uiState.feedbackPrompt && uiState.warningLevel != 3)
            uiState = uiState.copy(isParticipantConfirmed = false)
    }

    fun confirmParticipant(): Boolean {
        if (!ParticipantRegistryRules.canRecord(participantId, true, participantRegistry.ids() ?: emptyList())) return false
        uiState = uiState.copy(isParticipantConfirmed = true, error = null)
        return true
    }

    fun addParticipant(raw: String): Boolean {
        if (uiState.isRecording || uiState.feedbackPrompt || uiState.warningLevel == 3) return false
        val id = participantRegistry.add(raw)
        if (id == null) {
            uiState = uiState.copy(error = "Invalid, duplicate, or retired ID (1-10 letters, digits, _)")
            return false
        }
        uiState = uiState.copy(participantIds = participantRegistry.ids().orEmpty(), error = null)
        return selectParticipant(id)
    }

    fun retireParticipant(id: String): Boolean {
        if (uiState.isRecording || uiState.feedbackPrompt || uiState.warningLevel == 3) return false
        if (!participantRegistry.retire(id)) {
            uiState = uiState.copy(error = "Keep at least one participant; data was preserved")
            return false
        }
        uiState = uiState.copy(participantIds = participantRegistry.ids().orEmpty())
        if (participantId == id) selectParticipant(uiState.participantIds.first())
        return true
    }

    fun deleteSession(id: String): Boolean {
        if (uiState.isRecording || uiState.feedbackPrompt || uiState.warningLevel == 3 || !uiState.isParticipantConfirmed) return false
        if (uiState.sessions.none { it.sessionId == id && it.participantId == participantId }) return false
        if (!deletedSessions.mark(participantId, id)) return false
        SessionDeletionSender.send(this, participantId, id)
        val cleaned = cleanupDeletedSession(participantId, id)
        uiState = uiState.copy(
            history = measurementStore.load(participantId).orEmpty(),
            sessions = sessionStore.load(participantId).orEmpty(),
            sessionResult = uiState.sessionResult?.takeUnless { it.sessionId == id },
            error = if (!cleaned) "Session hidden; cleanup will retry on next app start" else null,
        )
        return cleaned
    }

    private fun cleanupDeletedSessions(id: String) {
        deletedSessions.ids(id)?.forEach { cleanupDeletedSession(id, it) }
    }

    private fun cleanupDeletedSession(id: String, session: String): Boolean {
        val measurements = measurementStore.removeSession(id, session) != null
        val feedback = feedbackStore.removeSession(id, session)
        val summary = sessionStore.removeSession(id, session)
        val pendingEvents = com.example.rmssdwatch.sync.EventOutbox(this).removeSession(id, session)
        return measurements && feedback && summary && pendingEvents
    }

    private lateinit var measurementStore: MeasurementStore
    private lateinit var sessionStore: SessionStore
    private lateinit var baselineStore: BaselineStore
    private lateinit var participantRegistry: ParticipantRegistry
    private lateinit var deletedSessions: DeletedSessionStore
    private var participantId = ParticipantId.DEFAULT.value
    private var baseline: WarningBaseline? = null
    private var activeBaselineRecord: StoredBaseline? = null
    private var sessionBaseline: StoredBaseline? = null
    private var warningTriggerSource = WarningTriggerSource.LIVE_SENSOR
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
    private var pausedAtMillis = 0L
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
    private val researchDemoSession = ResearchDemoSession(::vibrateForLevel)
    private var researchDemoActive = false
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
                } else if (researchDemoActive) {
                    researchDemoSession.recordTimeout(expiredAt)
                    finishResearchDemo()
                } else {
                    saveAndForwardFeedback(level, eventId, "timeout", expiredAt)
                    clearAlertNotification()
                }
                endForegroundIfIdle()
            }
        }
    }
    private fun onSensorReading(reading: SensorReading) {
        if (!uiState.isRecording || uiState.isPaused) return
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
            diagnosticReadings++
            val rmssd = reading.rmssdMs ?: run {
                diagnosticNoRmssd++
                logCalibrationDiagnostics(now, "no_rmssd", reading.validIbiSampleCount)
                return
            }
            if (rmssd <= 0.0) {
                diagnosticNonpositiveRmssd++
                uiState = uiState.copy(baselineStatus = "Calibration waiting for RMSSD above 0 ms")
                logCalibrationDiagnostics(now, "nonpositive_rmssd", reading.validIbiSampleCount)
                return
            }
            val heartRate = reading.heartRateBpm ?: run {
                diagnosticNoHr++
                logCalibrationDiagnostics(now, "no_hr", reading.validIbiSampleCount)
                return
            }
            if (reading.validIbiSampleCount < 10) {
                diagnosticUnderTenIbi++
                logCalibrationDiagnostics(now, "under_ten_ibi", reading.validIbiSampleCount)
                return
            }
            val warmup = baselineWarmup.observeUsable(now)
            if (warmup.restartedAfterGap) {
                calibration.reset()
                lastCalibrationAtElapsed = 0L
            }
            if (!warmup.ready) {
                diagnosticWarmup++
                uiState = uiState.copy(
                    baselineStatus = "Settling RMSSD: ${warmup.secondsRemaining}s; " +
                        "${calibration.collectedObservations}/${calibration.requiredObservations} samples",
                )
                logCalibrationDiagnostics(now, "warmup", reading.validIbiSampleCount)
                return
            }
            if (lastCalibrationAtElapsed > 0L &&
                now - lastCalibrationAtElapsed < CALIBRATION_INTERVAL_MILLIS) {
                diagnosticInterval++
                logCalibrationDiagnostics(now, "interval", reading.validIbiSampleCount)
                return
            }
            lastCalibrationAtElapsed = now
            val progress = calibration.add(BaselineObservation(
                rmssdMs = rmssd,
                heartRateBpm = heartRate.toDouble(),
                skinTemperatureC = reading.skinTemperatureC,
                ambientTemperatureC = reading.ambientTemperatureC,
            ))
            diagnosticAccepted++
            uiState = uiState.copy(
                isCalibrating = true,
                calibrationCount = progress.collected,
                calibrationTarget = progress.required,
                baselineStatus = "Calibrating: ${progress.collected}/${progress.required} accepted readings",
            )
            logCalibrationDiagnostics(now, "accepted", reading.validIbiSampleCount)
            progress.completedBaseline?.let { completed ->
                val saved = baselineStore.saveVersion(StoredBaseline(
                    baseline = completed,
                    createdAtMillis = reading.timestampMillis,
                    observationCount = progress.collected,
                    participantId = participantId,
                ))
                if (BaselineRecalibrationRules.shouldActivateNewBaseline(
                        progress.collected, progress.required, saved != null) && saved != null) {
                    baseline = completed
                    activeBaselineRecord = saved
                    sessionBaseline = saved
                    calibrator = null
                    warningMachine.resetSession()
                    uiState = uiState.copy(
                        isCalibrating = false,
                        calibrationCount = progress.collected,
                        hasValidBaseline = true,
                        baselineVersionId = saved.versionId,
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
            warningTriggerSource = transition.source
            val eventId = UUID.randomUUID().toString()
            recordTransition(transition, eventId)
            uiState = uiState.copy(
                warningLevel = transition.to.value,
                warningMessage = if (transition.to == WarningLevel.NORMAL) "" else
                    "Research prototype alert; not a medical device.",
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
                    saveSosSimulationState("countdown", source = WarningTriggerSource.LIVE_SENSOR)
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
        participantRegistry = ParticipantRegistry(this)
        deletedSessions = DeletedSessionStore(this)
        participantId = getSharedPreferences("participant_selection", MODE_PRIVATE)
            .getString("active_id", ParticipantId.DEFAULT.value)
            ?.let { if (it == "LEGACY") it else runCatching { ParticipantId(it).value }.getOrDefault(ParticipantId.DEFAULT.value) }
            ?: ParticipantId.DEFAULT.value
        val activeIds = participantRegistry.ids().orEmpty()
        if (participantId != "LEGACY" && participantId !in activeIds) participantId = activeIds.firstOrNull() ?: "LEGACY"
        activeIds.forEach(::cleanupDeletedSessions)
        uiState = uiState.copy(participantId = participantId, participantIds = activeIds,
            researchDemoAvailable = isDebugBuild(),
            sessions = if (participantId == "LEGACY") emptyList() else sessionStore.load(participantId).orEmpty())
        if (participantId == "LEGACY") {
            uiState = uiState.copy(baselineStatus = "Unassigned legacy history is read-only. Select P01–P05 to record.")
        }
        when (val loaded = if (participantId == "LEGACY") BaselineLoadResult.Missing else baselineStore.load(participantId)) {
            is BaselineLoadResult.Loaded -> {
                baseline = loaded.record.baseline
                activeBaselineRecord = loaded.record
                uiState = uiState.copy(baselineStatus = "Saved baseline: ${loaded.record.observationCount} samples")
                uiState = uiState.copy(hasValidBaseline = true, baselineVersionId = loaded.record.versionId.takeUnless { it == "legacy" })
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

    /** Pauses evaluation and aggregation while keeping the sensor connection and session alive. */
    fun togglePause() {
        if (!uiState.isRecording || calibrator != null || uiState.feedbackPrompt || uiState.warningLevel == 3) return
        val pausing = !uiState.isPaused
        if (pausing) {
            pausedAtMillis = System.currentTimeMillis()
        } else if (pausedAtMillis > 0L) {
            sessionStartedAtMillis += (System.currentTimeMillis() - pausedAtMillis).coerceAtLeast(0L)
            pausedAtMillis = 0L
        }
        uiState = uiState.copy(isPaused = pausing, error = null)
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

    private fun isDebugBuild(): Boolean = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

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
            .setContentTitle(if (level == 3) "Research prototype - Level 3 $warningTriggerSource"
                else "RMSSD Watch biofeedback - Level $level")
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
        if (uiState.isRecording || uiState.isCalibrating || uiState.feedbackPrompt || uiState.warningLevel != 0) return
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
        source: WarningTriggerSource = warningTriggerSource,
    ): Boolean {
        val reading = lastReading
        val saved = sosPreferences.edit()
            .putString("status", status)
            .putString("trigger_source", source.name)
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
        val source = SosSimulationRules.restoreSource(sosPreferences.getString("trigger_source", null))
        warningTriggerSource = source
        warningMachine.restoreSosSimulation(source)
        val countdown = status == "countdown"
        val deadline = sosPreferences.getLong("deadline", 0L)
        uiState = uiState.copy(
            warningLevel = 3,
            warningMessage = if (source == WarningTriggerSource.DEMO_MANUAL)
                "DEMO_MANUAL — simulated only; no one is contacted."
            else "LIVE_SENSOR — research prototype simulation only; no one is contacted.",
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
        warningTriggerSource = WarningTriggerSource.DEMO_MANUAL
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
            SosSimulationRules.FALLBACK_EVENT_TYPE, expiredAt, 3,
        ).put("state_transition", "level_3_countdown_expired")
            .put("trigger_source", warningTriggerSource.name)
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
        if (researchDemoActive) {
            researchDemoSession.recordFeedback(
                response = if (response == "Not really") "Not well" else response,
                timestampMillis = responseAt,
            )
            finishResearchDemo()
            return
        }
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

    private fun finishResearchDemo() {
        cancelFeedbackTimer()
        researchDemoActive = false
        researchDemoSession.cleanup()
        uiState = uiState.copy(
            isResearchDemo = false,
            warningLevel = 0,
            warningMessage = "",
            feedbackPrompt = false,
            feedbackLevel = 0,
            feedbackSecondsRemaining = 0,
            feedbackRmssd = null,
            feedbackSkinTemperature = null,
            feedbackDeviationPercent = null,
            feedbackTimestamp = null,
            rmssd = null,
            heartRate = null,
            validIbiSampleCount = 0,
        )
        clearAlertNotification()
    }

    private fun saveAndForwardFeedback(
        level: Int,
        eventId: String,
        response: String,
        responseTimestampMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val event = JSONObject()
            .put("participant_id", participantId)
            .put("session_id", sessionId)
            .put("timestamp", uiState.feedbackTimestamp ?: System.currentTimeMillis())
            .put("response_timestamp", responseTimestampMillis)
            .put("warning_level", level)
            .put("trigger_source", warningTriggerSource.name)
            .put("is_simulated", warningTriggerSource == WarningTriggerSource.DEMO_MANUAL)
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
            .put("trigger_source", transition.source.name)
            .put("is_simulated", transition.source == WarningTriggerSource.DEMO_MANUAL)
            .put("prompt_requested", transition.shouldNotifyUser)
        return enqueueEvent(event)
    }

    private fun baseEvent(eventId: String, type: String, timestamp: Long, level: Int): JSONObject {
        val reading = lastReading
        val currentBaseline = sessionBaseline?.baseline ?: baseline
        val baselineRecord = sessionBaseline ?: activeBaselineRecord
        return JSONObject()
            .put("session_id", sessionId)
            .put("participant_id", participantId)
            .put("event_id", eventId)
            .put("event_type", type)
            .put("timestamp", timestamp)
            .put("warning_level", level)
            .put("trigger_source", warningTriggerSource.name)
            .put("is_simulated", warningTriggerSource == WarningTriggerSource.DEMO_MANUAL || type == "sos_simulation")
            .put("baseline_version_id", BaselineVersionRules.sessionVersionId(baselineRecord) ?: JSONObject.NULL)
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
        val pattern = WarningHapticPattern.forLevel(level)
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
    }

    private fun setRecording(recording: Boolean) {
        if (recording) {
            if (!ParticipantRegistryRules.canRecord(participantId, uiState.isParticipantConfirmed, participantRegistry.ids() ?: emptyList())) {
                uiState = uiState.copy(error = "Confirm a participant before recording")
                return
            }
            if (calibrator == null && baseline == null) {
                uiState = uiState.copy(error = "Complete baseline calibration before recording")
                return
            }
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
            warningTriggerSource = WarningTriggerSource.LIVE_SENSOR
            sessionId = UUID.randomUUID().toString()
            sessionBaseline = if (calibrator == null) activeBaselineRecord else null
            sessionStartedAtMillis = if (calibrator == null) System.currentTimeMillis() else 0L
            lastReading = null
            lastStableMeasurement = null
            lastTelemetrySampleAtElapsed = 0L
            telemetryBatchStartedAtElapsed = SystemClock.elapsedRealtime()
            lastEvaluationAtElapsed = 0L
            lastCalibrationAtElapsed = 0L
            if (sensors.start()) uiState = uiState.copy(
                isRecording = true, isPaused = false, error = null, heartRate = null, rmssd = null,
                isCalibrating = calibrator != null,
                calibrationCount = calibrator?.collectedObservations ?: 0,
                sessionResult = null,
                validIbiSampleCount = 0, skinTemperatureC = null, ambientTemperatureC = null,
                signalStatus = if (calibrator == null)
                    "Waiting for stable IBI signal (10+ samples)" else "Calibrating resting baseline",
                warningLevel = 0, warningMessage = "",
            )
        } else {
            val calibrationWasInProgress = calibrator != null
            if (uiState.isRecording) flushTelemetry()
            val measurement = lastStableMeasurement
            if (uiState.isRecording && calibrator == null) {
                var measurementSaved = true
                if (measurement != null) {
                    val taggedMeasurement = measurement.copy(
                        participantId = participantId,
                        sessionId = sessionId,
                        baselineVersionId = BaselineVersionRules.sessionVersionId(sessionBaseline),
                        baselineSnapshot = sessionBaseline?.baseline ?: baseline,
                    )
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
                    baselineVersionId = BaselineVersionRules.sessionVersionId(sessionBaseline),
                    baselineSnapshot = sessionBaseline?.baseline ?: baseline,
                )
                val summarySaved = sessionStore.append(summary)
                if (measurementSaved && summarySaved) uiState = uiState.copy(sessionResult = summary,
                    sessions = sessionStore.load(participantId).orEmpty())
                else if (!summarySaved) uiState = uiState.copy(error = "Could not save session summary; existing data was preserved")
            }
            sensors.stop()
            calibrator = null
            if (pausedAtMillis > 0L) {
                sessionStartedAtMillis += (System.currentTimeMillis() - pausedAtMillis).coerceAtLeast(0L)
                pausedAtMillis = 0L
            }
            uiState = uiState.copy(
                isRecording = false,
                isPaused = false,
                isCalibrating = false,
                baselineStatus = if (calibrationWasInProgress) {
                    if (baseline != null) "Recalibration cancelled; saved baseline retained."
                    else "Calibration interrupted. Start again while resting."
                } else uiState.baselineStatus,
                hasValidBaseline = baseline != null,
            )
        }
    }

    private fun startCalibration() {
        if (uiState.isRecording || uiState.isCalibrating || uiState.feedbackPrompt || uiState.warningLevel != 0) {
            uiState = uiState.copy(error = "Calibration is available only while the watch is idle")
            return
        }
        if (!ParticipantRegistryRules.canRecord(participantId, uiState.isParticipantConfirmed, participantRegistry.ids() ?: emptyList())) {
            uiState = uiState.copy(error = "Confirm a participant before recording")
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
        diagnosticReadings = 0
        diagnosticNoRmssd = 0
        diagnosticNonpositiveRmssd = 0
        diagnosticNoHr = 0
        diagnosticUnderTenIbi = 0
        diagnosticWarmup = 0
        diagnosticInterval = 0
        diagnosticAccepted = 0
        lastCalibrationDiagnosticAt = 0L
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
