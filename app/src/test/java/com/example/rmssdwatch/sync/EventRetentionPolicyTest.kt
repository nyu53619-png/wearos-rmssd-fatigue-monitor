package com.example.rmssdwatch.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class EventRetentionPolicyTest {
    @Test
    fun criticalEventDisplacesOldestTelemetryOnlyWhenFull() {
        val pending = listOf("transition", "telemetry_batch", "feedback", "telemetry_batch")
        assertEquals(
            EventRetentionPolicy.Decision.Evict(1),
            EventRetentionPolicy.decide(pending, "feedback", capacity = 4),
        )
        assertEquals(
            EventRetentionPolicy.Decision.Append,
            EventRetentionPolicy.decide(pending, "feedback", capacity = 5),
        )
    }

    @Test
    fun fullQueueRejectsTelemetryAndNeverDisplacesCriticalEvents() {
        assertEquals(
            EventRetentionPolicy.Decision.Reject,
            EventRetentionPolicy.decide(listOf("telemetry_batch"), "telemetry_batch", capacity = 1),
        )
        assertEquals(
            EventRetentionPolicy.Decision.Reject,
            EventRetentionPolicy.decide(listOf("transition", "feedback"), "sos_simulation", capacity = 2),
        )
        assertEquals(
            EventRetentionPolicy.Decision.Reject,
            EventRetentionPolicy.decide(listOf("telemetry_batch"), "unknown", capacity = 1),
        )
    }
}
