package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SosSimulationRulesTest {
    @Test fun countdownRestoresRecordedTriggerSource() {
        assertEquals(WarningTriggerSource.LIVE_SENSOR, SosSimulationRules.restoreSource("LIVE_SENSOR"))
        assertEquals(WarningTriggerSource.DEMO_MANUAL, SosSimulationRules.restoreSource("DEMO_MANUAL"))
    }

    @Test fun legacyCountdownWithoutSourceRemainsManualDemo() {
        assertEquals(WarningTriggerSource.DEMO_MANUAL, SosSimulationRules.restoreSource(null))
    }

    @Test fun expirationIsSimulationOnlyAndHasNoExternalCommunication() {
        assertEquals("sos_simulation", SosSimulationRules.FALLBACK_EVENT_TYPE)
        assertFalse(SosSimulationRules.externalCommunicationEnabled())
    }
}
