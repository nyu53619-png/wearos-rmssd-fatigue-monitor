package com.example.rmssdwatch.health

object SessionRecordRules {
    fun belongsTo(recordParticipant: String, recordSession: String, participant: String, session: String): Boolean =
        recordParticipant == participant && recordSession == session && session.isNotBlank()
}
