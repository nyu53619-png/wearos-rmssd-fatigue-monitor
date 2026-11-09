package com.example.rmssdwatch.health

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.PutDataRequest
import org.json.JSONArray
import org.json.JSONObject

/** Replicates the bounded local history; Data Layer buffers changes while the phone is offline. */
object WearMeasurementSender {
    const val HISTORY_PATH = "/measurement_history"
    private const val TAG = "WearMeasurementSender"

    fun sendHistory(context: Context, measurements: List<Measurement>) {
        if (measurements.isEmpty()) return
        val payload = JSONArray()
        measurements.forEach { measurement ->
            payload.put(JSONObject()
                .put("timestamp", measurement.timestamp)
                .put("heartRateBpm", measurement.heartRate)
                .put("rmssdMs", measurement.rmssd)
                .put("participantId", measurement.participantId)
                .put("sessionId", measurement.sessionId)
                .put("baselineVersionId", measurement.baselineVersionId ?: JSONObject.NULL)
                .put("baselineSnapshot", measurement.baselineSnapshot?.let { baseline ->
                    JSONObject()
                        .put("rmssdMs", baseline.rmssdMs)
                        .put("heartRateBpm", baseline.heartRateBpm)
                        .put("skinTemperatureC", baseline.skinTemperatureC ?: JSONObject.NULL)
                        .put("ambientTemperatureC", baseline.ambientTemperatureC ?: JSONObject.NULL)
                } ?: JSONObject.NULL))
        }
        val request = PutDataRequest.create(HISTORY_PATH)
            .setData(payload.toString().toByteArray(Charsets.UTF_8))
        Wearable.getDataClient(context).putDataItem(request)
            .addOnFailureListener { Log.e(TAG, "Could not queue measurement history for the phone", it) }
    }
}
