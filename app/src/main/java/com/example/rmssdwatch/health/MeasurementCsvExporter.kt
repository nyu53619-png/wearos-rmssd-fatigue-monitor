package com.example.rmssdwatch.health

import android.content.Context
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object MeasurementCsvExporter {
    private const val FILE_PROVIDER_PATH = "exports"
    private const val CSV_HEADER = "participant_id,session_id,timestamp,heart_rate_bpm,rmssd_ms,baseline_version_id,baseline_rmssd_ms,baseline_heart_rate_bpm,baseline_skin_temperature_c,baseline_ambient_temperature_c"

    fun createCsvFile(context: Context, measurements: List<Measurement>): File {
        val exportDirectory = File(context.cacheDir, FILE_PROVIDER_PATH).apply { mkdirs() }
        val fileName = "measurement-history-${fileTimestamp.format(Date())}.csv"
        return File(exportDirectory, fileName).also { file ->
            file.writeText(buildCsv(measurements), Charsets.UTF_8)
        }
    }

    fun contentUri(context: Context, file: File) =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    private fun buildCsv(measurements: List<Measurement>): String = buildString {
        appendLine(CSV_HEADER)
        measurements.forEach { measurement ->
            val baseline = measurement.baselineSnapshot
            appendLine(
                listOf(
                    measurement.participantId,
                    measurement.sessionId,
                    isoTimestamp.format(Date(measurement.timestamp)),
                    measurement.heartRate.toString(),
                    Locale.US.let { "%.1f".format(it, measurement.rmssd) },
                    measurement.baselineVersionId.orEmpty(),
                    baseline?.rmssdMs?.let { "%.1f".format(Locale.US, it) }.orEmpty(),
                    baseline?.heartRateBpm?.let { "%.1f".format(Locale.US, it) }.orEmpty(),
                    baseline?.skinTemperatureC?.let { "%.2f".format(Locale.US, it) }.orEmpty(),
                    baseline?.ambientTemperatureC?.let { "%.2f".format(Locale.US, it) }.orEmpty(),
                ).joinToString(",")
            )
        }
    }

    private val isoTimestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    private val fileTimestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }
}
