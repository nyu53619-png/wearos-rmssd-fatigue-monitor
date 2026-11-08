package com.example.rmssdwatch.health

data class TimedIbiSample(
    /** Monotonic time, such as Android's elapsedRealtime(), rather than wall-clock time. */
    val timestampMillis: Long,
    val ibiMillis: Int,
)

data class IbiWindowSnapshot(
    val samples: List<TimedIbiSample>,
    val rmssdMs: Double?,
) {
    val validSampleCount: Int = samples.size

    fun hasMinimumSamples(minimum: Int): Boolean {
        require(minimum >= 2)
        return validSampleCount >= minimum && rmssdMs != null
    }

    /** A retained 60-second value is unusable when the SDK has stopped providing new IBIs. */
    fun hasRecentSample(nowMillis: Long, maximumAgeMillis: Long): Boolean {
        require(nowMillis >= 0L)
        require(maximumAgeMillis >= 0L)
        val latest = samples.lastOrNull()?.timestampMillis ?: return false
        return latest <= nowMillis && nowMillis - latest <= maximumAgeMillis
    }
}

/**
 * Pure Kotlin rolling IBI window based on monotonic timestamps.
 *
 * Input quality/status filtering remains the responsibility of [IbiDataParser]. Samples exactly
 * on the cutoff boundary are retained. Out-of-order timestamps are rejected because accepting
 * them would make successive-difference ordering ambiguous.
 */
class TimedIbiWindow(
    val durationMillis: Long = 60_000L,
) {
    private val samples = ArrayDeque<TimedIbiSample>()
    private var latestTimestampMillis: Long? = null

    init {
        require(durationMillis > 0L)
    }

    val size: Int
        get() = samples.size

    fun add(timestampMillis: Long, ibiMillis: Int): IbiWindowSnapshot {
        require(timestampMillis >= 0L)
        require(ibiMillis > 0)
        ensureMonotonic(timestampMillis)

        samples.addLast(TimedIbiSample(timestampMillis, ibiMillis))
        latestTimestampMillis = timestampMillis
        evictExpired(timestampMillis)
        return createSnapshot()
    }

    fun addAll(timestampMillis: Long, ibiMilliseconds: List<Int>): IbiWindowSnapshot {
        require(timestampMillis >= 0L)
        require(ibiMilliseconds.all { it > 0 })
        ensureMonotonic(timestampMillis)

        ibiMilliseconds.forEach { samples.addLast(TimedIbiSample(timestampMillis, it)) }
        latestTimestampMillis = timestampMillis
        evictExpired(timestampMillis)
        return createSnapshot()
    }

    fun snapshot(nowMillis: Long): IbiWindowSnapshot {
        require(nowMillis >= 0L)
        ensureMonotonic(nowMillis)
        latestTimestampMillis = nowMillis
        evictExpired(nowMillis)
        return createSnapshot()
    }

    fun clear() {
        samples.clear()
        latestTimestampMillis = null
    }

    private fun ensureMonotonic(timestampMillis: Long) {
        val latest = latestTimestampMillis ?: return
        require(timestampMillis >= latest) {
            "IBI timestamps must be monotonic: $timestampMillis is earlier than $latest"
        }
    }

    private fun evictExpired(nowMillis: Long) {
        val cutoff = nowMillis - durationMillis
        while (samples.firstOrNull()?.timestampMillis?.let { it < cutoff } == true) {
            samples.removeFirst()
        }
    }

    private fun createSnapshot(): IbiWindowSnapshot {
        val copy = samples.toList()
        return IbiWindowSnapshot(
            samples = copy,
            rmssdMs = RmssdCalculator.fromIbiMilliseconds(copy.map { it.ibiMillis }),
        )
    }
}

