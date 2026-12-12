package com.rahul.downloaderlib.work

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import androidx.annotation.RequiresApi
import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.DownloaderRegistry
import com.rahul.downloaderlib.core.DrainOutcome
import com.rahul.downloaderlib.notification.NotificationIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/** Runs the same drain loop as the worker, as a user-initiated job (API 34+). */
internal class DownloadJobService : JobService() {

    private var scope: CoroutineScope? = null

    @OptIn(FlowPreview::class)
    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val engine = DownloaderRegistry.impl(applicationContext).engine
        // UIDT jobs must post their notification promptly.
        post(params, emptyList())

        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = jobScope
        jobScope.launch {
            val updater = launch {
                engine.observeActive().sample(1_000).collect { post(params, it) }
            }
            val outcome = engine.drain()
            updater.cancel()
            if (outcome is DrainOutcome.Blocked) outcome.requirements.forEach(engine.host::scheduleDrain)
            jobFinished(params, false)
        }
        return true
    }

    /** Return true so the system reschedules; tasks checkpoint as they are cancelled. */
    override fun onStopJob(params: JobParameters): Boolean {
        scope?.cancel()
        scope = null
        return true
    }

    @RequiresApi(34)
    private fun postApi34(params: JobParameters, active: List<DownloadInfo>) {
        val engine = DownloaderRegistry.impl(applicationContext).engine
        engine.notifications.ensureChannel(applicationContext)
        setNotification(
            params,
            NotificationIds.SUMMARY,
            engine.notifications.summary(applicationContext, active),
            JOB_END_NOTIFICATION_POLICY_REMOVE,
        )
    }

    private fun post(params: JobParameters, active: List<DownloadInfo>) {
        if (Build.VERSION.SDK_INT >= 34) postApi34(params, active)
    }
}
