package com.example.rmssdwatch.health

/** In-memory synthetic alert flow. It has no participant stores or sync dependencies. */
class ResearchDemoSession(
    private val dispatchHaptic: (Int) -> Unit,
) {
    data class Alert(
        val level: Int,
        val timestampMillis: Long,
        val rmssdMs: Double,
        val deviationPercent: Double,
    )

    data class Feedback(
        val level: Int,
        val response: String,
        val timestampMillis: Long,
    )

    private var active = false
    private var activeLevel = 0
    private val inMemoryFeedback = mutableListOf<Feedback>()

    fun run(level: Int, startTimestampMillis: Long): Alert? {
        if (active || level !in setOf(1, 2) || startTimestampMillis <= 0L) return null
        val machine = WarningStateMachine() // Fresh state guarantees reproducible persistence/cooldown.
        val baseline = WarningBaseline(rmssdMs = 50.0, heartRateBpm = 70.0)
        val rmssd = when (level) {
            1 -> 37.5
            2 -> 27.5
            else -> return null
        }
        var alert: Alert? = null
        repeat(3) { index ->
            val timestamp = startTimestampMillis + index * WINDOW_INTERVAL_MILLIS
            val result = machine.evaluate(
                WarningSample(
                    timestampMillis = timestamp,
                    rmssdMs = rmssd,
                    heartRateBpm = 70.0,
                    validIbiSampleCount = 10,
                    skinTemperatureC = null,
                    ambientTemperatureC = null,
                ),
                baseline,
            )
            val transition = result.transition
            if (transition != null && transition.shouldNotifyUser && transition.to.value == level) {
                active = true
                activeLevel = level
                dispatchHaptic(level)
                alert = Alert(level, timestamp, rmssd, result.metrics?.rmssdDropPercent ?: 0.0)
            }
        }
        return alert
    }

    fun recordFeedback(response: String, timestampMillis: Long): Boolean {
        if (!active || response !in setOf("Normal", "Not well") || timestampMillis <= 0L) return false
        inMemoryFeedback += Feedback(activeLevel, response, timestampMillis)
        active = false
        activeLevel = 0
        return true
    }

    fun recordTimeout(timestampMillis: Long): Boolean {
        if (!active || timestampMillis <= 0L) return false
        inMemoryFeedback += Feedback(activeLevel, "timeout", timestampMillis)
        active = false
        activeLevel = 0
        return true
    }

    fun cleanup() {
        active = false
        activeLevel = 0
        inMemoryFeedback.clear()
    }

    fun isActive(): Boolean = active

    /** Diagnostic/test access only; the list is process-local and never written or synchronized. */
    internal fun feedbackSnapshot(): List<Feedback> = inMemoryFeedback.toList()

    private companion object {
        const val WINDOW_INTERVAL_MILLIS = 10_000L
    }
}

internal object WarningHapticPattern {
    fun forLevel(level: Int): LongArray = when (level) {
        1 -> longArrayOf(0, 120)
        2 -> longArrayOf(0, 250, 120, 250)
        else -> longArrayOf(0, 350, 150, 350, 150, 350)
    }
}
