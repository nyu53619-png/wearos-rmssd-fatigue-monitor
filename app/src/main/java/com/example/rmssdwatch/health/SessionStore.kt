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

    fun load(participantId: String): List<SessionSummary>? = runCatching {
        ParticipantId(participantId)
        val array = JSONArray(prefs.getString(key(participantId), "[]"))
        buildList(array.length()) {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(SessionSummary(
                    participantId = item.getString("participant_id"),
                    sessionId = item.getString("session_id"),
                    startedAtMillis = item.getLong("started_at"),
                    endedAtMillis = item.getLong("ended_at"),
                    averageHeartRateBpm = item.optNullableDouble("average_hr_bpm"),
                    averageRmssdMs = item.optNullableDouble("average_rmssd_ms"),
                    validReadingCount = item.getInt("valid_readings"),
                ))
            }
        }
    }.getOrNull()

    fun append(session: SessionSummary): Boolean = synchronized(LOCK) {
        runCatching {
            val array = JSONArray(prefs.getString(key(session.participantId), "[]"))
            if ((0 until array.length()).any { array.getJSONObject(it).optString("session_id") == session.sessionId }) {
                return@synchronized true
            }
            val updated = JSONArray()
            val first = (array.length() - MAX_SESSIONS + 1).coerceAtLeast(0)
            for (index in first until array.length()) updated.put(array.getJSONObject(index))
            updated.put(JSONObject()
                .put("participant_id", session.participantId)
                .put("session_id", session.sessionId)
                .put("started_at", session.startedAtMillis)
                .put("ended_at", session.endedAtMillis)
                .put("average_hr_bpm", session.averageHeartRateBpm ?: JSONObject.NULL)
                .put("average_rmssd_ms", session.averageRmssdMs ?: JSONObject.NULL)
                .put("valid_readings", session.validReadingCount))
            prefs.edit().putString(key(session.participantId), updated.toString()).commit()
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
