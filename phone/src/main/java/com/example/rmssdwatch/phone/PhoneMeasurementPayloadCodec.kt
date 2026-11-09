package com.example.rmssdwatch.phone

import org.json.JSONObject

/** Backward-compatible decoder for Wear Data Layer measurement history items. */
internal object PhoneMeasurementPayloadCodec {
    fun decode(item: JSONObject): PhoneMeasurement = PhoneMeasurement(
        timestamp = item.getLong("timestamp"),
        heartRateBpm = item.getInt("heartRateBpm"),
        rmssdMs = item.getDouble("rmssdMs"),
        participantId = item.optString("participantId", "LEGACY"),
        sessionId = item.optString("sessionId"),
        baselineVersionId = item.optString("baselineVersionId").takeIf { it.isNotBlank() },
        baselineSnapshot = item.optJSONObject("baselineSnapshot")?.let { snapshot ->
            PhoneBaselineSnapshot(
                rmssdMs = snapshot.getDouble("rmssdMs"),
                heartRateBpm = snapshot.getDouble("heartRateBpm"),
                skinTemperatureC = snapshot.optNullableDouble("skinTemperatureC"),
                ambientTemperatureC = snapshot.optNullableDouble("ambientTemperatureC"),
            )
        },
    )

    private fun JSONObject.optNullableDouble(key: String): Double? =
        if (!has(key) || isNull(key)) null else optDouble(key).takeIf { it.isFinite() }
}
