package com.example.rmssdwatch.health

/** Pseudonymous study identifier. Never store participant names or contact details here. */
@JvmInline
value class ParticipantId(val value: String) {
    init {
        require(value.matches(Regex("P\\d{2,}"))) { "Participant ID must look like P01" }
    }

    override fun toString(): String = value

    companion object { val DEFAULT = ParticipantId("P01") }
}
