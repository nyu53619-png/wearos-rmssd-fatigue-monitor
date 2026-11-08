package com.example.rmssdwatch.phone

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Retries the durable phone queue even if the UI process has exited. */
class BackendRetryJobService : JobService() {
    private val worker = Executors.newSingleThreadExecutor()
    private var activeToken: AtomicBoolean? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val token = AtomicBoolean(true)
        activeToken = token
        worker.execute {
            val network = if (Build.VERSION.SDK_INT >= 28) params.network else null
            val delivered = EventForwarder.flushPending(applicationContext, network)
            if (token.get()) jobFinished(params, !delivered)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        activeToken?.set(false)
        return true
    }

    override fun onDestroy() {
        activeToken?.set(false)
        worker.shutdownNow()
        super.onDestroy()
    }
}
