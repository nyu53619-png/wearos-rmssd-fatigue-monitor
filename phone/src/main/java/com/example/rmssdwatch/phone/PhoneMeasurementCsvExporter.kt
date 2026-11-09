package com.example.rmssdwatch.phone

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Appends nullable baseline linkage columns while retaining the original measurement columns. */
object PhoneMeasurementCsvExporter {
    val headers = listOf(
        "participant_id", "session_id", "timestamp", "heart_rate_bpm", "rmssd_ms",
        "baseline_version_id", "baseline_rmssd_ms", "baseline_heart_rate_bpm",
        "baseline_skin_temperature_c", "baseline_ambient_temperature_c",
    )

    fun toCsv(measurements: List<PhoneMeasurement>): String = buildString {
        appendLine(headers.joinToString(","))
        measurements.asReversed().forEach { item ->
            val baseline = item.baselineSnapshot
            appendLine(listOf(
                item.participantId,
                item.sessionId,
                isoUtc.format(Date(item.timestamp)),
                item.heartRateBpm.toString(),
                "%.1f".format(Locale.US, item.rmssdMs),
                item.baselineVersionId.orEmpty(),
                baseline?.rmssdMs?.let { "%.1f".format(Locale.US, it) }.orEmpty(),
                baseline?.heartRateBpm?.let { "%.1f".format(Locale.US, it) }.orEmpty(),
                baseline?.skinTemperatureC?.let { "%.2f".format(Locale.US, it) }.orEmpty(),
                baseline?.ambientTemperatureC?.let { "%.2f".format(Locale.US, it) }.orEmpty(),
            ).joinToString(","))
        }
    }

    private val isoUtc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
}
