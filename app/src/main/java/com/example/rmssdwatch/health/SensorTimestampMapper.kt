package com.example.rmssdwatch.health

/** Maps either SDK millisecond clock domain onto elapsed time so delayed batches cannot look fresh. */
object SensorTimestampMapper {
    fun toElapsedMillis(
        sensorTimestampMillis: Long,
        nowWallMillis: Long,
        nowElapsedMillis: Long,
    ): Long? {
        if (sensorTimestampMillis <= 0L || nowWallMillis <= 0L || nowElapsedMillis < 0L) return null
        val ageMillis = if (sensorTimestampMillis <= nowElapsedMillis + 2_000L) {
            nowElapsedMillis - sensorTimestampMillis
        } else {
            nowWallMillis - sensorTimestampMillis
        }
        if (ageMillis < -2_000L || ageMillis > nowElapsedMillis) return null
        return nowElapsedMillis - ageMillis.coerceAtLeast(0L)
    }
}
