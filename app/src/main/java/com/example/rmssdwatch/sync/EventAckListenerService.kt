package com.example.rmssdwatch.sync

import android.util.Log
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

class EventAckListenerService : WearableListenerService() {
    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        if (capabilityInfo.name == WearSyncClient.PHONE_EVENT_RECEIVER && capabilityInfo.nodes.isNotEmpty()) {
            WearSyncClient(this).retryAfterReconnect()
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path != WearSyncClient.ACK_PATH) return
        runCatching {
            val id = JSONObject(messageEvent.data.toString(Charsets.UTF_8)).getString("event_id")
            check(EventOutbox(this).acknowledge(id)) { "Outbox acknowledgement could not be saved" }
            WearSyncClient(this).onAcknowledged(id)
        }.onFailure { Log.w("EventAckListener", "Invalid event acknowledgement", it) }
    }
}
