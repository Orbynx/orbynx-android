package com.orbynx.orbynx_android.messages

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.orbynx.protocol.SendTextResult.Failure
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** Sends SMS. Android itself adds them to the list of texts. */
class TextSender(private val context: Context) {
    /**
     * Returns once the mobile network has taken every part of the text, or why
     * it did not. Cancelling it doesn't take the text back.
     */
    suspend fun send(number: String, text: String): Failure? {
        val action = "${context.packageName}.TEXT_SENT.${UUID.randomUUID()}"
        val results = Channel<Int>(Channel.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                results.trySend(resultCode)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        return try {
            val manager = manager()
            val parts = manager.divideMessage(text)
            val sent = parts.indices.map {
                PendingIntent.getBroadcast(
                    context, it, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            manager.sendMultipartTextMessage(number, null, ArrayList(parts), ArrayList(sent), null)
            val codes = withTimeoutOrNull(TIMEOUT_MILLIS) { List(parts.size) { results.receive() } } ?: return Failure.FAILURE_UNCONFIRMED
            codes.firstOrNull { it != Activity.RESULT_OK }?.let(::failure)
        } catch (_: SecurityException) {
            Failure.FAILURE_NO_ACCESS
        } catch (_: IllegalArgumentException) {
            Failure.FAILURE_FAILED
        } catch (_: UnsupportedOperationException) {
            Failure.FAILURE_FAILED // A device without a mobile network, such as a tablet.
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    /**
     * For the SIM card that this phone's user chose for texts. If the phone
     * asks each time, nobody is there to answer, so it is the one for calls,
     * then the one for data.
     */
    private fun manager(): SmsManager {
        val manager = context.getSystemService(SmsManager::class.java)
        val card = listOf(
            SubscriptionManager.getDefaultSmsSubscriptionId(), SubscriptionManager.getDefaultVoiceSubscriptionId(),
            SubscriptionManager.getDefaultDataSubscriptionId(),
        ).firstOrNull(SubscriptionManager::isValidSubscriptionId)
        return if (card == null) manager else manager.createForSubscriptionId(card)
    }

    private fun failure(code: Int): Failure = when (code) {
        SmsManager.RESULT_ERROR_NO_SERVICE, SmsManager.RESULT_ERROR_RADIO_OFF, SmsManager.RESULT_RADIO_NOT_AVAILABLE -> Failure.FAILURE_NO_SERVICE
        else -> Failure.FAILURE_FAILED
    }

    private companion object {
        /** Shorter than the Mac waits, so that it gets an answer. */
        const val TIMEOUT_MILLIS = 40_000L
    }
}
