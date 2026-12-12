package com.rahul.downloaderlib.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.rahul.downloaderlib.DownloadInfo
import com.rahul.downloaderlib.DownloadState
import com.rahul.downloaderlib.NotificationProvider

/** One low-importance summary notification for N downloads. Updates are throttled by the caller. */
public class DefaultNotificationProvider(
    private val channelName: String = "Downloads",
) : NotificationProvider {

    override fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(NotificationIds.CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(NotificationIds.CHANNEL_ID, channelName, NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun summary(context: Context, active: List<DownloadInfo>): Notification {
        val running = active.mapNotNull { it.state as? DownloadState.Running }
        val bytes = running.sumOf { it.bytes }
        val totals = running.mapNotNull { it.total }
        val determinate = running.isNotEmpty() && totals.size == running.size && totals.sum() > 0

        val title = when {
            active.isEmpty() -> "Preparing downloads"
            active.size == 1 -> "Downloading 1 file"
            else -> "Downloading ${active.size} files"
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        return NotificationCompat.Builder(context, NotificationIds.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(launch)
            .apply {
                if (determinate) {
                    val percent = ((bytes * 100) / totals.sum()).toInt().coerceIn(0, 100)
                    setProgress(100, percent, false)
                    setContentText("$percent%")
                } else {
                    setProgress(0, 0, active.isNotEmpty())
                }
            }
            .build()
    }
}
