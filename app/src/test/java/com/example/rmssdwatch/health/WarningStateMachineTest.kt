package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WarningStateMachineTest {
    private lateinit var machine: WarningStateMachine
    private val baseline = WarningBaseline(
        rmssdMs = 50.0,
        heartRateBpm = 70.0,
        skinTemperatureC = 33.0,
    )
    private var timestamp = 1_000L

    @Before
    fun setUp() {
        machine = WarningStateMachine()
        timestamp = 1_000L
    }

    @Test
    fun normalValuesRemainAtLevelZero() {
        repeat(5) {
            val result = evaluate(rmssd = 50.0, heartRate = 70.0, skinTemperature = 33.0)
            assertTrue(result.accepted)
            assertEquals(WarningLevel.NORMAL, result.level)
            assertEquals(WarningLevel.NORMAL, result.candidateLevel)
            assertNull(result.transition)
        }
    }

    @Test
    fun rmssdDropTransitionsFromNormalToLevelOneAfterThreeWindows() {
        repeat(2) { index ->
            val result = evaluate(rmssd = 39.0)
            assertEquals(WarningLevel.NORMAL, result.level)
            assertEquals(WarningLevel.MILD, result.candidateLevel)
            assertEquals(index + 1, result.candidateWindowCount)
            assertNull(result.transition)
        }

        val result = evaluate(rmssd = 39.0)

        assertEquals(WarningLevel.MILD, result.level)
        assertEquals(WarningLevel.NORMAL, result.transition?.from)
        assertEquals(WarningLevel.MILD, result.transition?.to)
        assertEquals(WarningReason.MILD_RMSSD_OR_TEMPERATURE_DEVIATION, result.transition?.reason)
        assertTrue(result.transition?.shouldNotifyUser == true)
        assertEquals(22.0, result.metrics!!.rmssdDropPercent, 0.001)
    }

    @Test
    fun zeroRmssdIsEvaluatedAgainstAPositiveBaselineWithoutCrashing() {
        repeat(2) {
            val result = evaluate(rmssd = 0.0)
            assertTrue(result.accepted)
            assertEquals(WarningLevel.NORMAL, result.level)
            assertEquals(100.0, result.metrics!!.rmssdDropPercent, 0.001)
        }

        val result = evaluate(rmssd = 0.0)
        assertEquals(WarningLevel.MODERATE, result.level)
        assertTrue(result.transition?.shouldNotifyUser == true)
    }

    @Test
    fun temperatureDeviationCanTransitionToLevelOne() {
        repeat(3) { evaluate(skinTemperature = 34.6) }

        assertEquals(WarningLevel.MILD, machine.currentLevel)
    }

    @Test
    fun levelOneTransitionsToLevelTwoAfterThreeSevereWindows() {
        enterLevelOne()

        repeat(2) {
            val result = evaluate(rmssd = 29.0)
            assertEquals(WarningLevel.MILD, result.level)
            assertEquals(WarningLevel.MODERATE, result.candidateLevel)
        }

        val result = evaluate(rmssd = 29.0)

        assertEquals(WarningLevel.MODERATE, result.level)
        assertEquals(WarningLevel.MILD, result.transition?.from)
        assertEquals(WarningLevel.MODERATE, result.transition?.to)
        assertTrue(result.transition?.shouldNotifyUser == true)
    }

    @Test
    fun severeTemperatureDeviationCanTransitionToLevelTwo() {
        repeat(3) { evaluate(skinTemperature = 36.1) }

        assertEquals(WarningLevel.MODERATE, machine.currentLevel)
    }

    @Test
    fun levelTwoTransitionsToLevelThreeAfterThreeExtremeWindows() {
        enterLevelTwo()

        repeat(2) {
            val result = evaluate(rmssd = 19.0, heartRate = 99.0)
            assertEquals(WarningLevel.MODERATE, result.level)
            assertEquals(WarningLevel.SOS_SIMULATION, result.candidateLevel)
        }

        val result = evaluate(rmssd = 19.0, heartRate = 99.0)

        assertEquals(WarningLevel.SOS_SIMULATION, result.level)
        assertEquals(WarningLevel.MODERATE, result.transition?.from)
        assertEquals(WarningLevel.SOS_SIMULATION, result.transition?.to)
        assertEquals(WarningReason.EXTREME_COMBINED_DEVIATION, result.transition?.reason)
        assertEquals(WarningTriggerSource.LIVE_SENSOR, result.transition?.source)
        assertTrue(result.transition?.shouldNotifyUser == true)
    }

    @Test
    fun extremeTemperatureAndElevatedHeartRateCanTransitionToLevelThree() {
        repeat(3) { evaluate(heartRate = 90.0, skinTemperature = 37.1) }

        assertEquals(WarningLevel.SOS_SIMULATION, machine.currentLevel)
    }

    @Test
    fun interruptedCandidatesDoNotSatisfyPersistenceRequirement() {
        evaluate(rmssd = 39.0)
        evaluate(rmssd = 39.0)
        val interruption = evaluate(rmssd = 50.0)

        assertEquals(WarningLevel.NORMAL, interruption.level)
        assertEquals(0, interruption.candidateWindowCount)

        repeat(2) { evaluate(rmssd = 39.0) }
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)

        evaluate(rmssd = 39.0)
        assertEquals(WarningLevel.MILD, machine.currentLevel)
    }

    @Test
    fun insufficientIbiSignalCannotTriggerAnAlert() {
        repeat(5) {
            val result = evaluate(rmssd = 10.0, heartRate = 120.0, validIbiCount = 9)
            assertFalse(result.accepted)
            assertEquals(WarningReason.INSUFFICIENT_SIGNAL, result.reason)
            assertEquals(WarningLevel.NORMAL, result.level)
            assertNull(result.transition)
        }
    }

    @Test
    fun insufficientIbiSignalDoesNotCountAsRecovery() {
        enterLevelOne()

        repeat(5) {
            val result = evaluate(rmssd = 50.0, validIbiCount = 3)
            assertFalse(result.accepted)
            assertEquals(WarningLevel.MILD, result.level)
        }

        repeat(2) {
            assertEquals(WarningLevel.MILD, evaluate(rmssd = 50.0).level)
        }
        assertEquals(WarningLevel.NORMAL, evaluate(rmssd = 50.0).level)
    }

    @Test
    fun missingReadingBreaksPendingEscalationWithoutRecovering() {
        evaluate(rmssd = 39.0)
        evaluate(rmssd = 39.0)
        val missing = machine.onInsufficientSignal()
        assertFalse(missing.accepted)
        assertEquals(WarningLevel.NORMAL, missing.level)
        repeat(2) { evaluate(rmssd = 39.0) }
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)
        evaluate(rmssd = 39.0)
        assertEquals(WarningLevel.MILD, machine.currentLevel)

        machine.onInsufficientSignal()
        assertEquals(WarningLevel.MILD, machine.currentLevel)
    }

    @Test
    fun invalidMissingEquivalentValuesAreRejectedWithoutChangingState() {
        enterLevelOne()

        assertThrows(IllegalArgumentException::class.java) {
            evaluate(rmssd = Double.NaN)
        }
        assertEquals(WarningLevel.MILD, machine.currentLevel)
    }

    @Test
    fun repeatedWindowsAtSameLevelDoNotCreateRepeatedNotifications() {
        enterLevelOne()

        repeat(5) {
            val result = evaluate(rmssd = 39.0)
            assertEquals(WarningLevel.MILD, result.level)
            assertNull(result.transition)
        }
    }

    @Test
    fun cooldownSuppressesRapidReentryAtTheSameLevel() {
        val firstAlert = enterLevelOne()
        assertTrue(firstAlert.transition?.shouldNotifyUser == true)

        repeat(3) { evaluate(rmssd = 50.0) }
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)

        repeat(2) { evaluate(rmssd = 39.0) }
        val reentry = evaluate(rmssd = 39.0)

        assertEquals(WarningLevel.MILD, reentry.level)
        assertNotNull(reentry.transition)
        assertFalse(reentry.transition!!.shouldNotifyUser)
        assertTrue(reentry.cooldownRemainingMillis > 0L)
    }

    @Test
    fun escalationBypassesActiveCooldown() {
        enterLevelOne()

        repeat(2) { evaluate(rmssd = 29.0) }
        val escalation = evaluate(rmssd = 29.0)

        assertEquals(WarningLevel.MODERATE, escalation.level)
        assertTrue(escalation.transition?.shouldNotifyUser == true)
    }

    @Test
    fun higherLevelAfterRecoveryBypassesPreviousLowerLevelCooldown() {
        enterLevelOne()
        repeat(3) { evaluate(rmssd = 50.0) }
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)

        repeat(2) { evaluate(rmssd = 29.0) }
        val escalation = evaluate(rmssd = 29.0)

        assertEquals(WarningLevel.MODERATE, escalation.transition?.to)
        assertTrue(escalation.transition?.shouldNotifyUser == true)
    }

    @Test
    fun extremeTransitionAfterRecoveryRequestsCountdown() {
        enterLevelOne()
        repeat(3) { evaluate(rmssd = 50.0) }
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)

        repeat(2) { evaluate(rmssd = 19.0, heartRate = 99.0) }
        val extreme = evaluate(rmssd = 19.0, heartRate = 99.0)

        assertEquals(WarningLevel.SOS_SIMULATION, extreme.transition?.to)
        assertTrue(extreme.transition?.shouldNotifyUser == true)
    }

    @Test
    fun manualSosHasDemoManualSource() {
        val transition = machine.activateManualSos(nextTimestamp())
        assertEquals(WarningLevel.SOS_SIMULATION, transition.to)
        assertTrue(transition.shouldNotifyUser)
        assertEquals(WarningTriggerSource.DEMO_MANUAL, transition.source)
    }

    @Test
    fun insufficientSignalBreaksExtremePersistenceAndCannotTriggerLevelThree() {
        enterLevelTwo()
        repeat(2) { evaluate(rmssd = 19.0, heartRate = 99.0) }
        assertFalse(machine.onInsufficientSignal().accepted)
        repeat(2) { assertEquals(WarningLevel.MODERATE, evaluate(rmssd = 19.0, heartRate = 99.0).level) }
        assertEquals(WarningLevel.SOS_SIMULATION, evaluate(rmssd = 19.0, heartRate = 99.0).level)
    }

    @Test
    fun liveAndManualCountdownRestorationRemainDistinct() {
        machine.restoreSosSimulation(WarningTriggerSource.LIVE_SENSOR)
        assertEquals(WarningLevel.NORMAL, evaluate(rmssd = 50.0).candidateLevel)

        machine.resetSession()
        machine.restoreSosSimulation(WarningTriggerSource.DEMO_MANUAL)
        val held = evaluate(rmssd = 50.0)
        assertEquals(WarningLevel.SOS_SIMULATION, held.level)
        assertEquals(WarningReason.MANUAL_SOS_SIMULATION, held.reason)
    }

    @Test
    fun reentryAfterCooldownProducesANewNotification() {
        enterLevelOne()
        repeat(3) { evaluate(rmssd = 50.0) }
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)

        timestamp += 60_000L
        repeat(2) { evaluate(rmssd = 39.0) }
        val reentry = evaluate(rmssd = 39.0)

        assertTrue(reentry.transition?.shouldNotifyUser == true)
    }

    @Test
    fun recoveryRequiresThreeConsecutiveNormalWindows() {
        enterLevelTwo()

        repeat(2) {
            val result = evaluate(rmssd = 50.0, heartRate = 70.0)
            assertEquals(WarningLevel.MODERATE, result.level)
            assertNull(result.transition)
        }

        val recovered = evaluate(rmssd = 50.0, heartRate = 70.0)

        assertEquals(WarningLevel.NORMAL, recovered.level)
        assertEquals(WarningLevel.MODERATE, recovered.transition?.from)
        assertEquals(WarningLevel.NORMAL, recovered.transition?.to)
        assertFalse(recovered.transition!!.shouldNotifyUser)
    }

    @Test
    fun deescalationCanProceedFromLevelThreeToTwoToOneToNormal() {
        enterLevelTwo()

        repeat(3) { evaluate(rmssd = 29.0) }
        assertEquals(WarningLevel.MODERATE, machine.currentLevel)

        repeat(3) { evaluate(rmssd = 39.0) }
        assertEquals(WarningLevel.MILD, machine.currentLevel)

        repeat(3) { evaluate(rmssd = 50.0) }
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)
    }

    @Test
    fun changingRecoveryCandidateRestartsHysteresisCounter() {
        enterLevelTwo()

        repeat(2) { evaluate(rmssd = 39.0) }
        evaluate(rmssd = 50.0)
        repeat(2) { evaluate(rmssd = 39.0) }

        assertEquals(WarningLevel.MODERATE, machine.currentLevel)
        evaluate(rmssd = 39.0)
        assertEquals(WarningLevel.MILD, machine.currentLevel)
    }

    @Test
    fun manualSosImmediatelyOverridesCooldownAndDismissalResetsState() {
        enterLevelOne()

        val activated = machine.activateManualSos(nextTimestamp())

        assertEquals(WarningLevel.MILD, activated.from)
        assertEquals(WarningLevel.SOS_SIMULATION, activated.to)
        assertEquals(WarningReason.MANUAL_SOS_SIMULATION, activated.reason)
        assertTrue(activated.shouldNotifyUser)
        assertEquals(WarningLevel.SOS_SIMULATION, machine.currentLevel)

        val whileActive = evaluate(rmssd = 50.0)
        assertEquals(WarningLevel.SOS_SIMULATION, whileActive.level)
        assertEquals(WarningReason.MANUAL_SOS_SIMULATION, whileActive.reason)

        val dismissed = machine.clearSosSimulation(nextTimestamp())

        assertEquals(WarningLevel.SOS_SIMULATION, dismissed.from)
        assertEquals(WarningLevel.NORMAL, dismissed.to)
        assertEquals(WarningReason.SOS_SIMULATION_DISMISSED, dismissed.reason)
        assertFalse(dismissed.shouldNotifyUser)
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)
    }

    @Test
    fun resetSessionClearsAlertStateCountersAndCooldown() {
        enterLevelOne()

        machine.resetSession()

        assertEquals(WarningLevel.NORMAL, machine.currentLevel)
        repeat(2) { evaluate(rmssd = 39.0) }
        assertEquals(WarningLevel.NORMAL, machine.currentLevel)
        val alert = evaluate(rmssd = 39.0)
        assertTrue(alert.transition?.shouldNotifyUser == true)
    }

    private fun enterLevelOne(): WarningEvaluation {
        evaluate(rmssd = 39.0)
        evaluate(rmssd = 39.0)
        return evaluate(rmssd = 39.0)
    }

    private fun enterLevelTwo(): WarningEvaluation {
        enterLevelOne()
        evaluate(rmssd = 29.0)
        evaluate(rmssd = 29.0)
        return evaluate(rmssd = 29.0)
    }

    private fun enterLevelThree(): WarningEvaluation {
        enterLevelTwo()
        machine.activateManualSos(nextTimestamp())
        return evaluate(rmssd = 50.0)
    }

    private fun evaluate(
        rmssd: Double = 50.0,
        heartRate: Double = 70.0,
        validIbiCount: Int = 10,
        skinTemperature: Double? = 33.0,
    ): WarningEvaluation = machine.evaluate(
        sample = WarningSample(
            timestampMillis = nextTimestamp(),
            rmssdMs = rmssd,
            heartRateBpm = heartRate,
            validIbiSampleCount = validIbiCount,
            skinTemperatureC = skinTemperature,
            ambientTemperatureC = 22.0,
        ),
        baseline = baseline,
    )

    private fun nextTimestamp(): Long = timestamp.also { timestamp += 1_000L }
}

