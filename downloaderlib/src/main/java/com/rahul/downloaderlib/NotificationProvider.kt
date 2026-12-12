package com.rahul.downloaderlib

import android.app.Notification
import android.content.Context

/** Owns the notification UI. Default: [com.rahul.downloaderlib.notification.DefaultNotificationProvider]. */
public interface NotificationProvider {
    public fun ensureChannel(context: Context)
    /** One summary notification for all active downloads (shown while the engine runs in the foreground). */
    public fun summary(context: Context, active: List<DownloadInfo>): Notification
}
