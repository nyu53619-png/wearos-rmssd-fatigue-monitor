package com.example.rmssdwatch.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineVersionRulesTest {
    private val baseline = WarningBaseline(42.0, 68.0, 33.0, 22.0)

    @Test fun versioningCreatesImmutableDistinctVersionIds() {
        val first = BaselineVersionRules.withVersion(record("legacy"), "v1")
        val second = BaselineVersionRules.withVersion(first, "v2")
        assertEquals("v1", first.versionId)
        assertEquals("v2", second.versionId)
        assertNotEquals(first.versionId, second.versionId)
        assertEquals(baseline, first.baseline)
    }

    @Test fun sessionLinkUsesVersionButNeverInfersLegacyVersion() {
        assertNull(BaselineVersionRules.sessionVersionId(record("legacy")))
        assertEquals("v1", BaselineVersionRules.sessionVersionId(record("v1")))
    }

    @Test fun embeddedVersionMustMatchStorageIdentity() {
        assertTrue(BaselineVersionRules.identityMatches("v1", "v1"))
        assertEquals(false, BaselineVersionRules.identityMatches("v1", "v2"))
        assertTrue(BaselineVersionRules.identityMatches("legacy", null))
        assertEquals(false, BaselineVersionRules.identityMatches("v1", null))
    }

    @Test fun legacyBaselineMustBeArchivedBeforeFirstPointerSwitch() {
        assertTrue(BaselineVersionRules.mustArchiveBeforeReplace(null, false, true))
        assertEquals(false, BaselineVersionRules.mustArchiveBeforeReplace("v1", true, true))
        assertEquals(false, BaselineVersionRules.mustArchiveBeforeReplace(null, false, false))
    }

    @Test fun cancelledFailedOrIncompleteRecalibrationCannotActivate() {
        assertEquals(false, BaselineRecalibrationRules.shouldActivateNewBaseline(12, 30, true))
        assertEquals(false, BaselineRecalibrationRules.shouldActivateNewBaseline(30, 30, false))
        assertTrue(BaselineRecalibrationRules.shouldActivateNewBaseline(30, 30, true))
    }

    @Test fun baselineOwnershipMustMatchParticipant() {
        assertTrue(BaselineVersionRules.belongsToParticipant(record("v1"), "P01"))
        assertEquals(false, BaselineVersionRules.belongsToParticipant(record("v1"), "P02"))
    }

    @Test fun legacySessionWithoutBaselineMetadataRemainsUnlinked() {
        val oldSession = SessionSummary("P01", "old-session", 1_700_000_000_000,
            1_700_000_001_000, 68.0, 42.0, 10)
        assertNull(oldSession.baselineVersionId)
        assertNull(oldSession.baselineSnapshot)
    }

    @Test fun newSessionCanKeepBaselineSnapshotAndVersion() {
        val current = record("v2")
        val session = SessionSummary("P01", "new-session", 1_700_000_000_000,
            1_700_000_001_000, 68.0, 42.0, 10,
            BaselineVersionRules.sessionVersionId(current), current.baseline)
        assertEquals("v2", session.baselineVersionId)
        assertEquals(baseline, session.baselineSnapshot)
    }

    @Test fun publisherArchivesLegacyBaselineBeforeSwitchingToNewVersion() {
        val storage = FakeBaselineStorage(mapOf("baseline:P01" to "old-baseline-json"))
        val saved = storage.publisher().publish("P01", "v2", "new-baseline-json")
        assertTrue(saved)
        assertEquals("old-baseline-json", storage.values["baseline_version:P01:legacy"])
        assertEquals("v2", storage.values["baseline_active:P01"])
        assertEquals("new-baseline-json", storage.values["baseline_version:P01:v2"])
    }

    @Test fun failedNewVersionWriteLeavesLegacyBaselineActive() {
        val storage = FakeBaselineStorage(mapOf("baseline:P01" to "old-baseline-json"), failKey = "baseline_version:P01:v2")
        assertEquals(false, storage.publisher().publish("P01", "v2", "new-baseline-json"))
        assertNull(storage.values["baseline_active:P01"])
        assertEquals("old-baseline-json", storage.values["baseline:P01"])
        assertEquals("old-baseline-json", storage.values["baseline_version:P01:legacy"])
    }

    @Test fun failedPointerSwitchDoesNotReplaceOldActiveBaseline() {
        val storage = FakeBaselineStorage(mapOf(
            "baseline_active:P01" to "v1",
            "baseline_version:P01:v1" to "old-baseline-json",
            "baseline:P01" to "old-baseline-json",
        ), failKey = "baseline_active:P01")
        assertEquals(false, storage.publisher().publish("P01", "v2", "new-baseline-json"))
        assertEquals("v1", storage.values["baseline_active:P01"])
        assertEquals("old-baseline-json", storage.values["baseline_version:P01:v1"])
        assertEquals("old-baseline-json", storage.values["baseline:P01"])
    }

    private fun record(version: String) = StoredBaseline(baseline, 1_700_000_000_000, 30, "P01", version)

    private class FakeBaselineStorage(
        initial: Map<String, String>,
        private val failKey: String? = null,
    ) {
        val values = initial.toMutableMap()
        fun publisher() = BaselineVersionPublisher(
            read = values::get,
            write = { key, value ->
                if (key == failKey) false else {
                    if (value == null) values.remove(key) else values[key] = value
                    true
                }
            },
        )
    }
}
