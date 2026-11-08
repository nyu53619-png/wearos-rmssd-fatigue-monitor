package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RmssdCalculatorTest {
    @Test
    fun calculatesRmssdFromIbiValues() {
        assertEquals(10.0, RmssdCalculator.fromIbiMilliseconds(listOf(800, 810, 800))!!, 0.001)
    }

    @Test
    fun returnsNullWhenThereAreNotEnoughIbiValues() {
        assertNull(RmssdCalculator.fromIbiMilliseconds(listOf(800)))
    }
}
