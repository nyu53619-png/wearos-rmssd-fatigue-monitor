package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Test

class IbiDataParserTest {
    @Test
    fun rejectsMissingNonpositiveAndBadStatusValues() {
        assertEquals(
            listOf(800, 810),
            IbiDataParser.validValues(
                values = listOf(800, -1, 0, 810, 900),
                statuses = listOf(0, 0, 0, 0, -1),
            ),
        )
        assertEquals(emptyList<Int>(), IbiDataParser.validValues(null, listOf(0)))
    }

    @Test
    fun unpairedValuesDoNotBypassMissingQualityStatuses() {
        assertEquals(
            listOf(800),
            IbiDataParser.validValues(listOf(800, 810, 820), listOf(0)),
        )
    }
}
