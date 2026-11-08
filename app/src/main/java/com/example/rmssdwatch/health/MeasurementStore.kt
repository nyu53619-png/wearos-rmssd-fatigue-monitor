package com.example.rmssdwatch.health

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Measurement(
    val timestamp: Long,
    val heartRate: Int,
    val rmssd: Double,
    val participantId: String = "LEGACY",
    val sessionId: String = "",
)

class MeasurementStore(context: Context) {
    private val preferences = context.getSharedPreferences("measurements", Context.MODE_PRIVATE)

    /** Null means stored data is corrupt; never replace it with an empty list. */
    fun load(participantId: String = "LEGACY"): List<Measurement>? {
        if (participantId != "LEGACY") ParticipantId(participantId)
        val storageKey = key(participantId)
        val json = runCatching {
            preferences.getString(storageKey, null)
                ?: if (participantId == "LEGACY") preferences.getString(KEY_MEASUREMENTS, null) else null
        }
            .getOrElse { return null } ?: return emptyList()
        return runCatching {
            val array = JSONArray(json)
            buildList(array.length()) {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    require(item.optString("participantId", participantId) == participantId)
                    add(Measurement(
                        timestamp = item.getLong("timestamp").also { require(it > 0L) },
                        heartRate = item.getInt("heartRate").also { require(it > 0) },
                        rmssd = item.getDouble("rmssd").also { require(it.isFinite() && it >= 0.0) },
                        participantId = participantId,
                        sessionId = item.optString("sessionId"),
                    ))
                }
            }
        }.getOrNull()
    }

    /** Null means validation, existing data, or the durable write failed. */
    fun save(measurement: Measurement, participantId: String = measurement.participantId): List<Measurement>? = synchronized(LOCK) {
        if (participantId != "LEGACY") ParticipantId(participantId)
        if (participantId == "LEGACY") return@synchronized null
        if (measurement.timestamp <= 0L || measurement.heartRate <= 0 ||
            !measurement.rmssd.isFinite() || measurement.rmssd < 0.0) return@synchronized null
        val prior = load(participantId) ?: return@synchronized null
        val updated = (listOf(measurement.copy(participantId = participantId)) + prior).take(MAX_ENTRIES)
        val array = JSONArray()
        updated.forEach { item ->
            array.put(
                JSONObject()
                    .put("timestamp", item.timestamp)
                    .put("heartRate", item.heartRate)
                    .put("rmssd", item.rmssd)
                    .put("participantId", item.participantId)
                    .put("sessionId", item.sessionId)
            )
        }
        if (runCatching {
                preferences.edit().putString(key(participantId), array.toString()).commit()
            }.getOrDefault(false)) updated else null
    }

    private companion object {
        val LOCK = Any()
        const val KEY_MEASUREMENTS = "history"
        const val MAX_ENTRIES = 500
        private fun key(participantId: String) = if (participantId == "LEGACY") KEY_MEASUREMENTS else "history:$participantId"
    }
}
