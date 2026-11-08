package com.example.rmssdwatch.phone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class EventSaveResult { SAVED, DUPLICATE, FULL, CORRUPT, INVALID }

/** Durable, ID-based phone storage. Events remain available for CSV/research export. */
class PhoneEventStore(context: Context) {
    private val preferences = context.getSharedPreferences("phone_events", Context.MODE_PRIVATE)

    fun save(event: JSONObject): EventSaveResult = synchronized(LOCK) {
        if (!PhoneEventValidator.isValid(event)) return@synchronized EventSaveResult.INVALID
        val records = read() ?: return@synchronized EventSaveResult.CORRUPT
        if (records.any { it.event.getString("event_id") == event.getString("event_id") }) {
            return@synchronized EventSaveResult.DUPLICATE
        }
        if (records.size >= MAX_EVENTS) return@synchronized EventSaveResult.FULL
        if (write(records + Record(JSONObject(event.toString()), false)))
            EventSaveResult.SAVED else EventSaveResult.CORRUPT
    }

    fun pendingBackend(limit: Int = Int.MAX_VALUE): List<JSONObject>? = synchronized(LOCK) {
        require(limit > 0)
        read()?.asSequence()?.filterNot { it.forwarded }?.take(limit)?.map { it.event }?.toList()
    }

    fun allEvents(): List<JSONObject>? = synchronized(LOCK) { read()?.map { it.event } }

    fun markForwarded(eventIds: Set<String>): Boolean = synchronized(LOCK) {
        if (eventIds.isEmpty()) return@synchronized true
        val records = read() ?: return@synchronized false
        val matching = records.filterNot { it.forwarded }
            .map { it.event.getString("event_id") }.filter { it in eventIds }.toSet()
        if (matching != eventIds) return@synchronized false
        write(records.map {
            if (it.event.getString("event_id") in eventIds) it.copy(forwarded = true) else it
        })
    }

    private fun read(): List<Record>? = runCatching {
        val array = JSONArray(preferences.getString(KEY_EVENTS, "[]"))
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            Record(item.getJSONObject("event"), item.getBoolean("forwarded"))
        }
    }.getOrNull()

    private fun write(records: List<Record>): Boolean {
        val array = JSONArray()
        records.forEach { record ->
            array.put(JSONObject().put("event", record.event).put("forwarded", record.forwarded))
        }
        return preferences.edit().putString(KEY_EVENTS, array.toString()).commit()
    }

    private data class Record(val event: JSONObject, val forwarded: Boolean)

    companion object {
        private val LOCK = Any()
        private const val KEY_EVENTS = "events"
        private const val MAX_EVENTS = 5_000
    }
}

/** Prechecks the watch event contract before the phone commits and acknowledges an event. */
internal object PhoneEventValidator {
    fun isValid(event: JSONObject): Boolean = runCatching {
        require(REQUIRED_FIELDS.all(event::has))
        UUID.fromString(event.getString("event_id"))
        UUID.fromString(event.getString("session_id"))
        val type = event.getString("event_type")
        require(type in setOf("transition", "feedback", "telemetry_batch", "sos_simulation"))
        require(event.getLong("timestamp") > 0L)
        val level = event.getInt("warning_level")
        require(level in 0..3)
        require(event.getInt("valid_ibi_sample_count") >= 0)
        require(!event.isNull("state_transition") && event.getString("state_transition").isNotBlank())
        for (key in NUMERIC_FIELDS) {
            if (!event.isNull(key)) require(event.getDouble(key).isFinite())
        }
        if (!event.isNull("response_timestamp")) require(event.getLong("response_timestamp") > 0L)
        if (!event.isNull("related_alert_event_id")) {
            UUID.fromString(event.getString("related_alert_event_id"))
        }
        if (type == "transition") {
            require(event.has("prompt_requested") && event.get("prompt_requested") is Boolean)
            require(event.getString("warning_reason").isNotBlank())
        } else if (event.has("prompt_requested")) {
            return@runCatching false
        }
        if (type == "telemetry_batch") {
            val samples = event.getJSONArray("samples")
            require(samples.length() in 1..5)
            for (index in 0 until samples.length()) {
                val sample = samples.getJSONObject(index)
                require(sample.getLong("timestamp") > 0L)
                require(sample.getInt("valid_ibi_sample_count") >= 0)
                for (key in TELEMETRY_NUMERIC_FIELDS) {
                    if (!sample.isNull(key)) require(sample.getDouble(key).isFinite())
                }
            }
        }
        if (type == "sos_simulation") {
            require(level == 3)
            require(event.getString("state_transition") == "level_3_countdown_expired")
            UUID.fromString(event.getString("related_alert_event_id"))
        }
        if (type == "feedback") {
            require(event.getString("user_response").isNotBlank())
            require(event.getLong("response_timestamp") > 0L)
            UUID.fromString(event.getString("related_alert_event_id"))
        }
        true
    }.getOrDefault(false)

    private val NUMERIC_FIELDS = listOf(
        "rmssd_ms", "heart_rate_bpm", "baseline_rmssd_ms", "baseline_heart_rate_bpm",
        "baseline_skin_temperature_c", "baseline_ambient_temperature_c",
        "skin_temperature_c", "ambient_temperature_c",
    )
    private val REQUIRED_FIELDS = setOf(
        "session_id", "event_id", "event_type", "timestamp", "warning_level",
        "state_transition", "rmssd_ms", "heart_rate_bpm", "baseline_rmssd_ms",
        "baseline_heart_rate_bpm", "baseline_skin_temperature_c", "baseline_ambient_temperature_c",
        "valid_ibi_sample_count", "skin_temperature_c", "ambient_temperature_c",
        "user_response", "response_timestamp", "related_alert_event_id",
    )
    private val TELEMETRY_NUMERIC_FIELDS = listOf(
        "rmssd_ms", "heart_rate_bpm", "skin_temperature_c", "ambient_temperature_c",
    )
}
