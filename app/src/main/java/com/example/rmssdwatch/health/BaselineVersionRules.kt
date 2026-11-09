package com.example.rmssdwatch.health

/** Pure rules shared by persistence and session creation; legacy versions are never guessed. */
object BaselineVersionRules {
    const val LEGACY_VERSION_ID = "legacy"

    fun withVersion(record: StoredBaseline, generatedId: String): StoredBaseline {
        require(generatedId.isNotBlank())
        return record.copy(versionId = generatedId)
    }

    fun sessionVersionId(record: StoredBaseline?): String? =
        record?.versionId?.takeUnless { it == LEGACY_VERSION_ID }

    fun belongsToParticipant(record: StoredBaseline, participantId: String): Boolean =
        record.participantId == participantId

    fun identityMatches(expectedVersionId: String, embeddedVersionId: String?): Boolean =
        (embeddedVersionId ?: LEGACY_VERSION_ID) == expectedVersionId

    fun mustArchiveBeforeReplace(activeVersionId: String?, activeVersionExists: Boolean, fallbackValueExists: Boolean): Boolean =
        fallbackValueExists && (activeVersionId == null || !activeVersionExists)
}

object BaselineRecalibrationRules {
    fun shouldActivateNewBaseline(
        acceptedSamples: Int,
        requiredSamples: Int,
        versionPersisted: Boolean,
    ): Boolean = acceptedSamples >= requiredSamples && versionPersisted
}

/** Additive write protocol kept pure so failure ordering can be tested without Android storage. */
internal class BaselineVersionPublisher(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Boolean,
) {
    fun publish(participantId: String, versionId: String, encoded: String): Boolean {
        val activeKey = "baseline_active:$participantId"
        val legacyKey = "baseline:$participantId"
        val currentPointer = read(activeKey)
        val pointedKey = currentPointer?.let { "baseline_version:$participantId:$it" }
        val pointedValue = pointedKey?.let(read)
        val currentValue = pointedValue ?: read(legacyKey)
        if (BaselineVersionRules.mustArchiveBeforeReplace(currentPointer, pointedValue != null, currentValue != null) &&
            currentValue != null) {
            val archiveId = currentPointer ?: BaselineVersionRules.LEGACY_VERSION_ID
            val archiveKey = "baseline_version:$participantId:$archiveId"
            if (read(archiveKey) == null && !write(archiveKey, currentValue)) return false
        }

        val newVersionKey = "baseline_version:$participantId:$versionId"
        if (!write(newVersionKey, encoded)) return false
        if (!write(activeKey, versionId)) {
            write(activeKey, currentPointer)
            return false
        }
        write(legacyKey, encoded) // compatibility mirror; the version entry and pointer are authoritative
        return true
    }
}
