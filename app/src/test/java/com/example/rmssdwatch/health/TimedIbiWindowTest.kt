package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TimedIbiWindowTest {
    @Test
    fun retainedWindowBecomesStaleWithoutNewIbiSamples() {
        val window = TimedIbiWindow()
        window.addAll(1_000L, List(10) { 800 + it })

        val stillRetained = window.addAll(16_001L, emptyList())
        assertEquals(10, stillRetained.validSampleCount)
        assertFalse(stillRetained.hasRecentSample(16_001L, 15_000L))
        assertTrue(stillRetained.hasMinimumSamples(10))

        val freshAgain = window.add(16_002L, 810)
        assertTrue(freshAgain.hasRecentSample(16_002L, 15_000L))
    }

    @Test
    fun emptySnapshotHasNoRmssdAndIsNotReady() {
        val snapshot = TimedIbiWindow().snapshot(nowMillis = 0L)

        assertEquals(0, snapshot.validSampleCount)
        assertNull(snapshot.rmssdMs)
        assertFalse(snapshot.hasMinimumSamples(10))
    }

    @Test
    fun calculatesRmssdInInsertionOrder() {
        val window = TimedIbiWindow()
        window.add(1_000L, 800)
        window.add(2_000L, 810)
        val snapshot = window.add(3_000L, 800)

        assertEquals(3, snapshot.validSampleCount)
        assertEquals(10.0, snapshot.rmssdMs!!, 0.001)
        assertEquals(listOf(800, 810, 800), snapshot.samples.map { it.ibiMillis })
    }

    @Test
    fun constantIbiValuesProduceZeroRmssd() {
        val snapshot = TimedIbiWindow().addAll(1_000L, List(10) { 800 })

        assertEquals(10, snapshot.validSampleCount)
        assertEquals(0.0, snapshot.rmssdMs!!, 0.0)
    }

    @Test
    fun addAllPreservesSdkBatchOrderAtTheSameTimestamp() {
        val snapshot = TimedIbiWindow().addAll(
            timestampMillis = 5_000L,
            ibiMilliseconds = listOf(800, 805, 795),
        )

        assertEquals(listOf(800, 805, 795), snapshot.samples.map { it.ibiMillis })
        assertEquals(3, snapshot.validSampleCount)
    }

    @Test
    fun samplesOlderThanWindowAreEvicted() {
        val window = TimedIbiWindow(durationMillis = 60_000L)
        window.add(1_000L, 800)
        window.add(20_000L, 810)

        val snapshot = window.snapshot(nowMillis = 61_001L)

        assertEquals(listOf(810), snapshot.samples.map { it.ibiMillis })
        assertNull(snapshot.rmssdMs)
    }

    @Test
    fun sampleExactlyOnCutoffBoundaryIsRetained() {
        val window = TimedIbiWindow(durationMillis = 60_000L)
        window.add(1_000L, 800)
        window.add(2_000L, 810)

        val snapshot = window.snapshot(nowMillis = 61_000L)

        assertEquals(listOf(800, 810), snapshot.samples.map { it.ibiMillis })
    }

    @Test
    fun addingNewSampleAlsoEvictsExpiredSamples() {
        val window = TimedIbiWindow(durationMillis = 10_000L)
        window.add(1_000L, 800)
        window.add(5_000L, 810)

        val snapshot = window.add(12_000L, 820)

        assertEquals(listOf(810, 820), snapshot.samples.map { it.ibiMillis })
    }

    @Test
    fun readinessUsesRequestedMinimumSampleCount() {
        val window = TimedIbiWindow()
        val snapshot = window.addAll(1_000L, List(10) { 800 + it })

        assertTrue(snapshot.hasMinimumSamples(10))
        assertFalse(snapshot.hasMinimumSamples(11))
    }

    @Test
    fun insufficientSamplesMayHaveRmssdButAreNotPolicyReady() {
        val window = TimedIbiWindow()
        val snapshot = window.addAll(1_000L, listOf(800, 810))

        assertEquals(10.0, snapshot.rmssdMs!!, 0.001)
        assertFalse(snapshot.hasMinimumSamples(10))
    }

    @Test
    fun clearRemovesSamplesAndAllowsNewTimeline() {
        val window = TimedIbiWindow()
        window.addAll(10_000L, listOf(800, 810, 800))

        window.clear()
        val snapshot = window.add(1_000L, 900)

        assertEquals(1, window.size)
        assertEquals(listOf(900), snapshot.samples.map { it.ibiMillis })
        assertNull(snapshot.rmssdMs)
    }

    @Test
    fun outOfOrderTimestampIsRejectedWithoutMutatingWindow() {
        val window = TimedIbiWindow()
        window.add(2_000L, 800)

        assertThrows(IllegalArgumentException::class.java) {
            window.add(1_999L, 810)
        }

        assertEquals(1, window.size)
        assertEquals(listOf(800), window.snapshot(2_000L).samples.map { it.ibiMillis })
    }

    @Test
    fun invalidIbiValuesAreRejected() {
        val window = TimedIbiWindow()

        assertThrows(IllegalArgumentException::class.java) { window.add(1_000L, 0) }
        assertThrows(IllegalArgumentException::class.java) {
            window.addAll(1_000L, listOf(800, -1, 810))
        }
        assertEquals(0, window.size)
    }

    @Test
    fun invalidConfigurationAndReadinessMinimumAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { TimedIbiWindow(0L) }

        val snapshot = TimedIbiWindow().snapshot(0L)
        assertThrows(IllegalArgumentException::class.java) { snapshot.hasMinimumSamples(1) }
    }
}

