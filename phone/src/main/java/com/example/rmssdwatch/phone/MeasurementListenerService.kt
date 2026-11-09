package com.example.rmssdwatch.phone

import android.content.Intent
import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import com.google.android.gms.wearable.Wearable

class MeasurementListenerService : WearableListenerService() {
    private val worker = Executors.newSingleThreadExecutor()

    override fun onCreate() {
        super.onCreate()
        worker.execute { PhoneDeletedSessionStore(this).recoverCleanup(this) }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        dataEvents.forEach { change ->
            if (change.type != DataEvent.TYPE_CHANGED) return@forEach
            if (change.dataItem.uri.path?.startsWith(DELETED_SESSION_PREFIX) == true) {
                val payload = runCatching {
                    JSONObject((change.dataItem.data ?: error("Deletion marker has no data")).toString(Charsets.UTF_8))
                }.getOrNull() ?: return@forEach
                val participant = payload.optString("participant_id")
                val session = payload.optString("session_id")
                val parts = change.dataItem.uri.path.orEmpty().removePrefix(DELETED_SESSION_PREFIX).split('/')
                if (parts.size != 2 || parts[0] != participant || parts[1] != session) return@forEach
                if (!PhoneDeletedSessionStore(this).mark(participant, session)) return@forEach
                val measurementsRemoved = PhoneMeasurementStore(this).removeSession(participant, session)
                val eventsRemoved = PhoneEventStore(this).removeSession(participant, session)
                if (!measurementsRemoved || !eventsRemoved) {
                    Log.w(TAG, "Session hidden; physical phone cleanup will retry")
                }
                sendBroadcast(Intent(ACTION_MEASUREMENTS_UPDATED).setPackage(packageName))
                return@forEach
            }
            if (change.dataItem.uri.path != MEASUREMENT_HISTORY_PATH) return@forEach
            val measurements = runCatching {
                val bytes = change.dataItem.data ?: error("Measurement snapshot has no data")
                val array = JSONArray(bytes.toString(Charsets.UTF_8))
                require(array.length() <= 500)
                List(array.length()) { index ->
                    val item = array.getJSONObject(index)
                    PhoneMeasurementPayloadCodec.decode(item)
                }
            }.onFailure { Log.w(TAG, "Could not read watch measurement snapshot", it) }
                .getOrNull() ?: return@forEach
            if (!PhoneMeasurementStore(this).saveAll(measurements)) {
                Log.e(TAG, "Watch measurement snapshot could not be saved; existing data was preserved")
            } else {
                sendBroadcast(Intent(ACTION_MEASUREMENTS_UPDATED).setPackage(packageName))
            }
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path == EVENT_PATH) {
            val event = runCatching { JSONObject(messageEvent.data.toString(Charsets.UTF_8)) }
                .onFailure { Log.w(TAG, "Could not parse watch event", it) }.getOrNull() ?: return
            val result = runCatching { PhoneEventStore(this).save(event) }
                .onFailure { Log.w(TAG, "Could not persist watch event", it) }.getOrNull()
            if (result == EventSaveResult.SAVED || result == EventSaveResult.DUPLICATE) {
                val ack = JSONObject().put("event_id", event.getString("event_id"))
                Wearable.getMessageClient(this).sendMessage(
                    messageEvent.sourceNodeId, EVENT_ACK_PATH, ack.toString().toByteArray(Charsets.UTF_8),
                ).addOnFailureListener { Log.w(TAG, "Event acknowledgement will retry on next delivery", it) }
                EventForwarder.flushAsync(this)
            } else {
                Log.w(TAG, "Watch event retained in outbox: phone storage $result")
            }
            return
        }
        if (messageEvent.path == TELEMETRY_PATH) {
            val payload = runCatching { JSONObject(messageEvent.data.toString(Charsets.UTF_8)) }
                .onFailure { Log.w(TAG, "Could not parse transient demo sample", it) }.getOrNull() ?: return
            if (LocalBackend.savedUrl(this).isBlank()) return
            val backendSample = runCatching {
                JSONObject()
                    .put("timestamp", payload.getLong("timestamp"))
                    .put("heart_rate_bpm", payload.getDouble("heartRateBpm"))
                    .put("rmssd_ms", payload.getDouble("rmssdMs"))
                    .put("skin_temperature_c", payload.optNullableDouble("skinTemperatureC") ?: JSONObject.NULL)
                    .put("ambient_temperature_c", payload.optNullableDouble("ambientTemperatureC") ?: JSONObject.NULL)
            }.onFailure { Log.w(TAG, "Transient sample is missing required values", it) }.getOrNull() ?: return
            worker.execute {
                runCatching { LocalBackend.post(this, "/api/measurements", backendSample) }
                    .onSuccess { sendWarning(messageEvent.sourceNodeId, it) }
                    .onFailure { Log.w(TAG, "Local demo backend unavailable", it) }
            }
            return
        }
        if (messageEvent.path == SOS_PATH) {
            val request = runCatching { JSONObject(messageEvent.data.toString(Charsets.UTF_8)) }.getOrNull() ?: return
            if (LocalBackend.savedUrl(this).isBlank()) return
            val route = if (request.optString("action") == "clear") "/api/sos/clear" else "/api/sos"
            worker.execute {
                runCatching { LocalBackend.post(this, route, JSONObject()) }
                    .onSuccess { sendWarning(messageEvent.sourceNodeId, it) }
                    .onFailure { Log.w(TAG, "Could not reach local backend for SOS demo", it) }
            }
            return
        }
        if (messageEvent.path == FEEDBACK_PATH) {
            val feedback = runCatching { JSONObject(messageEvent.data.toString(Charsets.UTF_8)) }
                .onFailure { Log.w(TAG, "Could not parse local feedback", it) }.getOrNull() ?: return
            if (LocalBackend.savedUrl(this).isBlank()) return
            worker.execute {
                runCatching { LocalBackend.post(this, "/api/feedback", feedback) }
                    .onFailure { Log.w(TAG, "Could not append feedback to the local backend log", it) }
            }
            return
        }
        if (messageEvent.path != MESSAGE_PATH) return

        val measurement = runCatching {
            val payload = JSONObject(messageEvent.data.toString(Charsets.UTF_8))
            PhoneMeasurementPayloadCodec.decode(payload)
        }.onFailure { error ->
            Log.e(TAG, "Could not parse measurement message", error)
        }.getOrNull() ?: return

        if (!PhoneMeasurementStore(this).save(measurement)) {
            Log.e(TAG, "Measurement history could not be saved; existing data was preserved")
            return
        }
        Log.i(TAG, "Saved measurement ${measurement.timestamp} from ${messageEvent.sourceNodeId}")
        sendBroadcast(Intent(ACTION_MEASUREMENTS_UPDATED).setPackage(packageName))
    }

    private fun sendWarning(nodeId: String, payload: JSONObject) {
        Wearable.getMessageClient(this).sendMessage(
            nodeId, WARNING_PATH, payload.toString().toByteArray(Charsets.UTF_8),
        ).addOnFailureListener { Log.w(TAG, "Could not return demo warning to watch", it) }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val MESSAGE_PATH = "/measurements"
        const val MEASUREMENT_HISTORY_PATH = "/measurement_history"
        const val DELETED_SESSION_PREFIX = "/deleted_session/"
        const val EVENT_PATH = "/events"
        private const val EVENT_ACK_PATH = "/events/ack"
        const val TELEMETRY_PATH = "/telemetry"
        const val SOS_PATH = "/sos"
        const val FEEDBACK_PATH = "/feedback"
        private const val WARNING_PATH = "/warning"
        const val ACTION_MEASUREMENTS_UPDATED = "com.example.rmssdwatch.phone.MEASUREMENTS_UPDATED"
        private const val TAG = "MeasurementListener"
    }
}

private fun JSONObject.optNullableDouble(key: String): Double? =
    if (has(key) && !isNull(key)) optDouble(key).takeIf { it.isFinite() } else null
