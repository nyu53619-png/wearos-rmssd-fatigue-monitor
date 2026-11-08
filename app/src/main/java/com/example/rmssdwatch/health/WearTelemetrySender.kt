package com.example.rmssdwatch.health

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject

/** Sends transient demo snapshots; unlike completed readings these are not stored locally. */
object WearTelemetrySender {
    private const val PATH = "/telemetry"
    private const val TAG = "WearTelemetry"

    fun send(
        context: Context,
        timestamp: Long,
        heartRateBpm: Int,
        rmssdMs: Double,
        skinTemperatureC: Double?,
        ambientTemperatureC: Double?,
    ) {
        val payload = JSONObject()
            .put("timestamp", timestamp)
            .put("heartRateBpm", heartRateBpm)
            .put("rmssdMs", rmssdMs)
            .put("skinTemperatureC", skinTemperatureC ?: JSONObject.NULL)
            .put("ambientTemperatureC", ambientTemperatureC ?: JSONObject.NULL)
            .toString().toByteArray(Charsets.UTF_8)
        Wearable.getNodeClient(context).connectedNodes
            .addOnSuccessListener { nodes ->
                nodes.forEach { node ->
                    Wearable.getMessageClient(context).sendMessage(node.id, PATH, payload)
                        .addOnFailureListener { Log.w(TAG, "Snapshot was not delivered", it) }
                }
            }
            .addOnFailureListener { Log.w(TAG, "Could not find the paired phone", it) }
    }
}
