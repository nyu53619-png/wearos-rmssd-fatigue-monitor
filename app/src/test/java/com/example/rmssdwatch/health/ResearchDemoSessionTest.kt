package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchDemoSessionTest {
    @Test
    fun levelOneUsesThreeSyntheticWindowsAndDispatchesLevelOneHaptic() {
        val dispatched = mutableListOf<Int>()
        val demo = ResearchDemoSession(dispatched::add)

        val alert = demo.run(level = 1, startTimestampMillis = 1_000L)

        assertNotNull(alert)
        assertEquals(1, alert!!.level)
        assertEquals(37.5, alert.rmssdMs, 0.0)
        assertEquals(25.0, alert.deviationPercent, 0.001)
        assertEquals(listOf(1), dispatched)
        assertTrue(demo.isActive())
    }

    @Test
    fun levelTwoUsesFortyFivePercentDropAndDispatchesDoublePulseLevel() {
        val dispatched = mutableListOf<Int>()
        val demo = ResearchDemoSession(dispatched::add)

        val alert = demo.run(level = 2, startTimestampMillis = 5_000L)

        assertNotNull(alert)
        assertEquals(2, alert!!.level)
        assertEquals(27.5, alert.rmssdMs, 0.0)
        assertEquals(45.0, alert.deviationPercent, 0.001)
        assertEquals(listOf(2), dispatched)
    }

    @Test
    fun invalidLevelsAndReentryDuringAlertAreRejected() {
        val demo = ResearchDemoSession {}
        assertNull(demo.run(level = 3, startTimestampMillis = 1_000L))
        assertNotNull(demo.run(level = 1, startTimestampMillis = 1_000L))
        assertNull(demo.run(level = 2, startTimestampMillis = 2_000L))
    }

    @Test
    fun freshDemoAfterFeedbackStartsFromAColdStateAndDispatchesAgain() {
        val dispatched = mutableListOf<Int>()
        val demo = ResearchDemoSession(dispatched::add)
        assertNotNull(demo.run(level = 1, startTimestampMillis = 1_000L))
        assertTrue(demo.recordFeedback("Normal", 50_000L))
        demo.cleanup()

        val repeated = demo.run(level = 1, startTimestampMillis = 100_000L)

        assertNotNull(repeated)
        assertEquals(2, dispatched.size)
    }

    @Test
    fun feedbackIsKeptInDemoMemoryAndCleanupClearsIt() {
        val demo = ResearchDemoSession {}
        assertNotNull(demo.run(level = 1, startTimestampMillis = 1_000L))

        assertTrue(demo.recordFeedback("Not well", 50_000L))
        assertFalse(demo.isActive())
        assertEquals(listOf(ResearchDemoSession.Feedback(1, "Not well", 50_000L)), demo.feedbackSnapshot())

        demo.cleanup()

        assertTrue(demo.feedbackSnapshot().isEmpty())
        assertFalse(demo.recordFeedback("Normal", 51_000L))
    }

    @Test
    fun hapticPatternHelperMatchesExistingLevelOneAndTwoPatterns() {
        assertTrue(WarningHapticPattern.forLevel(1).contentEquals(longArrayOf(0, 120)))
        assertTrue(WarningHapticPattern.forLevel(2).contentEquals(longArrayOf(0, 250, 120, 250)))
    }
}
