package com.orbynx.orbynx_android.notifications

import com.orbynx.orbynx_android.communication.NotificationCommand
import com.orbynx.orbynx_android.communication.NotificationImage
import com.orbynx.orbynx_android.communication.NotificationResult
import com.orbynx.orbynx_android.communication.NotificationResult.Failure
import com.orbynx.orbynx_android.communication.NotificationSync
import com.orbynx.orbynx_android.communication.PeerMessage
import com.orbynx.orbynx_android.communication.PhoneNotification
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** A notification on this phone: what Macs get, and what is needed to act on it. */
class ActiveNotification(
    /** Android's own. It can contain private text, so Macs only get a hash of it. */
    val key: String,
    val content: PhoneNotification,
    /** PNG, by the ids that [content] uses. */
    val images: Map<String, ByteArray> = emptyMap(),
    /** What a reply goes to. The same while the chat is. */
    val conversation: String = content.title,
    /** The actions that Android runs only on an unlocked phone. */
    val lockedActions: Set<Int> = emptySet(),
    val group: String? = null,
    /** It stands for all others of its [group]. */
    val isGroupSummary: Boolean = false,
)

/** What acts on the notifications: the listener, while the system has bound it. */
interface NotificationControls {
    val isPhoneLocked: Boolean

    fun clear(keys: List<String>)
    fun snooze(key: String, millis: Long)

    /** Returns `false` if the app didn't take it. */
    fun press(key: String, action: Int, text: String?): Boolean
}

/**
 * The notifications that are on this phone now. [PhoneNotificationListener]
 * fills it and carries out what Macs ask for.
 *
 * All of it is private: it stays in memory, only leaves this phone in a session
 * with a linked Mac, and is never logged.
 */
class PhoneNotifications(
    /** Whether the user lets Orbynx read them. */
    private val isAllowed: () -> Boolean,
    /** Asks the system to bind the listener. It does so by itself after the user allowed it. */
    private val requestListener: () -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class State(val access: Boolean, val active: Map<String, Held> = emptyMap()) {
        /** What a Mac sees, by id, newest first. */
        val visible: Map<String, ActiveNotification> by lazy {
            val groups = active.values.filterNot { it.notification.isGroupSummary }.mapNotNullTo(HashSet()) { it.notification.group }
            active.values.map { it.notification }
                .filterNot { it.isGroupSummary && it.group in groups }
                .sortedByDescending { it.content.time }
                .take(PhoneNotification.MAX_NOTIFICATIONS)
                .associateBy { it.content.id }
        }
    }

    private class Held(
        val notification: ActiveNotification,
        val changedAt: Long,
        /** The conversations of earlier revisions, for replies to them. */
        val earlier: Map<String, String> = emptyMap(),
    )

    /** `null` until it is known: a Mac must not take a listener that is only starting for an empty list. */
    private val state = MutableStateFlow<State?>(null)
    private val controls = MutableStateFlow<NotificationControls?>(null)

    // What the listener reports.

    /** The system bound the listener. [active] is everything there is now. */
    fun connected(controls: NotificationControls, active: List<ActiveNotification>) {
        val now = clock()
        state.update { old -> State(true, active.associate { it.key to hold(it, old?.active?.get(it.key), now) }) }
        this.controls.value = controls
    }

    /** The list stays: the system may bind the listener again, and nothing has been cleared. */
    fun disconnected(controls: NotificationControls) {
        this.controls.compareAndSet(controls, null)
    }

    fun posted(notification: ActiveNotification) {
        val now = clock()
        state.update { old ->
            if (old?.access != true) old
            else State(true, old.active + (notification.key to hold(notification, old.active[notification.key], now)))
        }
    }

    fun removed(key: String) = state.update { old -> if (old == null || key !in old.active) old else State(old.access, old.active - key) }

    private fun hold(new: ActiveNotification, old: Held?, now: Long): Held {
        if (old == null) return Held(new, now)
        // Apps often post twice, the second time quietly. That must not hide the first.
        val alerts = old.notification.content.alerts && now - old.changedAt < QUIET_UPDATE_MILLIS
        val merged = if (!alerts || new.content.alerts) new else ActiveNotification(
            new.key, new.content.copy(alerts = true), new.images, new.conversation, new.lockedActions, new.group, new.isGroupSummary,
        )
        val earlier = old.earlier + (old.notification.content.revision to old.notification.conversation)
        return Held(merged, now, earlier.entries.toList().takeLast(MAX_EARLIER).associate { it.toPair() })
    }

    /**
     * Keeps the listener bound until cancelled. The system usually does that,
     * but not always after the app was updated or its process died.
     */
    suspend fun keepListening(): Unit = controls.collectLatest { bound ->
        if (bound != null) return@collectLatest
        // When the user takes the access back, the listener ends a moment before that is known.
        delay(UNBOUND_MILLIS)
        while (isAllowed()) {
            requestListener()
            delay(REBIND_MILLIS)
        }
        state.value = State(access = false)
    }

    // What Macs get.

    /**
     * The whole list, then every change, for one Mac. It compares what the Mac
     * has with what exists now, so a slow network skips steps in between and
     * never ends up with a wrong list.
     */
    fun updates(): Flow<PeerMessage> = flow {
        var known: State? = null
        /** By id: the revision that the Mac has, and when it was sent. */
        val sent = HashMap<String, Pair<String, Long>>()
        while (true) {
            state.first { it != null && it !== known }
            // Apps post a chat and its group one after the other. Seen halfway, it would flicker.
            delay(SETTLE_MILLIS)
            val now = state.value ?: continue
            if (known?.access != now.access) {
                sent.clear()
                emit(PeerMessage.NotificationsSynced(NotificationSync(now.access, now.visible.keys.toList())))
            }
            val gone = sent.keys - now.visible.keys
            if (gone.isNotEmpty()) {
                sent -= gone
                emit(PeerMessage.NotificationsRemoved(gone.toList()))
            }
            var wait: Long? = null
            for ((id, notification) in now.visible) {
                val (revision, sentAt) = sent[id] ?: (null to 0L)
                if (revision == notification.content.revision) continue
                val rest = MIN_INTERVAL_MILLIS - (clock() - sentAt)
                if (revision != null && rest > 0) {
                    wait = minOf(wait ?: rest, rest)
                    continue
                }
                emit(PeerMessage.NotificationPosted(notification.content))
                sent[id] = notification.content.revision to clock()
            }
            known = now
            if (wait != null) {
                // A notification that changes all the time. Other changes go on meanwhile.
                withTimeoutOrNull(wait) { state.first { it !== now } }
                known = State(now.access)
            }
        }
    }

    /** Has an answer for every id. */
    fun image(id: String): NotificationImage =
        NotificationImage(id, state.value?.visible?.values?.firstNotNullOfOrNull { it.images[id] }?.let(Base64.getEncoder()::encodeToString))

    /** Does what a Mac's user asked for. It always has an answer. */
    fun perform(command: NotificationCommand): NotificationResult = NotificationResult(command.request, failure(command))

    private fun failure(command: NotificationCommand): Failure? {
        val now = state.value
        val controls = controls.value
        if (now?.access != true || controls == null || !isAllowed()) return Failure.NO_ACCESS
        return when (command) {
            is NotificationCommand.Clear -> {
                val seen = command.ids.mapNotNull { now.visible[it] }
                val keys = seen.filter { it.content.clearable }.mapTo(HashSet()) { it.key }
                if (keys.isEmpty()) return if (seen.isEmpty()) Failure.GONE else Failure.FAILED
                // Android leaves the summary of a group behind, and it would appear as a new notification.
                val left = now.active.values.map { it.notification }.filter { !it.isGroupSummary && it.key !in keys }.map { it.group }
                val summaries = now.active.values.map { it.notification }.filter { summary ->
                    summary.isGroupSummary && summary.content.clearable && summary.group !in left && seen.any { it.group == summary.group }
                }
                controls.clear((keys + summaries.map { it.key }).toList())
                null
            }
            is NotificationCommand.Snooze -> {
                controls.snooze(now.visible[command.id]?.key ?: return Failure.GONE, command.minutes * 60_000L)
                null
            }
            is NotificationCommand.Press -> press(command, now, controls)
        }
    }

    private fun press(command: NotificationCommand.Press, now: State, controls: NotificationControls): Failure? {
        val notification = now.visible[command.id] ?: return Failure.GONE
        val actions = notification.content.actions
        val seen = actions.find { it.id == command.action }
        val action = when {
            command.revision == notification.content.revision -> seen
            // Never a button that the user didn't see. But chats go on while
            // someone types, and the reply still belongs to the same one.
            command.text != null &&
                now.active.getValue(notification.key).earlier[command.revision] == notification.conversation ->
                actions.find { it.kind == PhoneNotification.Action.Kind.REPLY }
            else -> null
        } ?: return Failure.CHANGED
        if ((action.kind == PhoneNotification.Action.Kind.REPLY) != (command.text != null)) return Failure.FAILED
        // Android asks for the unlock only in its own list of notifications, not here.
        if (action.id in notification.lockedActions && controls.isPhoneLocked) return Failure.LOCKED
        return if (controls.press(notification.key, action.id, command.text)) null else Failure.FAILED
    }

    private companion object {
        const val SETTLE_MILLIS = 150L

        /** For one notification that changes all the time, such as a progress. */
        const val MIN_INTERVAL_MILLIS = 1_000L
        const val QUIET_UPDATE_MILLIS = 2_000L
        const val UNBOUND_MILLIS = 500L
        const val REBIND_MILLIS = 10_000L
        const val MAX_EARLIER = 20
    }
}
