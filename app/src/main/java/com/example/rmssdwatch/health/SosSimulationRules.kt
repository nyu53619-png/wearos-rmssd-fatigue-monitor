package com.example.rmssdwatch.health

/** Safety rules for restoring/countdown completion of either Level 3 trigger path. */
object SosSimulationRules {
    const val FALLBACK_EVENT_TYPE = "sos_simulation"

    fun restoreSource(raw: String?): WarningTriggerSource = runCatching {
        WarningTriggerSource.valueOf(raw ?: WarningTriggerSource.DEMO_MANUAL.name)
    }.getOrDefault(WarningTriggerSource.DEMO_MANUAL)

    /** Countdown expiry records a local simulation event only; it has no external action. */
    fun externalCommunicationEnabled(): Boolean = false
}
