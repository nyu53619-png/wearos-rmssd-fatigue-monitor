package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineCalibratorTest {
    @Test
    fun warmupWaitsForFullWindowAfterFirstUsableReading() {
        val warmup = BaselineWarmup()
        assertEquals(60L, warmup.observeUsable(10_000L).secondsRemaining)
        repeat(5) { index -> warmup.observeUsable(20_000L + index * 10_000L) }
        assertFalse(warmup.observeUsable(69_999L).ready)
        val ready = warmup.observeUsable(70_000L)
        assertTrue(ready.ready)
        assertEquals(0L, ready.secondsRemaining)
    }

    @Test
    fun warmupRestartsAfterLongSignalGap() {
        val warmup = BaselineWarmup()
        warmup.observeUsable(1_000L)
        val restarted = warmup.observeUsable(17_001L)
        assertTrue(restarted.restartedAfterGap)
        assertFalse(restarted.ready)
        assertEquals(60L, restarted.secondsRemaining)
        warmup.reset()
        assertEquals(60L, warmup.observeUsable(100_000L).secondsRemaining)
    }

    @Test
    fun defaultCalibrationUsesThirtyReadingsAndKeepsTheMedianFixed() {
        val calibrator = BaselineCalibrator()
        repeat(29) { index ->
            assertFalse(calibrator.add(observation(rmssd = 40.0 + index)).isComplete)
        }
        val completed = calibrator.add(observation(rmssd = 69.0)).completedBaseline!!
        assertEquals(30, calibrator.requiredObservations)
        assertEquals(54.5, completed.rmssdMs, 0.001)
        assertEquals(completed, calibrator.add(observation(rmssd = 1_000.0)).completedBaseline)
    }

    @Test
    fun remainsIncompleteUntilRequiredObservationCount() {
        val calibrator = BaselineCalibrator(requiredObservations = 3)

        repeat(2) { index ->
            val progress = calibrator.add(observation(rmssd = 50.0 + index))
            assertFalse(progress.isComplete)
            assertNull(progress.completedBaseline)
            assertEquals(index + 1, progress.collected)
        }

        assertFalse(calibrator.isComplete)
    }

    @Test
    fun completesAtRequiredObservationCountUsingMedians() {
        val calibrator = BaselineCalibrator(requiredObservations = 3)
        calibrator.add(observation(rmssd = 20.0, heartRate = 80.0, skin = 34.0, ambient = 24.0))
        calibrator.add(observation(rmssd = 100.0, heartRate = 60.0, skin = 32.0, ambient = 22.0))
        val progress = calibrator.add(
            observation(rmssd = 50.0, heartRate = 70.0, skin = 33.0, ambient = 23.0),
        )

        assertTrue(progress.isComplete)
        assertTrue(calibrator.isComplete)
        assertEquals(3, progress.collected)
        assertEquals(50.0, progress.completedBaseline!!.rmssdMs, 0.001)
        assertEquals(70.0, progress.completedBaseline.heartRateBpm, 0.001)
        assertEquals(33.0, progress.completedBaseline.skinTemperatureC!!, 0.001)
        assertEquals(23.0, progress.completedBaseline.ambientTemperatureC!!, 0.001)
    }

    @Test
    fun evenObservationCountUsesMeanOfMiddleValues() {
        val calibrator = BaselineCalibrator(requiredObservations = 4)
        listOf(40.0, 10.0, 30.0, 20.0).forEach {
            calibrator.add(observation(rmssd = it, heartRate = it + 50.0))
        }

        val baseline = calibrator.add(observation(rmssd = 999.0)).completedBaseline!!

        assertEquals(25.0, baseline.rmssdMs, 0.001)
        assertEquals(75.0, baseline.heartRateBpm, 0.001)
        assertEquals(4, calibrator.collectedObservations)
    }

    @Test
    fun missingTemperatureDoesNotBlockCardiacBaseline() {
        val calibrator = BaselineCalibrator(requiredObservations = 2)
        calibrator.add(observation(rmssd = 49.0, heartRate = 69.0, skin = null, ambient = null))
        val baseline = calibrator.add(
            observation(rmssd = 51.0, heartRate = 71.0, skin = null, ambient = null),
        ).completedBaseline!!

        assertEquals(50.0, baseline.rmssdMs, 0.001)
        assertEquals(70.0, baseline.heartRateBpm, 0.001)
        assertNull(baseline.skinTemperatureC)
        assertNull(baseline.ambientTemperatureC)
    }

    @Test
    fun optionalTemperatureMedianUsesOnlyAvailableValues() {
        val calibrator = BaselineCalibrator(requiredObservations = 3)
        calibrator.add(observation(skin = 32.0, ambient = null))
        calibrator.add(observation(skin = null, ambient = 22.0))
        val baseline = calibrator.add(observation(skin = 34.0, ambient = 24.0)).completedBaseline!!

        assertEquals(33.0, baseline.skinTemperatureC!!, 0.001)
        assertEquals(23.0, baseline.ambientTemperatureC!!, 0.001)
    }

    @Test
    fun additionalObservationsAfterCompletionAreIgnored() {
        val calibrator = BaselineCalibrator(requiredObservations = 2)
        calibrator.add(observation(rmssd = 40.0))
        val completed = calibrator.add(observation(rmssd = 60.0)).completedBaseline!!
        val repeated = calibrator.add(observation(rmssd = 1_000.0)).completedBaseline!!

        assertEquals(50.0, completed.rmssdMs, 0.001)
        assertEquals(completed, repeated)
        assertEquals(2, calibrator.collectedObservations)
    }

    @Test
    fun resetDiscardsCalibrationProgress() {
        val calibrator = BaselineCalibrator(requiredObservations = 2)
        calibrator.add(observation(rmssd = 40.0))

        calibrator.reset()

        assertEquals(0, calibrator.collectedObservations)
        assertFalse(calibrator.isComplete)
        assertFalse(calibrator.add(observation(rmssd = 60.0)).isComplete)
    }

    @Test
    fun rejectsInvalidConfigurationAndObservations() {
        assertThrows(IllegalArgumentException::class.java) { BaselineCalibrator(0) }
        assertThrows(IllegalArgumentException::class.java) {
            observation(rmssd = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            observation(heartRate = Double.NaN)
        }
    }

    @Test
    fun storedBaselineValidatesMetadata() {
        val baseline = WarningBaseline(rmssdMs = 50.0, heartRateBpm = 70.0)

        assertThrows(IllegalArgumentException::class.java) {
            StoredBaseline(baseline, createdAtMillis = 0L, observationCount = 30)
        }
        assertThrows(IllegalArgumentException::class.java) {
            StoredBaseline(baseline, createdAtMillis = 1L, observationCount = 0)
        }
    }

    private fun observation(
        rmssd: Double = 50.0,
        heartRate: Double = 70.0,
        skin: Double? = 33.0,
        ambient: Double? = 23.0,
    ) = BaselineObservation(
        rmssdMs = rmssd,
        heartRateBpm = heartRate,
        skinTemperatureC = skin,
        ambientTemperatureC = ambient,
    )
}

