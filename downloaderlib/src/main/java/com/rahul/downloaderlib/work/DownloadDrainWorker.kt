package com.rahul.downloaderlib.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.DownloaderRegistry
import com.rahul.downloaderlib.core.DrainOutcome
import com.rahul.downloaderlib.notification.NotificationIds
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/** One unique "drain" worker: one notification, one FGS, global concurrency and priority. */
internal class DownloadDrainWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    // May run in a fresh process (after a kill or reboot) before any UI exists,
    // so the engine comes from the process-wide registry.
    private val engine = DownloaderRegistry.impl(appContext).engine

    @OptIn(FlowPreview::class)
    override suspend fun doWork(): Result = coroutineScope {
        var foreground = false
        if (engine.hasUserVisibleWork()) {
            foreground = try {
                setForeground(foregroundInfo(emptyList()))
                true
            } catch (e: IllegalStateException) {
                // API 31+: FGS start from the background can be refused. Continue as a normal worker;
                // progress is checkpointed and WorkManager reschedules us if stopped.
                false
            }
        }

        val updater = if (foreground) {
            launch {
                // The system rate-limits notification updates; ≤ 1/s.
                engine.observeActive().sample(1_000).collect { active ->
                    runCatching { setForeground(foregroundInfo(active)) }
                }
            }
        } else {
            null
        }

        val outcome = engine.drain(resumeStoragePaused = inputData.getBoolean(KEY_RESUME_STORAGE, false))
        updater?.cancel()

        if (outcome is DrainOutcome.Blocked) outcome.requirements.forEach(engine.host::scheduleDrain)
        Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(emptyList())

    private fun foregroundInfo(active: List<DownloadInfo>): ForegroundInfo {
        engine.notifications.ensureChannel(applicationContext)
        val notification = engine.notifications.summary(applicationContext, active)
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NotificationIds.SUMMARY, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NotificationIds.SUMMARY, notification)
        }
    }

    companion object {
        const val KEY_RESUME_STORAGE: String = "resume_storage_paused"
    }
}
