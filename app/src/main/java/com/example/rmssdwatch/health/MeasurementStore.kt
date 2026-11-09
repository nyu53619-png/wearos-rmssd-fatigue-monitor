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
    val baselineVersionId: String? = null,
    val baselineSnapshot: WarningBaseline? = null,
)

class MeasurementStore(context: Context) {
    private val preferences = context.getSharedPreferences("measurements", Context.MODE_PRIVATE)
    private val deletedSessions = DeletedSessionStore(context)

    /** Null means stored data is corrupt; never replace it with an empty list. */
    fun load(participantId: String = "LEGACY"): List<Measurement>? {
        if (participantId != "LEGACY") ParticipantId(participantId)
        val storageKey = key(participantId)
        val json = runCatching {
            preferences.getString(storageKey, null)
                ?: if (participantId == "LEGACY") preferences.getString(KEY_MEASUREMENTS, null) else null
        }
            .getOrElse { return null } ?: return emptyList()
        val deleted = if (participantId == "LEGACY") emptySet() else deletedSessions.ids(participantId) ?: return null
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
                        baselineVersionId = item.optString("baselineVersionId").takeIf { it.isNotBlank() },
                        baselineSnapshot = item.optJSONObject("baselineSnapshot")?.let { snapshot ->
                            WarningBaseline(
                                rmssdMs = snapshot.getDouble("rmssdMs"),
                                heartRateBpm = snapshot.getDouble("heartRateBpm"),
                                skinTemperatureC = snapshot.optNullableDouble("skinTemperatureC"),
                                ambientTemperatureC = snapshot.optNullableDouble("ambientTemperatureC"),
                            )
                        },
                    ))
                }
            }.filterNot { it.sessionId.isNotBlank() && it.sessionId in deleted }
        }.getOrNull()
    }

    /** Null means validation, existing data, or the durable write failed. */
    fun save(measurement: Measurement, participantId: String = measurement.participantId): List<Measurement>? = synchronized(LOCK) {
        if (participantId != "LEGACY") ParticipantId(participantId)
        if (participantId == "LEGACY") return@synchronized null
        if (measurement.participantId != participantId) return@synchronized null
        if (measurement.sessionId.isNotBlank() && measurement.sessionId in (deletedSessions.ids(participantId) ?: return@synchronized null)) return@synchronized null
        if (measurement.timestamp <= 0L || measurement.heartRate <= 0 ||
            !measurement.rmssd.isFinite() || measurement.rmssd < 0.0) return@synchronized null
        val prior = load(participantId) ?: return@synchronized null
        val updated = (listOf(measurement.copy(participantId = participantId)) + prior).take(MAX_ENTRIES)
        val array = encode(updated)
        if (runCatching {
                preferences.edit().putString(key(participantId), array.toString()).commit()
            }.getOrDefault(false)) updated else null
    }

    fun removeSession(participantId: String, sessionId: String): List<Measurement>? = synchronized(LOCK) {
        val remaining = load(participantId) ?: return@synchronized null
        val retained = remaining.filterNot { SessionRecordRules.belongsTo(it.participantId, it.sessionId, participantId, sessionId) }
        val array = encode(retained)
        if (preferences.edit().putString(key(participantId), array.toString()).commit()) retained else null
    }

    private fun encode(items: List<Measurement>) = JSONArray().also { array ->
        items.forEach { item ->
            array.put(JSONObject().put("timestamp", item.timestamp).put("heartRate", item.heartRate)
                .put("rmssd", item.rmssd).put("participantId", item.participantId).put("sessionId", item.sessionId)
                .put("baselineVersionId", item.baselineVersionId ?: JSONObject.NULL)
                .put("baselineSnapshot", item.baselineSnapshot?.let { snapshot ->
                    JSONObject().put("rmssdMs", snapshot.rmssdMs).put("heartRateBpm", snapshot.heartRateBpm)
                        .put("skinTemperatureC", snapshot.skinTemperatureC ?: JSONObject.NULL)
                        .put("ambientTemperatureC", snapshot.ambientTemperatureC ?: JSONObject.NULL)
                } ?: JSONObject.NULL))
        }
    }

    private fun JSONObject.optNullableDouble(name: String): Double? =
        if (isNull(name)) null else getDouble(name).takeIf { it.isFinite() }

    private companion object {
        val LOCK = Any()
        const val KEY_MEASUREMENTS = "history"
        const val MAX_ENTRIES = 500
        private fun key(participantId: String) = if (participantId == "LEGACY") KEY_MEASUREMENTS else "history:$participantId"
    }
}
