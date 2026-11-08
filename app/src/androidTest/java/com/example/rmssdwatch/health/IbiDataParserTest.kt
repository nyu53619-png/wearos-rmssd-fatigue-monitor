package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Test

class IbiDataParserTest {
    @Test
    fun keepsOnlyNonZeroIbiValuesWithNormalStatus() {
        assertEquals(
            listOf(800, 810),
            IbiDataParser.validValues(
                values = listOf(800, 0, 810, 900),
                statuses = listOf(0, 0, 0, -1),
            ),
        )
    }

    @Test
    fun returnsEmptyWhenSdkListsAreMissing() {
        assertEquals(emptyList<Int>(), IbiDataParser.validValues(null, null))
    }
}
