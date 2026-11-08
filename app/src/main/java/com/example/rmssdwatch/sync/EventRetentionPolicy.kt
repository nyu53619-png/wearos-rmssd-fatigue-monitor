package com.example.rmssdwatch.sync

/** Chooses which unsent event may be displaced when the bounded watch outbox is full. */
internal object EventRetentionPolicy {
    fun isCritical(eventType: String): Boolean = eventType in CRITICAL_TYPES

    sealed interface Decision {
        data object Append : Decision
        data class Evict(val index: Int) : Decision
        data object Reject : Decision
    }

    fun decide(pendingTypes: List<String>, incomingType: String, capacity: Int): Decision {
        require(capacity > 0)
        if (pendingTypes.size < capacity) return Decision.Append
        if (pendingTypes.size > capacity || !isCritical(incomingType)) return Decision.Reject
        val oldestTelemetry = pendingTypes.indexOfFirst { it == TELEMETRY_TYPE }
        return if (oldestTelemetry >= 0) Decision.Evict(oldestTelemetry) else Decision.Reject
    }

    private const val TELEMETRY_TYPE = "telemetry_batch"
    private val CRITICAL_TYPES = setOf("transition", "feedback", "sos_simulation")
}
