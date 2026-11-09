package com.example.rmssdwatch.phone

data class PhoneMeasurement(
    val timestamp: Long,
    val heartRateBpm: Int,
    val rmssdMs: Double,
    val participantId: String = "LEGACY",
    val sessionId: String = "",
    val baselineVersionId: String? = null,
    val baselineSnapshot: PhoneBaselineSnapshot? = null,
)

data class PhoneBaselineSnapshot(
    val rmssdMs: Double,
    val heartRateBpm: Double,
    val skinTemperatureC: Double? = null,
    val ambientTemperatureC: Double? = null,
)
