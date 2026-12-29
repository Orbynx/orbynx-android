package com.orbynx.orbynx_android.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.MainActivity
import com.orbynx.orbynx_android.files.mac.IncomingFiles
import com.orbynx.orbynx_android.files.mac.detail
import com.orbynx.orbynx_android.files.mac.headline
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first

/**
 * Shows the files that Macs send to this phone, also while the app is closed:
 * how much is here, and at last that they arrived. Before that the question, if
 * the user wants to be asked. [ForegroundService] runs it.
 */
class OfferNotifications(private val context: Context) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    /** What a notification shows, so that it is posted again only if that changed. */
    private data class Content(val title: String, val text: String, val percent: Int?, val channel: String)

    /** Follows [all] until cancelled. */
    suspend fun follow(all: Flow<List<IncomingFiles>>) {
        createChannels()
        val shown = HashMap<Long, Content>()
        try {
            // Those of a process that was killed: nothing goes on there any more. What arrived stays.
            notifications.activeNotifications.filter { it.id == NOTIFICATION_ID && it.notification.channelId != DONE }
                .forEach { notifications.cancel(it.tag, NOTIFICATION_ID) }
            // The service started again. The user knows these already, and may have dismissed them.
            all.first().filter { it.isOver }.forEach { shown[it.id] = it.content }
            all.conflate().collect { files ->
                for (gone in shown.keys - files.mapTo(HashSet()) { it.id }) {
                    notifications.cancel("$gone", NOTIFICATION_ID)
                    shown.remove(gone)
                }
                for (one in files) {
                    val content = one.content
                    if (shown.put(one.id, content) != content) notifications.notify("${one.id}", NOTIFICATION_ID, build(one, content))
                }
                // Android drops updates that come too fast, and then the last one could be missing.
                delay(UPDATE_MILLIS)
            }
        } finally {
            // Nothing goes on now, and nobody hears an answer.
            shown.filterValues { it.channel != DONE }.keys.forEach { notifications.cancel("$it", NOTIFICATION_ID) }
        }
    }

    private val IncomingFiles.content get() = Content(headline, detail, percent, channel)

    private val IncomingFiles.channel get() = when {
        state == IncomingFiles.State.Asking -> QUESTIONS
        isOver -> DONE
        else -> PROGRESS
    }

    private val IncomingFiles.percent get() = if (isOver || state == IncomingFiles.State.Asking) null else (progress * 100).toInt()

    private fun createChannels() = notifications.createNotificationChannels(
        listOf(
            // High: it must be seen now, because someone waits at the Mac.
            NotificationChannel(QUESTIONS, "Files that a Mac wants to send", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(PROGRESS, "Progress of files from your Macs", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(DONE, "Files that arrived", NotificationManager.IMPORTANCE_DEFAULT),
        ),
    )

    private fun build(files: IncomingFiles, content: Content): Notification {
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

    private fun button(title: String, action: String, id: Long): Notification.Action {
        val intent = Intent(context, ForegroundService::class.java).setAction(action).putExtra(ForegroundService.EXTRA_OFFER, id)
        val pressed = PendingIntent.getService(context, id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null as Icon?, title, pressed).build()
    }

    private companion object {
        const val NOTIFICATION_ID = 3
        const val QUESTIONS = "offers"
        const val PROGRESS = "offer-progress"
        const val DONE = "offers-done"
        const val UPDATE_MILLIS = 500L
    }
}
