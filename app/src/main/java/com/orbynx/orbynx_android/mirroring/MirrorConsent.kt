package com.orbynx.orbynx_android.mirroring

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.protocol.MirrorEnded.Reason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Asks the phone's user whether a Mac may see the screen. Android shows the
 * question itself, and wants it anew for each recording.
 *
 * Only an app on screen may open it. So otherwise, a notification does when the
 * user taps it.
 */
class MirrorConsent(
    private val context: Context,
    /** Whether a Mac that sees the screen can also use it. */
    private val canControl: () -> Boolean,
) {
    @Volatile private var answer: CompletableDeferred<ActivityResult>? = null

    /** Whether a Mac still waits. */
    val isWaiting: Boolean get() = answer != null

    /**
     * Waits for the user.
     *
     * @return what [MediaProjectionManager.getMediaProjection] needs. It works once.
     * @throws ScreenUnavailable if there is no yes.
     */
    suspend fun ask(mac: String): ActivityResult {
        val isOnScreen = isOnScreen()
        val notifications = context.getSystemService(NotificationManager::class.java)
        // High: it must be seen now, because someone waits at the Mac.
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Screen mirroring requests", NotificationManager.IMPORTANCE_HIGH),
        )
        if (!isOnScreen && !canNotify(notifications)) throw ScreenUnavailable(Reason.REASON_CANNOT_ASK)
        val answer = CompletableDeferred<ActivityResult>()
        this.answer = answer
        try {
            if (isOnScreen) context.startActivity(question()) else notifications.notify(NOTIFICATION_ID, notification(mac))
            val result = withTimeoutOrNull(PATIENCE_MILLIS) { answer.await() } ?: throw ScreenUnavailable(Reason.REASON_NO_ANSWER)
            if (result.resultCode != Activity.RESULT_OK || result.data == null) throw ScreenUnavailable(Reason.REASON_DECLINED)
            return result
        } finally {
            this.answer = null
            notifications.cancel(NOTIFICATION_ID)
        }
    }

    /** Does nothing if no Mac waits any more. */
    fun answered(result: ActivityResult) {
        answer?.complete(result)
    }

    /** A foreground service alone doesn't count: Android would ignore the question. */
    private fun isOnScreen(): Boolean {
        val process = RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        return process.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun canNotify(notifications: NotificationManager) = notifications.areNotificationsEnabled() &&
        notifications.getNotificationChannel(CHANNEL_ID).importance != NotificationManager.IMPORTANCE_NONE

    private fun question() = Intent(context, MirrorConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun notification(mac: String): Notification =
        Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Show this screen on $mac?")
            .setContentText(
                if (canControl()) "Tap to choose. It can then control this phone too." else "Tap to choose. Nothing is shown until you allow it.",
            )
            .setContentIntent(PendingIntent.getActivity(context, 0, question(), PendingIntent.FLAG_IMMUTABLE))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setTimeoutAfter(PATIENCE_MILLIS)
            .build()

    private companion object {
        const val CHANNEL_ID = "mirroring"
        const val NOTIFICATION_ID = 2
        const val PATIENCE_MILLIS = 60_000L
    }
}

/** Has nothing to see: it only opens Android's question and passes the answer on. */
class MirrorConsentActivity : ComponentActivity() {
    private val consent get() = (application as OrbynxApplication).mirrorConsent

    private val question = registerForActivityResult(StartActivityForResult()) {
        consent.answered(it)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Turned while the question is open. The answer still comes.
        if (savedInstanceState != null) return
        if (!consent.isWaiting) return finish()
        val projections = getSystemService(MediaProjectionManager::class.java)
        question.launch(
            // Without the choice of a single app: the Mac shows the phone.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                projections.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                projections.createScreenCaptureIntent()
            },
        )
    }
}
