package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ParticipantRegistryRulesTest {
    @Test fun normalizesAndValidatesCustomIds() {
        assertEquals("A01", ParticipantId.fromInput(" a01 ").value)
        assertEquals("STUDY07", ParticipantId.fromInput("study07").value)
        assertEquals("TEST_B", ParticipantId.fromInput("TEST_B").value)
        listOf("", "  ", "LEGACY", "A B", "1ABC", "ABCDEFGHIJK").forEach { input ->
            assertThrows(IllegalArgumentException::class.java) { ParticipantId.fromInput(input) }
        }
    }

    @Test fun preventsDuplicatesAndReuseOfRetiredIds() {
        assertFalse(ParticipantRegistryRules.canAdd("P01", listOf("P01", "P02"), emptyList()))
        assertFalse(ParticipantRegistryRules.canAdd("TEST_B", listOf("P01"), listOf("TEST_B")))
        assertTrue(ParticipantRegistryRules.canAdd("A01", listOf("P01"), emptyList()))
    }

    @Test fun switchingAndRecordingRequireIdleConfirmedRegisteredParticipant() {
        assertFalse(ParticipantRegistryRules.canSwitch(recording = true, prompt = false, sos = false))
        assertFalse(ParticipantRegistryRules.canSwitch(recording = false, prompt = true, sos = false))
        assertFalse(ParticipantRegistryRules.canSwitch(recording = false, prompt = false, sos = true))
        assertTrue(ParticipantRegistryRules.canSwitch(recording = false, prompt = false, sos = false))
        assertFalse(ParticipantRegistryRules.canRecord("P01", false, listOf("P01")))
        assertFalse(ParticipantRegistryRules.canRecord("P02", true, listOf("P01")))
        assertTrue(ParticipantRegistryRules.canRecord("P01", true, listOf("P01")))
    }
}
