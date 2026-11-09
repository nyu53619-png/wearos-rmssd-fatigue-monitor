package com.example.rmssdwatch.sync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Durable, bounded queue. Events are removed only after the phone acknowledges persistence. */
class EventOutbox(context: Context) {
    private val preferences = context.getSharedPreferences("watch_event_outbox", Context.MODE_PRIVATE)

    fun enqueue(event: JSONObject): Boolean = synchronized(LOCK) {
        val id = event.getString("event_id")
        UUID.fromString(id)
        val existing = read() ?: return@synchronized false
        if (existing.any { it.getString("event_id") == id }) return@synchronized true
        when (val decision = EventRetentionPolicy.decide(
            existing.map { it.optString("event_type") }, event.optString("event_type"), MAX_PENDING,
        )) {
            EventRetentionPolicy.Decision.Append -> write(existing + JSONObject(event.toString()))
            is EventRetentionPolicy.Decision.Evict -> {
                val retained = existing.toMutableList().apply { removeAt(decision.index) }
                write(retained + JSONObject(event.toString()))
            }
            EventRetentionPolicy.Decision.Reject -> false
        }
    }

    /** Null means corrupted storage; callers must not overwrite it or claim delivery. */
    fun pending(): List<JSONObject>? = synchronized(LOCK) { read() }

    fun acknowledge(eventId: String): Boolean = synchronized(LOCK) {
        UUID.fromString(eventId)
        val existing = read() ?: return@synchronized false
        write(existing.filterNot { it.getString("event_id") == eventId })
    }

    fun removeSession(participantId: String, sessionId: String): Boolean = synchronized(LOCK) {
        val existing = read() ?: return@synchronized false
        write(existing.filterNot {
            it.optString("participant_id") == participantId && it.optString("session_id") == sessionId
        })
    }

    private fun read(): List<JSONObject>? = runCatching {
        val array = JSONArray(preferences.getString(KEY_EVENTS, "[]"))
        List(array.length()) { index ->
            array.getJSONObject(index).also { UUID.fromString(it.getString("event_id")) }
        }
    }.getOrNull()

    private fun write(events: List<JSONObject>): Boolean {
        val array = JSONArray()
        events.forEach(array::put)
        return preferences.edit().putString(KEY_EVENTS, array.toString()).commit()
    }

    companion object {
        private val LOCK = Any()
        private const val KEY_EVENTS = "events"
        private const val MAX_PENDING = 500
    }
}
