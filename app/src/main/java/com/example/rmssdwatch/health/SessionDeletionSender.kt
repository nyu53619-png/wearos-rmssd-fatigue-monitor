package com.example.rmssdwatch.health

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject

/** Durable Data Layer marker so a disconnected phone can apply confirmed deletion later. */
object SessionDeletionSender {
    const val PATH_PREFIX = "/deleted_session/"

    fun send(context: Context, participantId: String, sessionId: String) {
        ParticipantId(participantId)
        val payload = JSONObject().put("participant_id", participantId).put("session_id", sessionId)
        val request = PutDataRequest.create("$PATH_PREFIX$participantId/$sessionId")
            .setData(payload.toString().toByteArray(Charsets.UTF_8))
        Wearable.getDataClient(context).putDataItem(request)
            .addOnFailureListener { Log.e("SessionDeletionSender", "Phone deletion marker could not be queued", it) }
    }
}
