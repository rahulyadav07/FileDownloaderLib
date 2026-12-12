package com.rahul.downloaderlib.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.rahul.downloaderlib.NetworkPolicy
import com.rahul.downloaderlib.core.DrainRequirement
import java.util.concurrent.TimeUnit

internal class WorkManagerHost(private val context: Context) : ExecutionHost {

    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    override fun scheduleDrain(requirement: DrainRequirement) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(requirement.policy.toNetworkType())
            .setRequiresStorageNotLow(requirement.storageNotLow)
            .build()

        val builder = OneTimeWorkRequestBuilder<DownloadDrainWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(DownloadDrainWorker.KEY_RESUME_STORAGE to requirement.storageNotLow))
            .addTag(TAG)

        if (requirement.delayMs > 0) {
            builder.setInitialDelay(requirement.delayMs, TimeUnit.MILLISECONDS)
        } else {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }

        val (name, policy) = when {
            requirement.storageNotLow -> "$UNIQUE_DRAIN-storage" to ExistingWorkPolicy.REPLACE
            // Timers: the newest computed delay wins.
            requirement.delayMs > 0 -> "$UNIQUE_DRAIN-retry" to ExistingWorkPolicy.REPLACE
            // APPEND_OR_REPLACE, not KEEP: with KEEP, an enqueue racing with a drainer that is just exiting
            // ("queue empty") would be dropped — the classic lost-wakeup bug. Appending guarantees one more
            // pass, which exits in milliseconds if nothing is left.
            else -> "$UNIQUE_DRAIN-${requirement.policy.name.lowercase()}" to ExistingWorkPolicy.APPEND_OR_REPLACE
        }
        workManager.enqueueUniqueWork(name, policy, builder.build())
    }

    private fun NetworkPolicy.toNetworkType(): NetworkType = when (this) {
        NetworkPolicy.ANY -> NetworkType.CONNECTED
        NetworkPolicy.NOT_ROAMING -> NetworkType.NOT_ROAMING
        NetworkPolicy.UNMETERED -> NetworkType.UNMETERED
    }

    companion object {
        const val UNIQUE_DRAIN: String = "downloader-drain"
        const val TAG: String = "downloader"
    }
}
