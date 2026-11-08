package com.example.rmssdwatch.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class PhoneEventCsvExporterTest {
    @Test
    fun exportsWatchEventsForBackendAnalysis() {
        val sessionId = UUID.randomUUID().toString()
        val alertId = UUID.randomUUID().toString()
        val alert = event(sessionId, alertId, "transition", 1_000L, 1, "NORMAL->MILD")
            .put("warning_reason", "MILD_RMSSD_OR_TEMPERATURE_DEVIATION")
            .put("prompt_requested", true)
        val feedback = event(
            sessionId, UUID.randomUUID().toString(), "feedback", 1_500L, 1, "feedback",
        ).put("user_response", "Normal")
            .put("response_timestamp", 1_500L)
            .put("related_alert_event_id", alertId)
        val sample = JSONObject()
            .put("timestamp", 2_000L)
            .put("rmssd_ms", 36.0)
            .put("heart_rate_bpm", 75)
            .put("valid_ibi_sample_count", 12)
            .put("skin_temperature_c", JSONObject.NULL)
            .put("ambient_temperature_c", JSONObject.NULL)
        val telemetry = event(
            sessionId, UUID.randomUUID().toString(), "telemetry_batch", 2_000L, 1, "none",
        ).put("samples", JSONArray().put(sample))
        val events = listOf(telemetry, feedback, alert)
        assertTrue(events.all(PhoneEventValidator::isValid))

        val csv = PhoneEventCsvExporter.toCsv(events)
        assertTrue(csv.startsWith(PhoneEventCsvExporter.headers.joinToString(",") + "\n"))
        assertTrue(csv.indexOf(alertId) < csv.indexOf("telemetry_batch"))
        assertTrue(csv.contains("\"\"timestamp\"\""))

        val output = File("build/test-output/watch-event-handoff.csv")
        output.parentFile.mkdirs()
        output.writeText(csv, Charsets.UTF_8)
    }

    private fun event(
        sessionId: String,
        eventId: String,
        type: String,
        timestamp: Long,
        level: Int,
        transition: String,
    ) = JSONObject()
        .put("session_id", sessionId)
        .put("event_id", eventId)
        .put("event_type", type)
        .put("timestamp", timestamp)
        .put("warning_level", level)
        .put("state_transition", transition)
        .put("rmssd_ms", 36.0)
        .put("heart_rate_bpm", 75)
        .put("baseline_rmssd_ms", 50.0)
        .put("baseline_heart_rate_bpm", 70)
        .put("baseline_skin_temperature_c", JSONObject.NULL)
        .put("baseline_ambient_temperature_c", JSONObject.NULL)
        .put("valid_ibi_sample_count", 12)
        .put("skin_temperature_c", JSONObject.NULL)
        .put("ambient_temperature_c", JSONObject.NULL)
        .put("user_response", JSONObject.NULL)
        .put("response_timestamp", JSONObject.NULL)
        .put("related_alert_event_id", JSONObject.NULL)
}
