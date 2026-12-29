package com.orbynx.orbynx_android.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.MainActivity
import com.orbynx.orbynx_android.files.mac.IncomingFiles
import com.orbynx.orbynx_android.files.mac.detail
import com.orbynx.orbynx_android.files.mac.headline

/**
 * Shows the files that Macs send to this phone, also while the app is closed:
 * how much is here, and at last that they arrived. Before that the question, if
 * the user wants to be asked.
 */
class OfferNotifications(context: Context) : TransferNotifications<IncomingFiles>(context, notificationId = 3, doneChannel = DONE) {
    override val IncomingFiles.key get() = id
    override val IncomingFiles.isDone get() = isOver
    override val IncomingFiles.content get() = Content(headline, detail, percent, channel)

    private val IncomingFiles.channel get() = when {
        state == IncomingFiles.State.Asking -> QUESTIONS
        isOver -> DONE
        else -> PROGRESS
    }

    private val IncomingFiles.percent get() = if (isOver || state == IncomingFiles.State.Asking) null else (progress * 100).toInt()

    override fun createChannels(notifications: NotificationManager) = notifications.createNotificationChannels(
        listOf(
            // High: it must be seen now, because someone waits at the Mac.
            NotificationChannel(QUESTIONS, "Files that a Mac wants to send", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(PROGRESS, "Progress of files from your Macs", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(DONE, "Files that arrived", NotificationManager.IMPORTANCE_DEFAULT),
        ),
    )

    override fun build(files: IncomingFiles, content: Content): Notification {
        val open = Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_SHOW_DOWNLOADS)
        val builder = Notification.Builder(context, content.channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(content.channel != DONE)
        when (content.channel) {
            QUESTIONS -> builder.setCategory(Notification.CATEGORY_REMINDER)
                .addAction(button("Decline", ForegroundService.ACTION_REMOVE_OFFER, files.id))
                .addAction(button("Accept", ForegroundService.ACTION_ACCEPT_OFFER, files.id))
            PROGRESS -> builder.setCategory(Notification.CATEGORY_PROGRESS).setOngoing(true).setShowWhen(false)
                .setProgress(100, content.percent ?: 0, files.state == IncomingFiles.State.Waiting && files.received == 0L)
                .addAction(button("Stop", ForegroundService.ACTION_REMOVE_OFFER, files.id))
            // Opened, it shows the whole text.
            else -> builder.setAutoCancel(true).setStyle(Notification.BigTextStyle().bigText(content.text))
        }
        return builder.build()
    }

    private companion object {
        const val QUESTIONS = "offers"
        const val PROGRESS = "offer-progress"
        const val DONE = "offers-done"
    }
}
