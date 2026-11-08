package com.example.rmssdwatch.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneMeasurementMergeTest {
    private fun reading(timestamp: Long, bpm: Int = 70, rmssd: Double = 35.0) =
        PhoneMeasurement(timestamp, bpm, rmssd)

    @Test
    fun delayedSnapshotMergesChronologicallyAndPrefersIncomingDuplicate() {
        val current = listOf(reading(300), reading(200, bpm = 65))
        val incoming = listOf(reading(100), reading(200, bpm = 72), reading(400))

        assertEquals(
            listOf(reading(400), reading(300), reading(200, bpm = 72), reading(100)),
            PhoneMeasurementMerge.merge(current, incoming, capacity = 10),
        )
    }

    @Test
    fun fullHistoryKeepsNewestReadings() {
        val current = listOf(reading(4), reading(3), reading(2))
        assertEquals(
            listOf(reading(5), reading(4), reading(3)),
            PhoneMeasurementMerge.merge(current, listOf(reading(1), reading(5)), capacity = 3),
        )
    }

    @Test
    fun invalidOrOversizedSnapshotIsRejected() {
        val current = listOf(reading(10))
        assertNull(PhoneMeasurementMerge.merge(current, listOf(reading(0)), capacity = 2))
        assertNull(PhoneMeasurementMerge.merge(current, listOf(reading(11, bpm = 0)), capacity = 2))
        assertNull(PhoneMeasurementMerge.merge(current, listOf(reading(11, rmssd = Double.NaN)), capacity = 2))
        assertNull(PhoneMeasurementMerge.merge(current, listOf(reading(1), reading(2), reading(3)), capacity = 2))
    }
}
