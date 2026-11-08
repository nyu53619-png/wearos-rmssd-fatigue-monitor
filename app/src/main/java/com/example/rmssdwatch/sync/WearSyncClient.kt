package com.example.rmssdwatch.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject

/** Sends queued events; a transport success does not remove them from the outbox. */
class WearSyncClient(context: Context) {
    private val appContext = context.applicationContext
    private val outbox = EventOutbox(appContext)

    fun enqueue(event: JSONObject): Boolean {
        val saved = outbox.enqueue(event)
        if (saved) flush(
            preferredEventId = event.getString("event_id")
                .takeIf { EventRetentionPolicy.isCritical(event.optString("event_type")) },
        )
        return saved
    }

    fun onAcknowledged(eventId: String) {
        synchronized(IN_FLIGHT_LOCK) { deliveryWindow.acknowledged(eventId) }
        flush()
    }

    fun retryAfterReconnect() {
        synchronized(IN_FLIGHT_LOCK) { deliveryWindow.resetForReconnect() }
        flush()
    }

    fun flush(preferredEventId: String? = null) {
        val events = outbox.pending()
        if (events == null) {
            Log.e(TAG, "Event outbox cannot be read; pending events preserved")
            return
        }
        if (events.isEmpty()) {
            cancelRetry()
            return
        }
        val criticalFirst = events.sortedBy { !EventRetentionPolicy.isCritical(it.optString("event_type")) }
        val preferred = criticalFirst.firstOrNull { it.getString("event_id") == preferredEventId }
        val orderedEvents = if (preferred == null) criticalFirst else
            listOf(preferred) + criticalFirst.filterNot { it.getString("event_id") == preferredEventId }
        Wearable.getCapabilityClient(appContext)
            .getCapability(PHONE_EVENT_RECEIVER, CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener { capability ->
                val nodes = capability.nodes
                if (nodes.isEmpty()) return@addOnSuccessListener
                scheduleRetry(appContext)
                val now = SystemClock.elapsedRealtime()
                val nextIds = synchronized(IN_FLIGHT_LOCK) {
                    if (preferred != null) deliveryWindow.makeRoomForPriority(preferred.getString("event_id"))
                    deliveryWindow.next(
                        orderedEvents.map { it.getString("event_id") }, now,
                        preferFirst = preferred != null,
                    )
                }.toSet()
                val next = orderedEvents.filter { it.getString("event_id") in nextIds }
                val client = Wearable.getMessageClient(appContext)
                nodes.forEach { node ->
                    next.forEach { event ->
                        val id = event.getString("event_id")
                        client.sendMessage(node.id, EVENT_PATH, event.toString().toByteArray(Charsets.UTF_8))
                            .addOnFailureListener {
                                synchronized(IN_FLIGHT_LOCK) { deliveryWindow.failed(id) }
                                Log.w(TAG, "Event delivery will retry", it)
                            }
                    }
                }
            }.addOnFailureListener { Log.w(TAG, "No reachable event receiver; events remain queued", it) }
    }

    companion object {
        const val EVENT_PATH = "/events"
        const val ACK_PATH = "/events/ack"
        const val PHONE_EVENT_RECEIVER = "rmssd_event_receiver"
        private const val TAG = "WearSyncClient"
        private val IN_FLIGHT_LOCK = Any()
        private val deliveryWindow = EventDeliveryWindow()
        private const val RETRY_DELAY_MILLIS = 30_000L
        private val RETRY_HANDLER = Handler(Looper.getMainLooper())
        private val RETRY_LOCK = Any()
        private var retryRunnable: Runnable? = null

        private fun scheduleRetry(context: Context) = synchronized(RETRY_LOCK) {
            if (retryRunnable != null) return@synchronized
            val task = Runnable {
                synchronized(RETRY_LOCK) { retryRunnable = null }
                WearSyncClient(context.applicationContext).flush()
            }
            retryRunnable = task
            if (!RETRY_HANDLER.postDelayed(task, RETRY_DELAY_MILLIS)) {
                retryRunnable = null
                Log.w(TAG, "Could not schedule event retry; pending events remain stored")
            }
        }

        private fun cancelRetry() = synchronized(RETRY_LOCK) {
            retryRunnable?.let(RETRY_HANDLER::removeCallbacks)
            retryRunnable = null
        }
    }
}
