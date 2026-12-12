package com.rahul.downloaderlib.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import com.rahul.downloaderlib.NetworkPolicy

/**
 * API 34+: user-initiated data transfer (UIDT) jobs for large user-visible downloads.
 * Not subject to the Android 15 dataSync FGS time limit. Must be scheduled while the app is
 * visible; if the system refuses, the caller falls back to WorkManager.
 */
internal object UserInitiatedJobs {
    private const val JOB_ID = 0x0D0A_0001

    fun schedule(context: Context, policy: NetworkPolicy): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        return try {
            val network = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .apply {
                    if (policy == NetworkPolicy.UNMETERED) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    if (policy == NetworkPolicy.NOT_ROAMING) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
                }
                .build()
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, DownloadJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetwork(network)
                .setEstimatedNetworkBytes(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), 0)
                .build()
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
            scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
        } catch (e: RuntimeException) {
            // Not visible to the user, missing RUN_USER_INITIATED_JOBS, or quota → WorkManager path.
            false
        }
    }
}
