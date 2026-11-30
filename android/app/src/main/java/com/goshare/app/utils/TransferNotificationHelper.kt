package com.goshare.app.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Handles posting system notifications when FTP Client downloads or uploads files.
 * Progress updates are strictly silent and throttled to prevent notification ringing/vibration spam.
 */
object TransferNotificationHelper {

    private const val CHANNEL_PROGRESS_ID = "goshare_transfers_progress_v2"
    private const val CHANNEL_PROGRESS_NAME = "File Transfer Progress"

    private const val CHANNEL_COMPLETION_ID = "goshare_transfers_completion_v2"
    private const val CHANNEL_COMPLETION_NAME = "File Transfer Alerts"

    private val notificationIdGenerator = AtomicInteger(3000)

    // Throttling maps to avoid posting notifications for every 1% increment
    private val lastUpdateTimes = ConcurrentHashMap<Int, Long>()
    private val lastUpdatePercents = ConcurrentHashMap<Int, Int>()

    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

            // 1. Silent Progress Channel (IMPORTANCE_LOW -> No sound, no vibration)
            val progressChannel = NotificationChannel(
                CHANNEL_PROGRESS_ID,
                CHANNEL_PROGRESS_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows silent ongoing progress for active file transfers"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(progressChannel)

            // 2. Completion / Failure Alert Channel
            val completionChannel = NotificationChannel(
                CHANNEL_COMPLETION_ID,
                CHANNEL_COMPLETION_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Alerts when file transfers finish or fail"
                setShowBadge(true)
            }
            manager.createNotificationChannel(completionChannel)
        }
    }

    fun showTransferStarted(context: Context, fileName: String, isUpload: Boolean): Int {
        createNotificationChannels(context)
        val id = notificationIdGenerator.incrementAndGet()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        val action = if (isUpload) "Uploading" else "Downloading"
        val icon = if (isUpload) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download

        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(icon)
            .setContentTitle("$action $fileName")
            .setContentText("Transfer in progress...")
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        manager?.notify(id, notification)
        return id
    }

    fun showProgressNotification(context: Context, fileName: String, progress: Int, isUpload: Boolean) {
        val id = fileName.hashCode()
        val now = System.currentTimeMillis()
        val lastTime = lastUpdateTimes[id] ?: 0L
        val lastPercent = lastUpdatePercents[id] ?: -1

        // Strict throttle: only update if 0%, 100%, or at least 3% change and at least 600ms passed
        val percent = progress.coerceIn(0, 100)
        if (percent != 0 && percent != 100) {
            if (percent - lastPercent < 3 || now - lastTime < 600L) {
                return
            }
        }

        lastUpdateTimes[id] = now
        lastUpdatePercents[id] = percent

        createNotificationChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val action = if (isUpload) "Uploading" else "Downloading"
        val icon = if (isUpload) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download

        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(icon)
            .setContentTitle("$action $fileName")
            .setContentText(if (percent > 0) "$percent%" else "Transfer in progress...")
            .setProgress(100, percent, percent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        manager?.notify(id, notification)
    }

    fun showTransferCompleted(
        context: Context,
        notificationId: Int,
        fileName: String,
        isUpload: Boolean,
        location: String? = null
    ) {
        lastUpdateTimes.remove(notificationId)
        lastUpdatePercents.remove(notificationId)
        createNotificationChannels(context)

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        // Cancel the ongoing progress notification
        manager?.cancel(notificationId)

        val action = if (isUpload) "Upload" else "Download"
        val text = if (isUpload) {
            "Successfully uploaded $fileName"
        } else {
            "Saved to ${location ?: "device storage"}"
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETION_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("$action Complete: $fileName")
            .setContentText(text)
            .setAutoCancel(true)
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        manager?.notify(notificationId, notification)
    }

    fun showTransferFailed(
        context: Context,
        notificationId: Int,
        fileName: String,
        isUpload: Boolean,
        errorMsg: String
    ) {
        lastUpdateTimes.remove(notificationId)
        lastUpdatePercents.remove(notificationId)
        createNotificationChannels(context)

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        // Cancel the ongoing progress notification
        manager?.cancel(notificationId)

        val action = if (isUpload) "Upload" else "Download"
        val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETION_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("$action Failed: $fileName")
            .setContentText(errorMsg)
            .setAutoCancel(true)
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        manager?.notify(notificationId, notification)
    }

    fun showBatchTransferProgress(
        context: Context,
        notificationId: Int,
        currentIndex: Int,
        totalCount: Int,
        currentFileName: String
    ) {
        createNotificationChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Batch Download ($currentIndex of $totalCount files)")
            .setContentText(currentFileName)
            .setProgress(totalCount, currentIndex, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        manager?.notify(notificationId, notification)
    }

    fun showBatchTransferCompleted(
        context: Context,
        notificationId: Int,
        totalCount: Int,
        location: String? = null
    ) {
        createNotificationChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.cancel(notificationId)

        val text = "Downloaded $totalCount files to ${location ?: "device storage"}"
        val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETION_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Batch Download Complete ($totalCount files)")
            .setContentText(text)
            .setAutoCancel(true)
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        manager?.notify(notificationId, notification)
    }

    fun showBatchTransferFailed(
        context: Context,
        notificationId: Int,
        completedCount: Int,
        totalCount: Int,
        errorMsg: String
    ) {
        createNotificationChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.cancel(notificationId)

        val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETION_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Batch Download Stopped ($completedCount of $totalCount done)")
            .setContentText(errorMsg)
            .setAutoCancel(true)
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        manager?.notify(notificationId, notification)
    }

    fun showCompletionNotification(
        context: Context,
        fileName: String,
        isSuccess: Boolean,
        errorMsg: String?,
        isUpload: Boolean
    ) {
        val id = fileName.hashCode()
        if (isSuccess) {
            showTransferCompleted(context, id, fileName, isUpload, null)
        } else {
            showTransferFailed(context, id, fileName, isUpload, errorMsg ?: "Transfer failed")
        }
    }
}
