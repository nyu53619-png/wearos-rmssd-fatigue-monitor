package com.example.rmssdwatch.health

import android.content.Context
import org.json.JSONArray

object ParticipantRegistryRules {
    fun canAdd(id: String, active: List<String>, retired: List<String>): Boolean =
        id !in active && id !in retired

    fun canSwitch(recording: Boolean, prompt: Boolean, sos: Boolean): Boolean =
        !recording && !prompt && !sos

    fun canRecord(id: String, confirmed: Boolean, active: List<String>): Boolean =
        confirmed && id in active
}

/** Retired IDs cannot be reused: their retained baseline and history stay inaccessible. */
class ParticipantRegistry(context: Context) {
    private val prefs = context.getSharedPreferences("participant_registry", Context.MODE_PRIVATE)

    fun ids(): List<String>? = read(KEY_IDS)

    fun add(raw: String): String? = synchronized(LOCK) {
        val id = runCatching { ParticipantId.fromInput(raw).value }.getOrNull() ?: return@synchronized null
        val active = ids() ?: return@synchronized null
        val retired = read(KEY_RETIRED) ?: return@synchronized null
        if (!ParticipantRegistryRules.canAdd(id, active, retired)) return@synchronized null
        if (!prefs.edit().putString(KEY_IDS, encode(active + id)).commit()) return@synchronized null
        id
    }

    /** Removes only the ID from the selector. All participant records are retained. */
    fun retire(id: String): Boolean = synchronized(LOCK) {
        ParticipantId(id)
        val active = ids() ?: return@synchronized false
        val retired = read(KEY_RETIRED) ?: return@synchronized false
        if (id !in active || active.size < 2) return@synchronized false
        prefs.edit()
            .putString(KEY_IDS, encode(active - id))
            .putString(KEY_RETIRED, encode(retired + id))
            .commit()
    }

    private fun read(key: String): List<String>? = runCatching {
        val fallback = if (key == KEY_IDS) DEFAULT_IDS else emptyList()
        val text = prefs.getString(key, null) ?: return fallback
        val array = JSONArray(text)
        List(array.length()) { index -> ParticipantId(array.getString(index)).value }
            .also { require(it.distinct().size == it.size) }
    }.getOrNull()

    private fun encode(ids: List<String>) = JSONArray(ids).toString()

    private companion object {
        val LOCK = Any()
        const val KEY_IDS = "active_ids"
        const val KEY_RETIRED = "retired_ids"
        val DEFAULT_IDS = (1..5).map { "P${it.toString().padStart(2, '0')}" }
    }
}
