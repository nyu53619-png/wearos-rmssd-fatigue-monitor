package com.example.rmssdwatch.phone

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Immediate forwarding plus a persistent retry job for locally stored events. */
object EventForwarder {
    private val worker = Executors.newSingleThreadExecutor()
    private val flushLock = Any()
    private val immediateQueued = AtomicBoolean(false)
    const val RETRY_JOB_ID = 76101
    private const val MAX_EVENTS_PER_RUN = 100
    private const val MAX_RUN_MILLIS = 45_000L

    fun flushAsync(context: Context) {
        val appContext = context.applicationContext
        if (LocalBackend.savedUrl(appContext).isBlank()) return
        scheduleRetry(appContext)
        if (!immediateQueued.compareAndSet(false, true)) return
        worker.execute {
            try {
                flushPending(appContext)
            } finally {
                immediateQueued.set(false)
            }
        }
    }

    /** False keeps the system job scheduled for another attempt. */
    fun flushPending(context: Context, network: Network? = null): Boolean = synchronized(flushLock) {
        if (LocalBackend.savedUrl(context).isBlank()) return@synchronized true
        try {
            val store = PhoneEventStore(context)
            val pending = store.pendingBackend(MAX_EVENTS_PER_RUN + 1) ?: return@synchronized false
            val batch = pending.take(MAX_EVENTS_PER_RUN)
            val sentIds = mutableSetOf<String>()
            val startedAt = SystemClock.elapsedRealtime()
            for (event in batch) {
                if (sentIds.isNotEmpty() && SystemClock.elapsedRealtime() - startedAt >= MAX_RUN_MILLIS) break
                val id = event.optString("event_id")
                val sent = runCatching { LocalBackend.post(context, "/api/events", event, network) }
                    .onFailure { Log.w("EventForwarder", "Local backend unavailable; retry later", it) }
                    .isSuccess
                if (!sent) break
                sentIds += id
            }
            if (sentIds.isNotEmpty() && !store.markForwarded(sentIds)) return@synchronized false
            sentIds.size == batch.size && pending.size <= MAX_EVENTS_PER_RUN
        } catch (error: Exception) {
            Log.w("EventForwarder", "Could not read or forward stored events; retry later", error)
            false
        }
    }

    private fun scheduleRetry(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(RETRY_JOB_ID) != null) return
        val job = JobInfo.Builder(RETRY_JOB_ID, ComponentName(context, BackendRetryJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(30_000L)
            .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_LINEAR)
            .setPersisted(true)
            .build()
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
            Log.w("EventForwarder", "Could not schedule backend retry; events remain stored")
        }
    }
}
