package com.example.rmssdwatch.phone

internal object PhoneSessionDeletionRules {
    fun matches(recordParticipant: String, recordSession: String, participant: String, session: String): Boolean =
        recordParticipant == participant && recordSession == session && session.isNotBlank()

    fun isDeleted(participant: String, session: String, deleted: Set<String>): Boolean =
        participant != "LEGACY" && session.isNotBlank() && session in deleted
}
