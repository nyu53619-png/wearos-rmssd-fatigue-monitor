package com.example.rmssdwatch.health

import java.util.Locale

/** Pseudonymous study identifier. Never store participant names or contact details here. */
@JvmInline
value class ParticipantId(val value: String) {
    init {
        require(value.matches(Regex("[A-Z][A-Z0-9_]{0,9}")) && value != "LEGACY") {
            "Use 1-10 letters, digits or underscores; start with a letter"
        }
    }

    override fun toString(): String = value

    companion object {
        val DEFAULT = ParticipantId("P01")
        fun fromInput(input: String): ParticipantId = ParticipantId(input.trim().uppercase(Locale.ROOT))
    }
}
