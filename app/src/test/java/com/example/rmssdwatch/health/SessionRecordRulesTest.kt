package com.example.rmssdwatch.health

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionRecordRulesTest {
    @Test fun deletionMatchesBothParticipantAndSession() {
        assertTrue(SessionRecordRules.belongsTo("P01", "session-a", "P01", "session-a"))
        assertFalse(SessionRecordRules.belongsTo("P02", "session-a", "P01", "session-a"))
        assertFalse(SessionRecordRules.belongsTo("P01", "session-b", "P01", "session-a"))
        assertFalse(SessionRecordRules.belongsTo("P01", "", "P01", ""))
    }
}
