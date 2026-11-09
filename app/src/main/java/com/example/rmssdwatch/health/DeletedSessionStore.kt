package com.example.rmssdwatch.health

import android.content.Context
import org.json.JSONArray

/** Durable deletion markers hide a session immediately, even if cleanup is interrupted. */
class DeletedSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("deleted_sessions", Context.MODE_PRIVATE)

    fun ids(participantId: String): Set<String>? = runCatching {
        ParticipantId(participantId)
        val array = JSONArray(prefs.getString("sessions:$participantId", "[]"))
        (0 until array.length()).map { array.getString(it) }.toSet()
    }.getOrNull()

    fun mark(participantId: String, sessionId: String): Boolean = synchronized(LOCK) {
        if (sessionId.isBlank()) return@synchronized false
        val prior = ids(participantId) ?: return@synchronized false
        prefs.edit().putString("sessions:$participantId", JSONArray((prior + sessionId).sorted()).toString()).commit()
    }

    private companion object { val LOCK = Any() }
}
