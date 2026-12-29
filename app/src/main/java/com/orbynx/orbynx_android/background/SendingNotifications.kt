package com.orbynx.orbynx_android.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.sending.SendActivity
import com.orbynx.orbynx_android.sending.Sending
import com.orbynx.orbynx_android.sending.detail
import com.orbynx.orbynx_android.sending.headline

/** Shows the files that this phone sends to a Mac: how much has left, and at last whether they are there. */
class SendingNotifications(context: Context) : TransferNotifications<Sending>(context, notificationId = 4, doneChannel = DONE) {
    override val Sending.key get() = id
    override val Sending.isDone get() = isOver
    override val Sending.content
        get() = Content(headline, detail, if (isOver) null else (progress * 100).toInt(), if (isOver) DONE else PROGRESS)

    override fun createChannels(notifications: NotificationManager) = notifications.createNotificationChannels(
        listOf(
            NotificationChannel(PROGRESS, "Progress of files to your Macs", NotificationManager.IMPORTANCE_LOW),
            // Low: the user sent them just now, and usually still looks.
            NotificationChannel(DONE, "Files that were sent", NotificationManager.IMPORTANCE_LOW),
        ),
    )

    override fun build(files: Sending, content: Content): Notification {
        val open = PendingIntent.getActivity(context, 0, SendActivity.intent(context), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(context, content.channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(open)
        if (files.isOver) {
            builder.setAutoCancel(true).setStyle(Notification.BigTextStyle().bigText(content.text))
        } else {
            builder.setCategory(Notification.CATEGORY_PROGRESS).setOngoing(true).setShowWhen(false).setOnlyAlertOnce(true)
                .setProgress(100, content.percent ?: 0, files.state == Sending.State.Waiting && files.sent == 0L)
                .addAction(button("Stop", ForegroundService.ACTION_STOP_SENDING, files.id))
        }
        return builder.build()
    }

    private companion object {
        const val PROGRESS = "sending-progress"
        const val DONE = "sending-done"
    }
}
