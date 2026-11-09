package com.example.rmssdwatch.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSessionDeletionRulesTest {
    @Test fun deletionIsScopedToParticipantAndSession() {
        assertTrue(PhoneSessionDeletionRules.matches("P01", "s1", "P01", "s1"))
        assertFalse(PhoneSessionDeletionRules.matches("P02", "s1", "P01", "s1"))
        assertFalse(PhoneSessionDeletionRules.matches("P01", "s2", "P01", "s1"))
    }

    @Test fun lateSyncCannotRestoreDeletedSession() {
        assertTrue(PhoneSessionDeletionRules.isDeleted("P01", "s1", setOf("s1")))
        assertFalse(PhoneSessionDeletionRules.isDeleted("P02", "s1", emptySet()))
        assertFalse(PhoneSessionDeletionRules.isDeleted("LEGACY", "s1", setOf("s1")))
    }
}
