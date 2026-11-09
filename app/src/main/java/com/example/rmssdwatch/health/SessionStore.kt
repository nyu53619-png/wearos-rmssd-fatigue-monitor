package com.example.rmssdwatch.health

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class SessionSummary(
    val participantId: String,
    val sessionId: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val averageHeartRateBpm: Double?,
    val averageRmssdMs: Double?,
    val validReadingCount: Int,
    val baselineVersionId: String? = null,
    val baselineSnapshot: WarningBaseline? = null,
) {
    init {
        ParticipantId(participantId)
        require(sessionId.isNotBlank() && startedAtMillis > 0 && endedAtMillis >= startedAtMillis)
        require(averageHeartRateBpm == null || averageHeartRateBpm.isFinite())
        require(averageRmssdMs == null || averageRmssdMs.isFinite())
        require(validReadingCount >= 0)
    }
}

/** Append-only bounded session summaries stored under a participant-specific key. */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("participant_sessions", Context.MODE_PRIVATE)
    private val deletedSessions = DeletedSessionStore(context)

    fun load(participantId: String): List<SessionSummary>? = runCatching {
        ParticipantId(participantId)
        val array = JSONArray(prefs.getString(key(participantId), "[]"))
        val deleted = deletedSessions.ids(participantId) ?: error("Deletion markers unreadable")
        buildList(array.length()) {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                require(item.getString("participant_id") == participantId)
                add(SessionSummary(
                    participantId = item.getString("participant_id"),
                    sessionId = item.getString("session_id"),
                    startedAtMillis = item.getLong("started_at"),
                    endedAtMillis = item.getLong("ended_at"),
                    averageHeartRateBpm = item.optNullableDouble("average_hr_bpm"),
                    averageRmssdMs = item.optNullableDouble("average_rmssd_ms"),
                    validReadingCount = item.getInt("valid_readings"),
                    baselineVersionId = item.optString("baseline_version_id").takeIf { it.isNotBlank() },
                    baselineSnapshot = item.optJSONObject("baseline_snapshot")?.let { snapshot ->
                        WarningBaseline(
                            rmssdMs = snapshot.getDouble("rmssd_ms"),
                            heartRateBpm = snapshot.getDouble("heart_rate_bpm"),
                            skinTemperatureC = snapshot.optNullableDouble("skin_temperature_c"),
                            ambientTemperatureC = snapshot.optNullableDouble("ambient_temperature_c"),
                        )
                    },
                ))
            }
        }.filterNot { it.sessionId in deleted }
    }.getOrNull()

    fun append(session: SessionSummary): Boolean = synchronized(LOCK) {
        if (session.sessionId in (deletedSessions.ids(session.participantId) ?: return@synchronized false)) return@synchronized false
        runCatching {
            val array = JSONArray(prefs.getString(key(session.participantId), "[]"))
            if ((0 until array.length()).any { array.getJSONObject(it).optString("session_id") == session.sessionId }) {
                return@synchronized true
            }
            val updated = JSONArray()
            val first = (array.length() - MAX_SESSIONS + 1).coerceAtLeast(0)
            for (index in first until array.length()) updated.put(array.getJSONObject(index))
            val item = JSONObject()
                .put("participant_id", session.participantId)
                .put("session_id", session.sessionId)
                .put("started_at", session.startedAtMillis)
                .put("ended_at", session.endedAtMillis)
                .put("average_hr_bpm", session.averageHeartRateBpm ?: JSONObject.NULL)
                .put("average_rmssd_ms", session.averageRmssdMs ?: JSONObject.NULL)
                .put("valid_readings", session.validReadingCount)
                .apply {
                    session.baselineVersionId?.let { put("baseline_version_id", it) }
                    session.baselineSnapshot?.let { snapshot ->
                        put("baseline_snapshot", JSONObject()
                            .put("rmssd_ms", snapshot.rmssdMs)
                            .put("heart_rate_bpm", snapshot.heartRateBpm)
                            .put("skin_temperature_c", snapshot.skinTemperatureC ?: JSONObject.NULL)
                            .put("ambient_temperature_c", snapshot.ambientTemperatureC ?: JSONObject.NULL))
                    }
                }
            updated.put(item)
            prefs.edit().putString(key(session.participantId), updated.toString()).commit()
        }.getOrDefault(false)
    }

    fun removeSession(participantId: String, sessionId: String): Boolean = synchronized(LOCK) {
        runCatching {
            ParticipantId(participantId)
            val array = JSONArray(prefs.getString(key(participantId), "[]"))
            val remaining = JSONArray()
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                if (!SessionRecordRules.belongsTo(item.getString("participant_id"),
                        item.getString("session_id"), participantId, sessionId)) remaining.put(item)
            }
            prefs.edit().putString(key(participantId), remaining.toString()).commit()
        }.getOrDefault(false)
    }

    private fun key(participantId: String) = "sessions:$participantId"

    private fun JSONObject.optNullableDouble(name: String): Double? =
        if (isNull(name)) null else getDouble(name).takeIf { it.isFinite() }

    private companion object {
        val LOCK = Any()
        const val MAX_SESSIONS = 200
    }
}
