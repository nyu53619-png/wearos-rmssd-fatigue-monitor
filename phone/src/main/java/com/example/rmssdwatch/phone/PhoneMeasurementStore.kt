package com.example.rmssdwatch.phone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class PhoneMeasurementStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    /** Null means existing data cannot be read; callers must not overwrite or export it. */
    fun load(): List<PhoneMeasurement>? = runCatching {
        val json = preferences.getString(KEY_MEASUREMENTS, null) ?: return emptyList()
        val array = JSONArray(json)
        buildList(array.length()) {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(
                    PhoneMeasurement(
                        timestamp = item.getLong(KEY_TIMESTAMP).also { require(it > 0L) },
                        heartRateBpm = item.getInt(KEY_HEART_RATE).also { require(it > 0) },
                        rmssdMs = item.getDouble(KEY_RMSSD).also { require(it.isFinite() && it >= 0.0) },
                        participantId = item.optString(KEY_PARTICIPANT_ID, "LEGACY"),
                        sessionId = item.optString(KEY_SESSION_ID),
                    )
                )
            }
        }
    }.getOrNull()

    fun save(measurement: PhoneMeasurement): Boolean = saveAll(listOf(measurement))

    /** Merges a watch snapshot in one durable write, preserving unreadable prior data. */
    fun saveAll(measurements: List<PhoneMeasurement>): Boolean = synchronized(LOCK) {
        if (measurements.isEmpty()) return@synchronized true
        val prior = load() ?: return@synchronized false
        val updated = PhoneMeasurementMerge.merge(prior, measurements, MAX_MEASUREMENTS)
            ?: return@synchronized false
        val array = JSONArray()
        updated.forEach { item ->
            array.put(
                JSONObject()
                    .put(KEY_TIMESTAMP, item.timestamp)
                    .put(KEY_HEART_RATE, item.heartRateBpm)
                    .put(KEY_RMSSD, item.rmssdMs)
                    .put(KEY_PARTICIPANT_ID, item.participantId)
                    .put(KEY_SESSION_ID, item.sessionId)
            )
        }
        runCatching { preferences.edit().putString(KEY_MEASUREMENTS, array.toString()).commit() }
            .getOrDefault(false)
    }

    companion object {
        private val LOCK = Any()
        private const val PREFERENCES_NAME = "phone_measurements"
        private const val KEY_MEASUREMENTS = "measurements"
        private const val KEY_TIMESTAMP = "timestamp"
        private const val KEY_HEART_RATE = "heart_rate_bpm"
        private const val KEY_RMSSD = "rmssd_ms"
        private const val KEY_PARTICIPANT_ID = "participant_id"
        private const val KEY_SESSION_ID = "session_id"
        private const val MAX_MEASUREMENTS = 500
    }
}
