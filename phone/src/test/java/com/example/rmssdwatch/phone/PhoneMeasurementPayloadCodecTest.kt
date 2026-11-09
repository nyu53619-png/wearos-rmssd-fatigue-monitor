package com.example.rmssdwatch.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneMeasurementPayloadCodecTest {
    @Test fun watchSnapshotPayloadKeepsParticipantSessionAndBaselineLinkage() {
        val payload = JSONObject()
            .put("timestamp", 1_700_000_000_000L)
            .put("heartRateBpm", 72)
            .put("rmssdMs", 31.5)
            .put("participantId", "STUDY07")
            .put("sessionId", "session-7")
            .put("baselineVersionId", "v7")
            .put("baselineSnapshot", JSONObject()
                .put("rmssdMs", 50.0).put("heartRateBpm", 70.0)
                .put("skinTemperatureC", 33.2).put("ambientTemperatureC", 22.4))

        val decoded = PhoneMeasurementPayloadCodec.decode(payload)
        assertEquals("STUDY07", decoded.participantId)
        assertEquals("session-7", decoded.sessionId)
        assertEquals("v7", decoded.baselineVersionId)
        assertEquals(50.0, decoded.baselineSnapshot?.rmssdMs ?: 0.0, 0.0)
    }

    @Test fun olderWatchPayloadRemainsExplicitlyUnlinked() {
        val payload = JSONObject()
            .put("timestamp", 1_700_000_000_000L)
            .put("heartRateBpm", 72)
            .put("rmssdMs", 31.5)

        val decoded = PhoneMeasurementPayloadCodec.decode(payload)
        assertEquals("LEGACY", decoded.participantId)
        assertEquals("", decoded.sessionId)
        assertNull(decoded.baselineVersionId)
        assertNull(decoded.baselineSnapshot)
    }
}
