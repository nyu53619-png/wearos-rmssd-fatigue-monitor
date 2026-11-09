package com.example.rmssdwatch.phone

import org.json.JSONObject

/** Matches the local Python event-log schema so the same analysis command accepts phone exports. */
object PhoneEventCsvExporter {
    val headers = listOf(
        "session_id", "event_id", "event_type", "timestamp", "warning_level",
        "state_transition", "warning_reason", "rmssd_ms", "heart_rate_bpm",
        "baseline_rmssd_ms", "baseline_heart_rate_bpm", "baseline_skin_temperature_c",
        "baseline_ambient_temperature_c", "valid_ibi_sample_count",
        "skin_temperature_c", "ambient_temperature_c", "user_response",
        "response_timestamp", "related_alert_event_id", "samples_json", "prompt_requested",
        "participant_id", "trigger_source", "is_simulated", "baseline_version_id",
    )

    fun toCsv(events: List<JSONObject>): String = buildString {
        appendLine(headers.joinToString(","))
        events.sortedBy { it.optLong("timestamp") }.forEach { event ->
            appendLine(headers.joinToString(",") { field ->
                val value = if (field == "samples_json") event.optJSONArray("samples")?.toString()
                    else if (event.isNull(field)) null else event.opt(field)?.toString()
                escape(value.orEmpty())
            })
        }
    }

    private fun escape(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' })
            "\"${value.replace("\"", "\"\"")}\"" else value
}
