package com.orbynx.orbynx_android.notifications

import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Process
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.scale
import com.orbynx.orbynx_android.communication.NotificationLimits
import com.orbynx.orbynx_android.shared.printable
import com.orbynx.protocol.PhoneNotification
import com.orbynx.protocol.PhoneNotification.Action
import com.orbynx.protocol.PhoneNotification.Message
import com.orbynx.protocol.PhoneNotificationKt
import com.orbynx.protocol.copy
import com.orbynx.protocol.phoneNotification
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/** Turns Android's notifications into what Macs get. It decodes pictures, so call it off the main thread. */
class NotificationReader(private val context: Context) {
    private class AppInfo(val app: PhoneNotification.App, val icon: Pair<String, ByteArray>?)

    private val apps = LruCache<String, AppInfo>(64)

    /**
     * `null` for notifications that stay on this phone: ongoing ones such as
     * music, calls and downloads, those that the app marked for this device
     * only, those of the work profile, and Orbynx's own.
     */
    fun read(sbn: StatusBarNotification, ranking: Ranking?, isUpdate: Boolean): ActiveNotification? {
        val notification = sbn.notification
        val hidden = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_LOCAL_ONLY
        if (sbn.packageName == context.packageName || sbn.user != Process.myUserHandle() ||
            notification.flags and hidden != 0 || notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) ||
            notification.category == Notification.CATEGORY_CALL
        ) {
            return null
        }
        val info = apps[sbn.packageName] ?: describe(sbn.packageName).also { apps.put(sbn.packageName, it) }
        val chat = messages(notification)
        val user = notification.extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, Person::class.java)?.key
        val avatar = (notification.getLargeIcon() ?: chat.lastOrNull { it.senderPerson != null }?.senderPerson?.icon)?.let(::picture)
        val extras = notification.extras
        val title = printable(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE), NotificationLimits.MAX_TITLE)
            .ifEmpty { printable(extras.getCharSequence(Notification.EXTRA_TITLE), NotificationLimits.MAX_TITLE) }
        val text = sequenceOf(
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            extras.getCharSequence(Notification.EXTRA_TEXT),
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n"),
            notification.tickerText,
        ).map { printable(it, NotificationLimits.MAX_TEXT) }.firstOrNull { it.isNotEmpty() }.orEmpty()
        if (title.isEmpty() && text.isEmpty() && chat.isEmpty()) return null

        val content = phoneNotification {
            id = hash(sbn.key.toByteArray(), NotificationLimits.ID_LENGTH)
            app = info.app
            this.title = title
            this.text = text
            avatar?.let { this.avatar = it.first }
            messages += chat.map {
                PhoneNotificationKt.message {
                    printable(it.senderPerson?.name, NotificationLimits.MAX_NAME).ifEmpty { null }?.let { name -> sender = name }
                    this.text = printable(it.text, NotificationLimits.MAX_MESSAGE)
                    time = it.timestamp / 1_000
                    mine = it.senderPerson == null || user != null && it.senderPerson?.key == user
                }
            }
            time = (notification.`when`.takeIf { it > 0 } ?: sbn.postTime) / 1_000
            alerts = ranking != null && ranking.importance >= NotificationManager.IMPORTANCE_DEFAULT && ranking.matchesInterruptionFilter() &&
                !(isUpdate && notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            clearable = sbn.isClearable
            actions += actions(notification)
        }.fitting()
        return ActiveNotification(
            key = sbn.key,
            content = content.copy { revision = content.contentHash() },
            images = listOfNotNull(info.icon, avatar).toMap(),
            conversation = notification.shortcutId ?: title,
            lockedActions = notification.actions.orEmpty().withIndex().filter { it.value.isAuthenticationRequired }.mapTo(HashSet()) { it.index },
            group = sbn.groupKey,
            isGroupSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
        )
    }

    private fun messages(notification: Notification): List<Notification.MessagingStyle.Message> =
        @Suppress("DEPRECATION") // The new call checks for the exact class, and these are bundles.
        Notification.MessagingStyle.Message.getMessagesFromBundleArray(notification.extras.getParcelableArray(Notification.EXTRA_MESSAGES))
            .filter { !it.text.isNullOrBlank() }.takeLast(NotificationLimits.MAX_MESSAGES)

    /** Without those that open a screen: Android blocks that for an app in the background. */
    private fun actions(notification: Notification): List<Action> = notification.actions.orEmpty().withIndex().mapNotNull { (index, action) ->
        val title = printable(action.title, NotificationLimits.MAX_NAME)
        val inputs = action.remoteInputs.orEmpty()
        if (title.isEmpty() || action.isContextual || action.actionIntent?.isActivity != false) return@mapNotNull null
        val reply = inputs.firstOrNull { it.allowFreeFormInput }
        when {
            reply != null -> PhoneNotificationKt.action {
                id = index
                this.title = title
                kind = Action.Kind.KIND_REPLY
                choices += reply.choices.orEmpty().map { printable(it, NotificationLimits.MAX_NAME) }.filter { it.isNotEmpty() }
                    .take(NotificationLimits.MAX_CHOICES)
            }
            inputs.isEmpty() -> PhoneNotificationKt.action {
                id = index
                this.title = title
                kind = Action.Kind.KIND_BUTTON
            }
            else -> null // It needs a choice or a file, which the Mac can't give.
        }
    }.sortedBy { it.kind }.take(NotificationLimits.MAX_ACTIONS)

    private fun describe(packageName: String): AppInfo {
        val (name, drawable) = try {
            context.packageManager.run { getApplicationInfo(packageName, 0).let { getApplicationLabel(it) to getApplicationIcon(it) } }
        } catch (_: PackageManager.NameNotFoundException) {
            null to null // It has no icon in the launcher, such as the system's own.
        }
        val icon = drawable?.let(::png)
        val label = printable(name, NotificationLimits.MAX_NAME).ifEmpty { packageName.take(NotificationLimits.MAX_NAME) }
        val app = PhoneNotificationKt.app {
            id = packageName
            this.name = label
            icon?.let { this.icon = it.first }
        }
        return AppInfo(app, icon)
    }

    /** Only pictures that came with the notification or the app: an address could point at files that only Orbynx may read. */
    private fun picture(icon: Icon): Pair<String, ByteArray>? = when (icon.type) {
        Icon.TYPE_BITMAP, Icon.TYPE_ADAPTIVE_BITMAP, Icon.TYPE_DATA, Icon.TYPE_RESOURCE -> try {
            icon.loadDrawable(context)?.let(::png)
        } catch (_: RuntimeException) {
            null // The other app's picture is broken. The notification is shown without it.
        }
        else -> null
    }

    /** The picture and its id. */
    private fun png(drawable: Drawable): Pair<String, ByteArray>? {
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: NotificationLimits.MAX_IMAGE_SIZE
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: NotificationLimits.MAX_IMAGE_SIZE
        for (size in listOf(NotificationLimits.MAX_IMAGE_SIZE, 96, 64)) {
            val scale = minOf(1f, size.toFloat() / maxOf(width, height))
            val (w, h) = maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
            // Drawn large and then made small, because drawing it small directly looks rough.
            val bitmap = if (maxOf(width, height) <= 512) drawable.toBitmap(width, height).scale(w, h) else drawable.toBitmap(w, h)
            val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            if (bytes.size <= NotificationLimits.MAX_IMAGE_BYTES) return hash(bytes, NotificationLimits.ID_LENGTH) to bytes
        }
        return null
    }

    companion object {
        /** The first [length] hex digits of a SHA-256. */
        fun hash(bytes: ByteArray, length: Int): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString().take(length)
    }
}

/** Shortens it until it fits in one message: first the oldest chat messages go, then half of the text. */
internal fun PhoneNotification.fitting(): PhoneNotification {
    var fitting = this
    while (fitting.serializedSize > NotificationLimits.MAX_BYTES) {
        fitting = if (fitting.messagesCount > 0) {
            fitting.toBuilder().removeMessages(0).build()
        } else {
            val half = printable(fitting.text, fitting.text.codePointCount(0, fitting.text.length) / 2)
            fitting.copy { text = half }
        }
    }
    return fitting
}

/**
 * The same for the same content, also after this app was restarted or updated.
 * It covers everything except `revision` and `alerts`.
 *
 * It doesn't hash the encoded message, because Protocol Buffers don't promise
 * the same bytes for the same content. When you add a field to the message, add
 * it here too. Every text has its length in front of it, so that none can take
 * a part of the next one.
 */
internal fun PhoneNotification.contentHash(): String {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).run {
        fun write(text: String?) {
            val encoded = text?.toByteArray()
            writeInt(encoded?.size ?: -1)
            encoded?.let { write(it) }
        }
        write(id)
        write(app.id)
        write(app.name)
        write(if (app.hasIcon()) app.icon else null)
        write(title)
        write(text)
        write(if (hasAvatar()) avatar else null)
        writeInt(messagesCount)
        for (message in messagesList) {
            write(if (message.hasSender()) message.sender else null)
            write(message.text)
            writeLong(message.time)
            writeBoolean(message.mine)
        }
        writeLong(time)
        writeBoolean(clearable)
        writeInt(actionsCount)
        for (action in actionsList) {
            writeInt(action.id)
            write(action.title)
            writeInt(action.kindValue)
            writeInt(action.choicesCount)
            action.choicesList.forEach(::write)
        }
    }
    return NotificationReader.hash(bytes.toByteArray(), NotificationLimits.REVISION_LENGTH)
}
