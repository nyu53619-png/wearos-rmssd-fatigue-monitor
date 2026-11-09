package com.example.rmssdwatch.phone

import android.content.Context
import org.json.JSONArray

/** Persistent tombstones prevent late watch sync from restoring deleted sessions. */
class PhoneDeletedSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("deleted_sessions", Context.MODE_PRIVATE)

    fun ids(participantId: String): Set<String>? = runCatching {
        if (participantId.isBlank() || participantId == "LEGACY") return emptySet()
        require(participantId.matches(Regex("[A-Z][A-Z0-9_]{0,9}")))
        val array = JSONArray(prefs.getString("sessions:$participantId", "[]"))
        (0 until array.length()).map { array.getString(it) }.toSet()
    }.getOrNull()

    fun mark(participantId: String, sessionId: String): Boolean = synchronized(LOCK) {
        if (sessionId.isBlank()) return@synchronized false
        val prior = ids(participantId) ?: return@synchronized false
        prefs.edit().putString("sessions:$participantId", JSONArray((prior + sessionId).sorted()).toString()).commit()
    }

    fun recoverCleanup(context: Context) {
        prefs.all.keys.filter { it.startsWith("sessions:") }.forEach { key ->
            val participant = key.removePrefix("sessions:")
            ids(participant)?.forEach { session ->
                PhoneMeasurementStore(context).removeSession(participant, session)
                PhoneEventStore(context).removeSession(participant, session)
            }
        }
    }

    private companion object { val LOCK = Any() }
}
