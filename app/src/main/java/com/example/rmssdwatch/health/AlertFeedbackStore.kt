package com.example.rmssdwatch.health

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Keeps a bounded, local-only feedback history so responses remain available without the phone/backend. */
class AlertFeedbackStore(context: Context) {
    private val appContext = context.applicationContext

    /** Returns false rather than overwriting unreadable existing feedback. */
    fun append(event: JSONObject): Boolean = synchronized(LOCK) {
        runCatching {
            val participantId = event.optString("participant_id")
            ParticipantId(participantId)
            val prefs = appContext.getSharedPreferences("alert_feedback:$participantId", Context.MODE_PRIVATE)
            val prior = JSONArray(prefs.getString(KEY_EVENTS, "[]"))
            val eventId = event.optString("event_id")
            val response = event.optString("user_response")
            if (eventId.isNotEmpty() && (0 until prior.length()).any { index ->
                    val existing = prior.getJSONObject(index)
                    existing.optString("event_id") == eventId &&
                        existing.optString("user_response") == response
                }) return@synchronized true
            val updated = JSONArray()
            val first = (prior.length() - MAX_EVENTS + 1).coerceAtLeast(0)
            for (index in first until prior.length()) updated.put(prior.getJSONObject(index))
            updated.put(JSONObject(event.toString()))
            prefs.edit().putString(KEY_EVENTS, updated.toString()).commit()
        }.getOrDefault(false)
    }

    companion object {
        private val LOCK = Any()
        private const val KEY_EVENTS = "events"
        private const val MAX_EVENTS = 500
    }
}
