package com.example.rmssdwatch.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMeasurementCsvExporterTest {
    @Test fun exportsParticipantBaselineVersionAndSnapshot() {
        val linked = PhoneMeasurement(
            timestamp = 1_700_000_000_000,
            heartRateBpm = 72,
            rmssdMs = 31.5,
            participantId = "P02",
            sessionId = "session-2",
            baselineVersionId = "v2",
            baselineSnapshot = PhoneBaselineSnapshot(50.0, 70.0, 33.2, 22.4),
        )
        val csv = PhoneMeasurementCsvExporter.toCsv(listOf(linked))
        val headers = csv.lines().first().split(",")
        val fields = csv.lines()[1].split(",")
        assertEquals("P02", fields[headers.indexOf("participant_id")])
        assertEquals("session-2", fields[headers.indexOf("session_id")])
        assertEquals("v2", fields[headers.indexOf("baseline_version_id")])
        assertEquals("50.0", fields[headers.indexOf("baseline_rmssd_ms")])
        assertEquals("70.0", fields[headers.indexOf("baseline_heart_rate_bpm")])
        assertEquals("33.20", fields[headers.indexOf("baseline_skin_temperature_c")])
    }

    @Test fun legacyMeasurementExportsUnknownBaselineAsBlank() {
        val legacy = PhoneMeasurement(1_700_000_000_000, 72, 31.5, "LEGACY", "old-session")
        val rows = PhoneMeasurementCsvExporter.toCsv(listOf(legacy)).lines()
        val headers = rows.first().split(",")
        val fields = rows[1].split(",")
        assertEquals("", fields[headers.indexOf("baseline_version_id")])
        assertEquals("", fields[headers.indexOf("baseline_rmssd_ms")])
        assertTrue(headers.take(5) == listOf("participant_id", "session_id", "timestamp", "heart_rate_bpm", "rmssd_ms"))
    }
}
