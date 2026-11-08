package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SensorTimestampMapperTest {
    @Test fun delayedSdkPointRetainsItsAge() {
        assertEquals(50_000L, SensorTimestampMapper.toElapsedMillis(940_000L, 1_000_000L, 110_000L))
    }

    @Test fun recentPointMapsToElapsedClock() {
        assertEquals(109_000L, SensorTimestampMapper.toElapsedMillis(999_000L, 1_000_000L, 110_000L))
    }

    @Test fun elapsedClockPointsKeepTheirOriginalTimestamp() {
        assertEquals(109_000L, SensorTimestampMapper.toElapsedMillis(109_000L, 1_000_000L, 110_000L))
        assertEquals(50_000L, SensorTimestampMapper.toElapsedMillis(50_000L, 1_000_000L, 110_000L))
    }

    @Test fun implausibleTimestampsAreIgnored() {
        assertNull(SensorTimestampMapper.toElapsedMillis(0L, 1_000_000L, 110_000L))
        assertNull(SensorTimestampMapper.toElapsedMillis(1_010_000L, 1_000_000L, 110_000L))
        assertNull(SensorTimestampMapper.toElapsedMillis(800_000L, 1_000_000L, 110_000L))
    }

    @Test fun smallFutureClockSkewIsClampedToNow() {
        assertEquals(110_000L, SensorTimestampMapper.toElapsedMillis(1_001_000L, 1_000_000L, 110_000L))
    }
}
