package com.orbynx.orbynx_android.notifications

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.orbynx.orbynx_android.app.OrbynxApplication
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * How Android lets an app see and use the notifications of others. The system
 * starts it once the user turned on Notification access, and not Orbynx.
 *
 * It only hands over what the system reports, to [PhoneNotifications], and
 * carries out what that asks for. Sending it to Macs is the work of a
 * background service.
 */
class PhoneNotificationListener : NotificationListenerService(), NotificationControls {
    private sealed interface Event {
        data object Connected : Event
        class Posted(val notification: StatusBarNotification, val ranking: Ranking) : Event
        class Removed(val key: String) : Event
    }

    private val notifications get() = (application as OrbynxApplication).notifications
    private val reader by lazy { NotificationReader(applicationContext) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** In the order of the system. Reading them takes too long for the main thread. */
    private val events = Channel<Event>(Channel.UNLIMITED)

    /** What the system has now, to act on. By key. */
    private val active = ConcurrentHashMap<String, Notification>()

    override fun onCreate() {
        super.onCreate()
        scope.launch { for (event in events) handle(event) }
    }

    override fun onListenerConnected() {
        events.trySend(Event.Connected)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) {
        events.trySend(Event.Posted(sbn, rankingMap.of(sbn.key)))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        events.trySend(Event.Removed(sbn.key))
    }

    override fun onListenerDisconnected() = notifications.disconnected(this)

    override fun onDestroy() {
        notifications.disconnected(this)
        scope.cancel()
        super.onDestroy()
    }

    private fun handle(event: Event) {
        when (event) {
            Event.Connected -> {
                val (all, ranking) = try {
                    activeNotifications.orEmpty() to currentRanking
                } catch (_: RuntimeException) {
                    return // The system has unbound it again.
                }
                active.clear()
                notifications.connected(this, all.mapNotNull { read(it, ranking.of(it.key), isUpdate = false) })
            }
            is Event.Posted -> {
                val isUpdate = active.containsKey(event.notification.key)
                val notification = read(event.notification, event.ranking, isUpdate)
                // It can also have become one that stays on this phone.
                if (notification != null) notifications.posted(notification) else remove(event.notification.key)
            }
            is Event.Removed -> remove(event.key)
        }
    }

    private fun read(sbn: StatusBarNotification, ranking: Ranking, isUpdate: Boolean): ActiveNotification? = try {
        reader.read(sbn, ranking, isUpdate)?.also { active[sbn.key] = sbn.notification }
    } catch (_: RuntimeException) {
        null // Other apps can put anything in there. One that can't be read must not stop the others.
    }

    private fun remove(key: String) {
        active.remove(key)
        notifications.removed(key)
    }

    private fun RankingMap.of(key: String) = Ranking().also { getRanking(key, it) }

    // What Macs ask for.

    override val isPhoneLocked get() = getSystemService(KeyguardManager::class.java).isDeviceLocked

    override fun clear(keys: List<String>) = cancelNotifications(keys.toTypedArray())

    override fun snooze(key: String, millis: Long) = snoozeNotification(key, millis)

    override fun press(key: String, action: Int, text: String?): Boolean {
        val pressed = active[key]?.actions?.getOrNull(action) ?: return false
        val fill = Intent()
        if (text != null) {
            val inputs = pressed.remoteInputs.orEmpty()
            val answers = Bundle()
            for (input in inputs) if (input.allowFreeFormInput) answers.putCharSequence(input.resultKey, text)
            RemoteInput.addResultsToIntent(inputs, fill, answers)
            RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT)
        }
        return try {
            pressed.actionIntent.send(this, 0, fill)
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        }
    }

    companion object {
        fun component(context: Context) = ComponentName(context, PhoneNotificationListener::class.java)

        /** Whether the user turned on "Notification access" for Orbynx. */
        fun isAllowed(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))
    }
}
