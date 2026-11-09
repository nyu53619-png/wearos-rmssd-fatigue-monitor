package com.example.rmssdwatch.health

import kotlin.math.abs
import kotlin.math.max

enum class WarningLevel(val value: Int) {
    NORMAL(0),
    MILD(1),
    MODERATE(2),
    SOS_SIMULATION(3),
}

enum class WarningReason {
    NORMAL,
    INSUFFICIENT_SIGNAL,
    MILD_RMSSD_OR_TEMPERATURE_DEVIATION,
    SUSTAINED_OR_COMBINED_DEVIATION,
    EXTREME_COMBINED_DEVIATION,
    MANUAL_SOS_SIMULATION,
    SOS_SIMULATION_DISMISSED,
}

enum class WarningTriggerSource { LIVE_SENSOR, DEMO_MANUAL }

data class WarningMetrics(
    val rmssdDropPercent: Double,
    val heartRateRisePercent: Double,
    val skinTemperatureDeltaC: Double?,
)

data class WarningTransition(
    val from: WarningLevel,
    val to: WarningLevel,
    val timestampMillis: Long,
    val reason: WarningReason,
    /** True only when the UI should start a new vibration/prompt. */
    val shouldNotifyUser: Boolean,
    val source: WarningTriggerSource = WarningTriggerSource.LIVE_SENSOR,
)

data class WarningEvaluation(
    val level: WarningLevel,
    val accepted: Boolean,
    val reason: WarningReason,
    val metrics: WarningMetrics? = null,
    val transition: WarningTransition? = null,
    val candidateLevel: WarningLevel = WarningLevel.NORMAL,
    val candidateWindowCount: Int = 0,
    val cooldownRemainingMillis: Long = 0L,
)

/**
 * Pure state machine for on-watch warning decisions.
 *
 * The caller owns baseline persistence, timestamps, vibration, UI, and event delivery. A Level 3
 * result is always a simulation and must never contact emergency services.
 */
class WarningStateMachine(
    private val policy: WarningPolicy = WarningPolicy(),
) {
    var currentLevel: WarningLevel = WarningLevel.NORMAL
        private set

    private var pendingCandidate = WarningLevel.NORMAL
    private var pendingCandidateCount = 0
    private var lastNotificationAtMillis: Long? = null
    private var lastNotifiedLevel: WarningLevel? = null
    private var manualSosActive = false
    private var activeTriggerSource = WarningTriggerSource.LIVE_SENSOR

    fun evaluate(sample: WarningSample, baseline: WarningBaseline): WarningEvaluation {
        require(sample.timestampMillis > 0L)
        require(sample.rmssdMs.isFinite() && sample.rmssdMs >= 0.0)
        require(sample.heartRateBpm.isFinite() && sample.heartRateBpm > 0.0)
        require(sample.validIbiSampleCount >= 0)
        require(sample.skinTemperatureC == null || sample.skinTemperatureC.isFinite())
        require(sample.ambientTemperatureC == null || sample.ambientTemperatureC.isFinite())

        if (manualSosActive) {
            return WarningEvaluation(
                level = WarningLevel.SOS_SIMULATION,
                accepted = true,
                reason = WarningReason.MANUAL_SOS_SIMULATION,
                candidateLevel = WarningLevel.SOS_SIMULATION,
            )
        }

        // Missing/weak signal must never be interpreted as physiological recovery.
        if (sample.validIbiSampleCount < policy.minimumValidIbiSamples) return onInsufficientSignal()

        val metrics = metrics(sample, baseline)
        val candidate = classify(metrics)
        updateCandidate(candidate)

        val requiredWindows = if (candidate.value > currentLevel.value) {
            persistenceRequired(candidate)
        } else {
            policy.deescalationPersistenceWindows
        }

        var transition: WarningTransition? = null
        if (candidate != currentLevel && pendingCandidateCount >= requiredWindows) {
            transition = moveTo(
                target = candidate,
                timestampMillis = sample.timestampMillis,
                reason = reasonFor(candidate),
            )
            resetPendingCandidate()
        }

        return WarningEvaluation(
            level = currentLevel,
            accepted = true,
            reason = reasonFor(currentLevel),
            metrics = metrics,
            transition = transition,
            candidateLevel = candidate,
            candidateWindowCount = pendingCandidateCount,
            cooldownRemainingMillis = cooldownRemaining(sample.timestampMillis),
        )
    }

    /** A missing reading breaks consecutive-window persistence without implying recovery. */
    fun onInsufficientSignal(): WarningEvaluation {
        resetPendingCandidate()
        return WarningEvaluation(
            level = currentLevel,
            accepted = false,
            reason = WarningReason.INSUFFICIENT_SIGNAL,
        )
    }

    fun activateManualSos(timestampMillis: Long): WarningTransition {
        require(timestampMillis > 0L)
        manualSosActive = true
        activeTriggerSource = WarningTriggerSource.DEMO_MANUAL
        val from = currentLevel
        currentLevel = WarningLevel.SOS_SIMULATION
        resetPendingCandidate()
        lastNotificationAtMillis = timestampMillis
        lastNotifiedLevel = WarningLevel.SOS_SIMULATION
        return WarningTransition(
            from = from,
            to = currentLevel,
            timestampMillis = timestampMillis,
            reason = WarningReason.MANUAL_SOS_SIMULATION,
            shouldNotifyUser = true,
            source = WarningTriggerSource.DEMO_MANUAL,
        )
    }

    fun restoreSosSimulation(source: WarningTriggerSource) {
        currentLevel = WarningLevel.SOS_SIMULATION
        manualSosActive = source == WarningTriggerSource.DEMO_MANUAL
        activeTriggerSource = source
        resetPendingCandidate()
    }

    fun clearSosSimulation(timestampMillis: Long): WarningTransition {
        require(timestampMillis > 0L)
        val from = currentLevel
        manualSosActive = false
        currentLevel = WarningLevel.NORMAL
        resetPendingCandidate()
        return WarningTransition(
            from = from,
            to = currentLevel,
            timestampMillis = timestampMillis,
            reason = WarningReason.SOS_SIMULATION_DISMISSED,
            shouldNotifyUser = false,
            source = activeTriggerSource,
        )
    }

    fun resetSession() {
        currentLevel = WarningLevel.NORMAL
        manualSosActive = false
        activeTriggerSource = WarningTriggerSource.LIVE_SENSOR
        lastNotificationAtMillis = null
        lastNotifiedLevel = null
        resetPendingCandidate()
    }

    private fun metrics(sample: WarningSample, baseline: WarningBaseline): WarningMetrics {
        val rmssdDrop = max(0.0, (baseline.rmssdMs - sample.rmssdMs) / baseline.rmssdMs * 100.0)
        val heartRateRise = max(
            0.0,
            (sample.heartRateBpm - baseline.heartRateBpm) / baseline.heartRateBpm * 100.0,
        )
        val temperatureDelta = if (sample.skinTemperatureC != null && baseline.skinTemperatureC != null) {
            abs(sample.skinTemperatureC - baseline.skinTemperatureC)
        } else {
            null
        }
        return WarningMetrics(rmssdDrop, heartRateRise, temperatureDelta)
    }

    private fun classify(metrics: WarningMetrics): WarningLevel {
        val mildTemperature = metrics.skinTemperatureDeltaC?.let {
            it >= policy.mildSkinTemperatureDeltaC
        } == true
        val severeTemperature = metrics.skinTemperatureDeltaC?.let {
            it >= policy.severeSkinTemperatureDeltaC
        } == true
        val extremeTemperature = metrics.skinTemperatureDeltaC?.let {
            it >= policy.extremeSkinTemperatureDeltaC
        } == true

        val extreme =
            (metrics.rmssdDropPercent >= policy.extremeRmssdDropPercent &&
                metrics.heartRateRisePercent >= policy.extremeHeartRateRisePercent) ||
                (extremeTemperature && metrics.heartRateRisePercent >= policy.elevatedHeartRatePercent)
        if (extreme) return WarningLevel.SOS_SIMULATION

        val severe =
            metrics.rmssdDropPercent >= policy.severeRmssdDropPercent ||
                (metrics.rmssdDropPercent >= policy.mildRmssdDropPercent &&
                    metrics.heartRateRisePercent >= policy.elevatedHeartRatePercent) ||
                severeTemperature ||
                (mildTemperature &&
                    (metrics.rmssdDropPercent >= policy.mildRmssdDropPercent ||
                        metrics.heartRateRisePercent >= policy.elevatedHeartRatePercent))
        if (severe) return WarningLevel.MODERATE

        val mild = metrics.rmssdDropPercent >= policy.mildRmssdDropPercent || mildTemperature
        return if (mild) WarningLevel.MILD else WarningLevel.NORMAL
    }

    private fun updateCandidate(candidate: WarningLevel) {
        if (candidate == currentLevel) {
            resetPendingCandidate()
        } else if (candidate == pendingCandidate) {
            pendingCandidateCount++
        } else {
            pendingCandidate = candidate
            pendingCandidateCount = 1
        }
    }

    private fun persistenceRequired(level: WarningLevel): Int = when (level) {
        WarningLevel.NORMAL -> policy.deescalationPersistenceWindows
        WarningLevel.MILD -> policy.mildPersistenceWindows
        WarningLevel.MODERATE -> policy.severePersistenceWindows
        WarningLevel.SOS_SIMULATION -> policy.extremePersistenceWindows
    }

    private fun reasonFor(level: WarningLevel): WarningReason = when (level) {
        WarningLevel.NORMAL -> WarningReason.NORMAL
        WarningLevel.MILD -> WarningReason.MILD_RMSSD_OR_TEMPERATURE_DEVIATION
        WarningLevel.MODERATE -> WarningReason.SUSTAINED_OR_COMBINED_DEVIATION
        WarningLevel.SOS_SIMULATION -> WarningReason.EXTREME_COMBINED_DEVIATION
    }

    private fun moveTo(
        target: WarningLevel,
        timestampMillis: Long,
        reason: WarningReason,
    ): WarningTransition {
        val from = currentLevel
        val isEscalationFromActiveAlert = from != WarningLevel.NORMAL && target.value > from.value
        val isHigherThanLastNotification = target.value > (lastNotifiedLevel?.value ?: 0)
        val notify = target != WarningLevel.NORMAL &&
            (target == WarningLevel.SOS_SIMULATION || isEscalationFromActiveAlert ||
                isHigherThanLastNotification || cooldownRemaining(timestampMillis) == 0L)
        currentLevel = target
        activeTriggerSource = if (target == WarningLevel.SOS_SIMULATION) WarningTriggerSource.LIVE_SENSOR else activeTriggerSource
        if (notify) {
            lastNotificationAtMillis = timestampMillis
            lastNotifiedLevel = target
        }
        return WarningTransition(from, target, timestampMillis, reason, notify, activeTriggerSource)
    }

    private fun cooldownRemaining(timestampMillis: Long): Long {
        val last = lastNotificationAtMillis ?: return 0L
        return (policy.alertCooldownMillis - (timestampMillis - last)).coerceAtLeast(0L)
    }

    private fun resetPendingCandidate() {
        pendingCandidate = WarningLevel.NORMAL
        pendingCandidateCount = 0
    }
}

