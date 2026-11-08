package com.example.rmssdwatch.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class PhoneEventValidatorTest {
    private fun transition(): JSONObject = JSONObject()
        .put("session_id", UUID.randomUUID().toString())
        .put("event_id", UUID.randomUUID().toString())
        .put("event_type", "transition")
        .put("timestamp", 1_000L)
        .put("warning_level", 1)
        .put("valid_ibi_sample_count", 12)
        .put("state_transition", "NORMAL->MILD")
        .put("rmssd_ms", 35.0)
        .put("heart_rate_bpm", 80)
        .put("baseline_rmssd_ms", 50.0)
        .put("baseline_heart_rate_bpm", 70)
        .put("baseline_skin_temperature_c", JSONObject.NULL)
        .put("baseline_ambient_temperature_c", JSONObject.NULL)
        .put("skin_temperature_c", JSONObject.NULL)
        .put("ambient_temperature_c", JSONObject.NULL)
        .put("user_response", JSONObject.NULL)
        .put("response_timestamp", JSONObject.NULL)
        .put("related_alert_event_id", JSONObject.NULL)
        .put("warning_reason", "MILD_RMSSD_OR_TEMPERATURE_DEVIATION")
        .put("prompt_requested", true)

    @Test
    fun acceptsWatchTransitionAndLinkedFeedback() {
        val alert = transition()
        assertTrue(PhoneEventValidator.isValid(alert))

        val feedback = JSONObject(alert.toString())
            .put("event_id", UUID.randomUUID().toString())
            .put("event_type", "feedback")
            .put("user_response", "Normal")
            .put("response_timestamp", 1_500L)
            .put("related_alert_event_id", alert.getString("event_id"))
        feedback.remove("prompt_requested")
        assertTrue(PhoneEventValidator.isValid(feedback))

        feedback.remove("related_alert_event_id")
        assertFalse(PhoneEventValidator.isValid(feedback))
        feedback.put("related_alert_event_id", alert.getString("event_id"))
        feedback.put("response_timestamp", 0L)
        assertFalse(PhoneEventValidator.isValid(feedback))
    }

    @Test
    fun rejectsMalformedIdentifiersAndCoreMeasurements() {
        val valid = transition()
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).put("event_id", "bad")))
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).put("event_type", "unknown")))
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).put("timestamp", 0L)))
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).put("warning_level", 4)))
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).put("valid_ibi_sample_count", -1)))
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).put("rmssd_ms", "Infinity")))
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).put("prompt_requested", "yes")))
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).apply { remove("prompt_requested") }))
        assertFalse(PhoneEventValidator.isValid(JSONObject(valid.toString()).put("state_transition", JSONObject.NULL)))
    }

    @Test
    fun rejectsMissingRequiredResearchFields() {
        val valid = transition()
        for (field in listOf("state_transition", "baseline_rmssd_ms", "heart_rate_bpm",
            "skin_temperature_c", "user_response", "response_timestamp", "related_alert_event_id")) {
            assertFalse(field, PhoneEventValidator.isValid(JSONObject(valid.toString()).apply { remove(field) }))
        }
    }

    @Test
    fun acceptsBoundedTelemetryAndRejectsInvalidSamples() {
        val sample = JSONObject().put("timestamp", 1_000L)
            .put("valid_ibi_sample_count", 12).put("rmssd_ms", 34.0)
        val batch = transition().put("event_type", "telemetry_batch")
            .put("samples", JSONArray().put(sample))
        batch.remove("prompt_requested")
        assertTrue(PhoneEventValidator.isValid(batch))

        batch.put("samples", JSONArray())
        assertFalse(PhoneEventValidator.isValid(batch))
        batch.put("samples", JSONArray().put(JSONObject(sample.toString()).put("valid_ibi_sample_count", -1)))
        assertFalse(PhoneEventValidator.isValid(batch))
        batch.put("samples", JSONArray().put(JSONObject(sample.toString()).put("heart_rate_bpm", "NaN")))
        assertFalse(PhoneEventValidator.isValid(batch))
    }

    @Test
    fun acceptsOnlyLinkedLevelThreeFallback() {
        val alert = transition()
        val fallback = JSONObject(alert.toString())
            .put("event_id", UUID.randomUUID().toString())
            .put("event_type", "sos_simulation")
            .put("warning_level", 3)
            .put("state_transition", "level_3_countdown_expired")
            .put("related_alert_event_id", alert.getString("event_id"))
        fallback.remove("prompt_requested")
        assertTrue(PhoneEventValidator.isValid(fallback))
        assertFalse(PhoneEventValidator.isValid(JSONObject(fallback.toString()).put("warning_level", 2)))
        assertFalse(PhoneEventValidator.isValid(JSONObject(fallback.toString())
            .put("related_alert_event_id", "not-a-uuid")))
    }
}
