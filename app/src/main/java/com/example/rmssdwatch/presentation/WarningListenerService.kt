package com.example.rmssdwatch.presentation

import android.content.Intent
import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

class WarningListenerService : WearableListenerService() {
    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (messageEvent.path != PATH) return
        runCatching { JSONObject(messageEvent.data.toString(Charsets.UTF_8)) }
            .onSuccess { payload ->
                sendBroadcast(Intent(ACTION_WARNING).setPackage(packageName)
                    .putExtra(EXTRA_LEVEL, payload.optInt("level"))
                    .putExtra(EXTRA_MESSAGE, payload.optString("message", "Demo warning"))
                    .putExtra(EXTRA_PAYLOAD, payload.toString()))
            }
            .onFailure { Log.w(TAG, "Could not parse demo warning", it) }
    }

    companion object {
        const val PATH = "/warning"
        const val ACTION_WARNING = "com.example.rmssdwatch.DEMO_WARNING"
        const val EXTRA_LEVEL = "level"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_PAYLOAD = "payload"
        private const val TAG = "WarningListener"
    }
}
