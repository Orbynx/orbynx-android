package com.orbynx.orbynx_android.messages

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Telephony
import android.provider.Telephony.Sms
import androidx.core.content.edit
import com.orbynx.protocol.PhoneContact
import com.orbynx.protocol.TextMessage
import com.orbynx.protocol.phoneContact
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Android's list of texts and contacts. Only the app for texts may change them, so Orbynx can't mark one as read there. See [ReadMarks]. */
class SystemTexts(private val context: Context) : TextStore {
    override fun isAllowed() = PERMISSIONS_FOR_TEXTS.all(::has)

    /** Whether Macs can see names, and pick someone to write to. */
    fun sharesContacts() = has(Manifest.permission.READ_CONTACTS)

    private fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun texts(thread: Long?): List<StoredText>? = query(
        Sms.CONTENT_URI, arrayOf(Sms._ID, Sms.THREAD_ID, Sms.ADDRESS, Sms.DATE, Sms.TYPE, Sms.READ),
        "${Sms.TYPE} != ${Sms.MESSAGE_TYPE_DRAFT}" + if (thread == null) "" else " AND ${Sms.THREAD_ID} = $thread",
    ) { row ->
        val type = row.getInt(4)
        StoredText(
            id = row.getLong(0),
            thread = row.getLong(1),
            number = row.getString(2).orEmpty(),
            time = row.getLong(3),
            mine = type != Sms.MESSAGE_TYPE_INBOX,
            state = when (type) {
                Sms.MESSAGE_TYPE_OUTBOX, Sms.MESSAGE_TYPE_QUEUED -> TextMessage.State.STATE_SENDING
                Sms.MESSAGE_TYPE_FAILED -> TextMessage.State.STATE_FAILED
                else -> TextMessage.State.STATE_UNSPECIFIED
            },
            isUnread = type == Sms.MESSAGE_TYPE_INBOX && row.getInt(5) == 0,
        )
    }

    override fun contents(ids: List<Long>): Map<Long, String>? {
        if (ids.isEmpty()) return emptyMap()
        return query(Sms.CONTENT_URI, arrayOf(Sms._ID, Sms.BODY), "${Sms._ID} IN (${ids.joinToString(",")})") {
            it.getLong(0) to it.getString(1).orEmpty()
        }?.toMap()
    }

    override fun search(query: String): Set<Long>? {
        val pattern = "%" + query.replace(Regex("[\\\\%_]")) { "\\" + it.value } + "%"
        return query(Sms.CONTENT_URI, arrayOf(Sms._ID), "${Sms.BODY} LIKE ? ESCAPE '\\'", arrayOf(pattern)) { it.getLong(0) }?.toSet()
    }

    override fun contacts(): List<PhoneContact>? {
        if (!sharesContacts()) return null
        return query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.TYPE, Phone.LABEL)) { row ->
            phoneContact {
                name = row.getString(0).orEmpty()
                number = row.getString(1).orEmpty()
                Phone.getTypeLabel(context.resources, row.getInt(2), row.getString(3))?.let { type = it.toString() }
            }
        }
    }

    override fun thread(number: String): Long? = try {
        Telephony.Threads.getOrCreateThreadId(context, number)
    } catch (_: RuntimeException) {
        null // The Mac finds the conversation in its list.
    }

    override fun changes(): Flow<Unit> = callbackFlow {
        // Without a handler, it is called on a thread of the system.
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        try {
            for (list in listOf(Sms.CONTENT_URI, Telephony.MmsSms.CONTENT_URI)) {
                context.contentResolver.registerContentObserver(list, true, observer)
            }
        } catch (_: SecurityException) {
            // The user took the access back just now, which ends the app.
        }
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }.conflate()

    /** `null` if it can't be read, such as without access. */
    private fun <T> query(
        from: Uri, columns: Array<String>, selection: String? = null, arguments: Array<String>? = null, read: (Cursor) -> T,
    ): List<T>? = try {
        context.contentResolver.query(from, columns, selection, arguments, null)?.use { rows ->
            buildList(rows.count) { while (rows.moveToNext()) add(read(rows)) }
        }
    } catch (_: RuntimeException) {
        null
    }

    companion object {
        private val PERMISSIONS_FOR_TEXTS = listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)

        /** What to ask this phone's user for. */
        val PERMISSIONS = (PERMISSIONS_FOR_TEXTS + Manifest.permission.READ_CONTACTS).toTypedArray()
    }
}

/** Kept in the app's preferences. */
class SavedReadMarks(context: Context) : ReadMarks {
    private val preferences = context.getSharedPreferences("read-texts", Context.MODE_PRIVATE)

    override fun get(thread: Long): String? = preferences.getString(thread.toString(), null)

    override fun set(thread: Long, position: String) = preferences.edit { putString(thread.toString(), position) }
}
