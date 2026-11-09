package com.example.rmssdwatch.health

import android.content.Context
import org.json.JSONObject

data class BaselineObservation(
    val rmssdMs: Double,
    val heartRateBpm: Double,
    val skinTemperatureC: Double? = null,
    val ambientTemperatureC: Double? = null,
) {
    init {
        require(rmssdMs.isFinite() && rmssdMs > 0.0)
        require(heartRateBpm.isFinite() && heartRateBpm > 0.0)
        require(skinTemperatureC == null || skinTemperatureC.isFinite())
        require(ambientTemperatureC == null || ambientTemperatureC.isFinite())
    }
}

data class BaselineProgress(
    val collected: Int,
    val required: Int,
    val completedBaseline: WarningBaseline? = null,
) {
    val isComplete: Boolean = completedBaseline != null
}

data class BaselineWarmupProgress(
    val ready: Boolean,
    val secondsRemaining: Long,
    val restartedAfterGap: Boolean,
)

/** Wait for the rolling RMSSD window to replace startup IBIs before collecting a baseline. */
class BaselineWarmup(
    private val durationMillis: Long = 60_000L,
    private val maximumGapMillis: Long = 15_000L,
) {
    private var firstUsableAtMillis: Long? = null
    private var lastUsableAtMillis: Long? = null

    init {
        require(durationMillis > 0)
        require(maximumGapMillis > 0)
    }

    fun observeUsable(timestampMillis: Long): BaselineWarmupProgress {
        require(timestampMillis >= 0)
        val last = lastUsableAtMillis
        require(last == null || timestampMillis >= last)
        val restarted = last != null && timestampMillis - last > maximumGapMillis
        if (firstUsableAtMillis == null || restarted) firstUsableAtMillis = timestampMillis
        lastUsableAtMillis = timestampMillis
        val remaining = (durationMillis - (timestampMillis - firstUsableAtMillis!!)).coerceAtLeast(0L)
        return BaselineWarmupProgress(
            ready = remaining == 0L,
            secondsRemaining = (remaining + 999L) / 1_000L,
            restartedAfterGap = restarted,
        )
    }

    fun reset() {
        firstUsableAtMillis = null
        lastUsableAtMillis = null
    }
}

/** Pure median-based resting-baseline calibration with no Android or Samsung dependency. */
class BaselineCalibrator(
    val requiredObservations: Int = 30,
) {
    private val observations = mutableListOf<BaselineObservation>()

    init {
        require(requiredObservations > 0)
    }

    val collectedObservations: Int
        get() = observations.size

    val isComplete: Boolean
        get() = observations.size >= requiredObservations

    fun add(observation: BaselineObservation): BaselineProgress {
        if (!isComplete) observations += observation
        val baseline = if (isComplete) calculateBaseline() else null
        return BaselineProgress(
            collected = observations.size,
            required = requiredObservations,
            completedBaseline = baseline,
        )
    }

    fun reset() {
        observations.clear()
    }

    private fun calculateBaseline(): WarningBaseline = WarningBaseline(
        rmssdMs = median(observations.map { it.rmssdMs }),
        heartRateBpm = median(observations.map { it.heartRateBpm }),
        skinTemperatureC = medianOrNull(observations.mapNotNull { it.skinTemperatureC }),
        ambientTemperatureC = medianOrNull(observations.mapNotNull { it.ambientTemperatureC }),
    )

    private fun medianOrNull(values: List<Double>): Double? =
        values.takeIf { it.isNotEmpty() }?.let(::median)

    private fun median(values: List<Double>): Double {
        require(values.isNotEmpty())
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle]
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        }
    }
}

data class StoredBaseline(
    val baseline: WarningBaseline,
    val createdAtMillis: Long,
    val observationCount: Int,
    val participantId: String = ParticipantId.DEFAULT.value,
    val versionId: String = "legacy",
) {
    init {
        require(createdAtMillis > 0L)
        require(observationCount > 0)
        ParticipantId(participantId)
    }
}

sealed interface BaselineLoadResult {
    data object Missing : BaselineLoadResult
    data class Loaded(val record: StoredBaseline) : BaselineLoadResult
    data class Outdated(val observationCount: Int) : BaselineLoadResult
    data class Corrupt(val reason: String) : BaselineLoadResult
}

/** Versioned local persistence for the watch's personal baseline. */
class BaselineStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun load(participantId: String = ParticipantId.DEFAULT.value): BaselineLoadResult {
        ParticipantId(participantId)
        val activeVersion = preferences.getString(activeKey(participantId), null)
        val pointedValue = activeVersion?.let { preferences.getString(versionKey(participantId, it), null) }
        val compatibilityValue = if (pointedValue == null) preferences.getString(key(participantId), null) else null
        val encoded = pointedValue ?: compatibilityValue ?: return if (activeVersion == null) {
            BaselineLoadResult.Missing
        } else {
            BaselineLoadResult.Corrupt("Active baseline version is missing")
        }
        val embeddedVersion = runCatching { embeddedVersionId(encoded) }.getOrNull()
        val resolvedVersionId = when {
            pointedValue != null -> activeVersion!!
            activeVersion != null && BaselineVersionRules.identityMatches(activeVersion, embeddedVersion) -> activeVersion
            activeVersion != null -> return BaselineLoadResult.Corrupt("Active baseline pointer does not match stored version")
            else -> embeddedVersion ?: BaselineVersionRules.LEGACY_VERSION_ID
        }
        return runCatching { decode(encoded, participantId, resolvedVersionId) }
            .fold(
                onSuccess = { it },
                onFailure = { BaselineLoadResult.Corrupt(it.message ?: "Invalid baseline data") },
            )
    }

    /** Uses commit because losing an explicitly completed calibration is worse than a short write. */
    fun save(record: StoredBaseline): Boolean = saveVersion(record) != null

    /** Writes an immutable version first, then atomically publishes its active pointer. */
    fun saveVersion(record: StoredBaseline): StoredBaseline? {
        val versioned = BaselineVersionRules.withVersion(record, java.util.UUID.randomUUID().toString())
        val encoded = encode(versioned)
        val publisher = BaselineVersionPublisher(
            read = { preferences.getString(it, null) },
            write = { key, value ->
                val editor = preferences.edit()
                if (value == null) editor.remove(key) else editor.putString(key, value)
                editor.commit()
            },
        )
        if (!publisher.publish(versioned.participantId, versioned.versionId, encoded)) return null
        return versioned
    }

    fun loadActive(participantId: String): StoredBaseline? =
        (load(participantId) as? BaselineLoadResult.Loaded)?.record

    fun loadVersion(participantId: String, versionId: String): StoredBaseline? = runCatching {
        ParticipantId(participantId)
        val encoded = preferences.getString(versionKey(participantId, versionId), null) ?: return null
        (decode(encoded, participantId, versionId) as? BaselineLoadResult.Loaded)?.record
    }.getOrNull()

    fun clear(participantId: String): Boolean {
        ParticipantId(participantId)
        val activeVersion = preferences.getString(activeKey(participantId), null)
        val pointedValue = activeVersion?.let { preferences.getString(versionKey(participantId, it), null) }
        val compatibilityValue = preferences.getString(key(participantId), null)
        if ((activeVersion == null || pointedValue == null) && compatibilityValue != null) {
            val archiveId = activeVersion ?: BaselineVersionRules.LEGACY_VERSION_ID
            val archiveKey = versionKey(participantId, archiveId)
            val archivedValue = preferences.getString(archiveKey, null)
            if (archivedValue != null && archivedValue != compatibilityValue) return false
            if (archivedValue == null &&
                !preferences.edit().putString(archiveKey, compatibilityValue).commit()) return false
        }
        // Clear only the active selection and compatibility mirror; immutable history stays intact.
        return preferences.edit().remove(activeKey(participantId)).remove(key(participantId)).commit()
    }

    private fun encode(record: StoredBaseline): String = JSONObject()
        .put(KEY_SCHEMA_VERSION, SCHEMA_VERSION)
        .put(KEY_PARTICIPANT_ID, record.participantId)
        .put(KEY_VERSION_ID, record.versionId)
        .put(KEY_CREATED_AT, record.createdAtMillis)
        .put(KEY_OBSERVATION_COUNT, record.observationCount)
        .put(KEY_RMSSD, record.baseline.rmssdMs)
        .put(KEY_HEART_RATE, record.baseline.heartRateBpm)
        .putNullableDouble(KEY_SKIN_TEMPERATURE, record.baseline.skinTemperatureC)
        .putNullableDouble(KEY_AMBIENT_TEMPERATURE, record.baseline.ambientTemperatureC)
        .toString()

    private fun decode(encoded: String, participantId: String, versionId: String): BaselineLoadResult {
        val json = JSONObject(encoded)
        val version = json.getInt(KEY_SCHEMA_VERSION)
        if (version < SCHEMA_VERSION) return BaselineLoadResult.Outdated(json.optInt(KEY_OBSERVATION_COUNT, 0))
        require(version == SCHEMA_VERSION) { "Unsupported baseline schema" }
        require(json.getString(KEY_PARTICIPANT_ID) == participantId) { "Participant baseline key mismatch" }
        val embeddedVersion = embeddedVersionId(json)
        require(BaselineVersionRules.identityMatches(versionId, embeddedVersion)) {
            "Baseline version key does not match embedded version ID"
        }
        return BaselineLoadResult.Loaded(StoredBaseline(
            participantId = participantId,
            baseline = WarningBaseline(
                rmssdMs = json.getDouble(KEY_RMSSD),
                heartRateBpm = json.getDouble(KEY_HEART_RATE),
                skinTemperatureC = json.nullableDouble(KEY_SKIN_TEMPERATURE),
                ambientTemperatureC = json.nullableDouble(KEY_AMBIENT_TEMPERATURE),
            ),
            createdAtMillis = json.getLong(KEY_CREATED_AT),
            observationCount = json.getInt(KEY_OBSERVATION_COUNT),
            versionId = embeddedVersion ?: versionId,
        ))
    }

    private fun embeddedVersionId(encoded: String): String? = embeddedVersionId(JSONObject(encoded))

    private fun embeddedVersionId(json: JSONObject): String? =
        if (!json.has(KEY_VERSION_ID) || json.isNull(KEY_VERSION_ID)) null else json.getString(KEY_VERSION_ID)

    private fun JSONObject.putNullableDouble(key: String, value: Double?): JSONObject =
        put(key, value ?: JSONObject.NULL)

    private fun JSONObject.nullableDouble(key: String): Double? =
        if (isNull(key)) null else getDouble(key).takeIf { it.isFinite() }
            ?: error("$key must be finite")

    companion object {
        private const val PREFERENCES_NAME = "warning_baseline"
        private const val SCHEMA_VERSION = 3
        private const val KEY_PARTICIPANT_ID = "participant_id"
        private const val KEY_SCHEMA_VERSION = "schema_version"
        private const val KEY_CREATED_AT = "created_at_millis"
        private const val KEY_OBSERVATION_COUNT = "observation_count"
        private const val KEY_RMSSD = "rmssd_ms"
        private const val KEY_HEART_RATE = "heart_rate_bpm"
        private const val KEY_SKIN_TEMPERATURE = "skin_temperature_c"
        private const val KEY_AMBIENT_TEMPERATURE = "ambient_temperature_c"
        private const val KEY_VERSION_ID = "version_id"
        private fun key(participantId: String) = "baseline:$participantId"
        private fun activeKey(participantId: String) = "baseline_active:$participantId"
        private fun versionKey(participantId: String, versionId: String) = "baseline_version:$participantId:$versionId"
    }
}

