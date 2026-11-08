package com.example.rmssdwatch.health

/**
 * Engineering-prototype thresholds for relative changes from a personal resting baseline.
 * These values are not clinical limits and must not be used for diagnosis.
 */
data class WarningPolicy(
    val minimumValidIbiSamples: Int = 10,
    val mildRmssdDropPercent: Double = 20.0,
    val severeRmssdDropPercent: Double = 40.0,
    val extremeRmssdDropPercent: Double = 60.0,
    val elevatedHeartRatePercent: Double = 25.0,
    val extremeHeartRateRisePercent: Double = 40.0,
    val mildSkinTemperatureDeltaC: Double = 1.5,
    val severeSkinTemperatureDeltaC: Double = 3.0,
    val extremeSkinTemperatureDeltaC: Double = 4.0,
    val mildPersistenceWindows: Int = 3,
    val severePersistenceWindows: Int = 3,
    val extremePersistenceWindows: Int = 3,
    val deescalationPersistenceWindows: Int = 3,
    val alertCooldownMillis: Long = 60_000L,
) {
    init {
        require(minimumValidIbiSamples >= 2)
        require(mildRmssdDropPercent in 0.0..100.0)
        require(severeRmssdDropPercent > mildRmssdDropPercent)
        require(extremeRmssdDropPercent > severeRmssdDropPercent)
        require(elevatedHeartRatePercent >= 0.0)
        require(extremeHeartRateRisePercent > elevatedHeartRatePercent)
        require(mildSkinTemperatureDeltaC >= 0.0)
        require(severeSkinTemperatureDeltaC > mildSkinTemperatureDeltaC)
        require(extremeSkinTemperatureDeltaC > severeSkinTemperatureDeltaC)
        require(mildPersistenceWindows > 0)
        require(severePersistenceWindows > 0)
        require(extremePersistenceWindows > 0)
        require(deescalationPersistenceWindows > 0)
        require(alertCooldownMillis >= 0L)
    }
}

data class WarningBaseline(
    val rmssdMs: Double,
    val heartRateBpm: Double,
    val skinTemperatureC: Double? = null,
    val ambientTemperatureC: Double? = null,
) {
    init {
        require(rmssdMs.isFinite() && rmssdMs > 0.0)
        require(heartRateBpm.isFinite() && heartRateBpm > 0.0)
        require(skinTemperatureC == null || skinTemperatureC.isFinite())
        require(ambientTemperatureC == null || ambientTemperatureC.isFinite())
    }
}

data class WarningSample(
    val timestampMillis: Long,
    val rmssdMs: Double,
    val heartRateBpm: Double,
    val validIbiSampleCount: Int,
    val skinTemperatureC: Double? = null,
    val ambientTemperatureC: Double? = null,
)

