package com.orbynx.orbynx_android.background

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first

/**
 * One notification for each group of files on its way, and what became of it.
 * [ForegroundService] runs it. Never log its titles.
 */
abstract class TransferNotifications<Files>(
    protected val context: Context,
    /** Different for each kind. */
    private val notificationId: Int,
    /** Those in it stay when the service ends. */
    private val doneChannel: String,
) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    /** What a notification shows, so that it is posted again only if that changed. */
    protected data class Content(val title: String, val text: String, val percent: Int?, val channel: String)

    protected abstract val Files.key: Long
    protected abstract val Files.isDone: Boolean
    protected abstract val Files.content: Content
    protected abstract fun createChannels(notifications: NotificationManager)
    protected abstract fun build(files: Files, content: Content): Notification

    /** Follows [all] until cancelled. */
    suspend fun follow(all: Flow<List<Files>>) {
        createChannels(notifications)
        val shown = HashMap<Long, Content>()
        try {
            // Those of a process that was killed: nothing goes on there any more. What is done stays.
            notifications.activeNotifications.filter { it.id == notificationId && it.notification.channelId != doneChannel }
                .forEach { notifications.cancel(it.tag, notificationId) }
            // The service started again. The user knows these already, and may have dismissed them.
            all.first().filter { it.isDone }.forEach { shown[it.key] = it.content }
            all.conflate().collect { current ->
                for (gone in shown.keys - current.mapTo(HashSet()) { it.key }) {
                    notifications.cancel("$gone", notificationId)
                    shown.remove(gone)
                }
                for (one in current) {
                    val content = one.content
                    if (shown.put(one.key, content) != content) notifications.notify("${one.key}", notificationId, build(one, content))
                }
                // Android drops updates that come too fast, and then the last one could be missing.
                delay(UPDATE_MILLIS)
            }
        } finally {
            // Nothing goes on now, and nobody hears an answer.
            shown.filterValues { it.channel != doneChannel }.keys.forEach { notifications.cancel("$it", notificationId) }
        }
    }

    /** One that [ForegroundService] answers. */
    protected fun button(title: String, action: String, id: Long): Notification.Action {
        val intent = Intent(context, ForegroundService::class.java).setAction(action).putExtra(ForegroundService.EXTRA_OFFER, id)
        val pressed = PendingIntent.getService(context, id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null as Icon?, title, pressed).build()
    }

    private companion object {
        const val UPDATE_MILLIS = 500L
    }
}
