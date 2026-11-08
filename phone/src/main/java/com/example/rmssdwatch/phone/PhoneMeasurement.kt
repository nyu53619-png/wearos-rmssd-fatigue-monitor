package com.example.rmssdwatch.phone

data class PhoneMeasurement(
    val timestamp: Long,
    val heartRateBpm: Int,
    val rmssdMs: Double,
    val participantId: String = "LEGACY",
    val sessionId: String = "",
)
