package com.orbynx.orbynx_android.calls

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.CallLog.Calls
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.orbynx.protocol.CallAction
import com.orbynx.protocol.CallRecord
import com.orbynx.protocol.CallResult.Failure
import com.orbynx.protocol.PhoneContact
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Android's history of calls. Orbynx never changes it. */
class SystemCallLog(
    private val context: Context,
    /** Every number of every contact. `null` if they can't be read. */
    private val readContacts: () -> List<PhoneContact>?,
) : CallStore {
    override fun isAllowed() = PERMISSIONS_FOR_CALLS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun contacts() = readContacts()

    override fun calls(): List<StoredCall>? = try {
        val columns = arrayOf(Calls._ID, Calls.NUMBER, Calls.NUMBER_PRESENTATION, Calls.CACHED_NAME, Calls.TYPE, Calls.DATE, Calls.DURATION)
        context.contentResolver.query(Calls.CONTENT_URI, columns, null, null, null)?.use { row ->
            buildList(row.count) {
                while (row.moveToNext()) add(
                    StoredCall(
                        id = row.getLong(0),
                        number = row.getString(1)?.takeIf { row.getInt(2) == Calls.PRESENTATION_ALLOWED },
                        name = row.getString(3),
                        kind = when (row.getInt(4)) {
                            Calls.OUTGOING_TYPE -> CallRecord.Kind.KIND_OUTGOING
                            Calls.MISSED_TYPE -> CallRecord.Kind.KIND_MISSED
                            Calls.REJECTED_TYPE -> CallRecord.Kind.KIND_DECLINED
                            Calls.BLOCKED_TYPE -> CallRecord.Kind.KIND_BLOCKED
                            Calls.VOICEMAIL_TYPE -> CallRecord.Kind.KIND_VOICEMAIL
                            else -> CallRecord.Kind.KIND_INCOMING
                        },
                        time = row.getLong(5),
                        seconds = row.getLong(6),
                    ),
                )
            }
        }
    } catch (_: RuntimeException) {
        null
    }

    override fun changes(): Flow<Unit> = callbackFlow {
        // Without a handler, it is called on a thread of the system.
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        for (list in listOf(Calls.CONTENT_URI, ContactsContract.Contacts.CONTENT_URI)) {
            try {
                context.contentResolver.registerContentObserver(list, true, observer)
            } catch (_: SecurityException) {
                // Without the contacts, there are only numbers.
            }
        }
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }.conflate()

    companion object {
        private val PERMISSIONS_FOR_CALLS = listOf(
            Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.CALL_PHONE,
        )

        /** What to ask this phone's user for. */
        val PERMISSIONS = (PERMISSIONS_FOR_CALLS + Manifest.permission.READ_CONTACTS).toTypedArray()
    }
}

/**
 * Sees and handles calls with normal permissions: answer, decline, end and call.
 * Everything else, such as muting, is only for the app for calls and for
 * [PhoneCallService].
 */
@SuppressLint("MissingPermission") // [PhoneCalls] checks them, and handles a SecurityException.
class SystemCalls(private val context: Context) : CallController {
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private val tracker = CallTracker(SystemClock::elapsedRealtime)

    /** Collect it only once at a time. */
    override val live: Flow<LiveCalls> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val number = @Suppress("DEPRECATION") intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.ifEmpty { null }
                // Android sends each change twice, once without the number.
                val hasNumber = @Suppress("DEPRECATION") intent.hasExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
                    TelephonyManager.EXTRA_STATE_RINGING -> if (hasNumber) tracker.rings(number)
                    TelephonyManager.EXTRA_STATE_OFFHOOK -> if (hasNumber) tracker.isInUse(number)
                    TelephonyManager.EXTRA_STATE_IDLE -> tracker.isIdle()
                }
                trySend(LiveCalls(tracker.calls))
            }
        }
        // Only the system can send it, but not from the process that "not exported" would allow.
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        try {
            // A call that is older than this. Nothing says who it is.
            if (telecom.isInManagedCall) {
                if (tracker.calls.isEmpty()) tracker.isInUse(null)
            } else {
                tracker.isIdle()
            }
        } catch (_: SecurityException) {
            tracker.isIdle()
        }
        trySend(LiveCalls(tracker.calls))
        awaitClose { context.unregisterReceiver(receiver) }
    }.conflate()

    @Suppress("DEPRECATION") // What replaces it is only for apps that may use [PhoneCallService].
    override suspend fun control(call: String, action: CallAction): Failure? {
        val current = tracker.calls.find { it.id == call } ?: return Failure.FAILURE_GONE
        if (action !in current.actions) return Failure.FAILURE_FAILED
        when (action) {
            CallAction.CALL_ACTION_ANSWER -> {
                tracker.answering()
                telecom.acceptRingingCall()
            }
            CallAction.CALL_ACTION_DECLINE, CallAction.CALL_ACTION_END -> if (!telecom.endCall()) return Failure.FAILURE_FAILED
            else -> return Failure.FAILURE_FAILED
        }
        return null
    }

    override suspend fun mute(isMuted: Boolean) = Failure.FAILURE_NO_ACCESS
    override suspend fun use(device: String) = Failure.FAILURE_NO_ACCESS

    /** Calls a number. Android shows the call on this phone, and asks there which SIM card to use if it has to. */
    fun place(number: String) = telecom.placeCall(Uri.fromParts("tel", number, null), Bundle())

    /** Whether the system hands over calls to [PhoneCallService]. */
    fun canManageCalls(): Boolean = try {
        telecom.hasManageOngoingCallsPermission()
    } catch (_: RuntimeException) {
        false
    }
}
