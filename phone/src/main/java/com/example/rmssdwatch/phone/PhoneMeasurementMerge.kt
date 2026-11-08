package com.example.rmssdwatch.phone

/** Pure merge rule for the phone's bounded completed-reading history. */
internal object PhoneMeasurementMerge {
    fun merge(
        current: List<PhoneMeasurement>,
        incoming: List<PhoneMeasurement>,
        capacity: Int,
    ): List<PhoneMeasurement>? {
        require(capacity > 0)
        if (incoming.size > capacity || incoming.any {
                it.timestamp <= 0L || it.heartRateBpm <= 0 ||
                    !it.rmssdMs.isFinite() || it.rmssdMs < 0.0
            }) return null
        return (incoming + current)
            .sortedByDescending { it.timestamp }
            .distinctBy { it.participantId to it.timestamp }
            .take(capacity)
    }
}
