package com.orbynx.orbynx_android.control

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.edit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest

/**
 * Whether this phone stays unlocked, so that a Mac can go on using it. Nobody
 * can unlock a phone from a Mac, and Android ends the recording when it locks.
 *
 * - Off until the phone's user turns it on: anyone who can reach the phone can
 *   use it then.
 * - Only while it is plugged in, so a phone that is taken away locks again.
 * - It never unlocks the phone. Once locked, only its user can do that.
 */
class StayUnlocked(
    private val saved: Saved,
    isPluggedIn: Flow<Boolean>,
    /** Whether the screen is on and not locked. */
    isUnlocked: Flow<Boolean>,
) {
    /** Where the choice is kept. */
    interface Saved {
        var isOn: Boolean
    }

    private val _isOn = MutableStateFlow(saved.isOn)
    /** The choice of the phone's user. */
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    fun turn(on: Boolean) {
        saved.isOn = on
        _isOn.value = on
    }

    /** Whether the screen has to be kept on now. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val isActive: Flow<Boolean> = combine(
        isOn,
        // Some chargers are gone for a moment when they change their speed. Without this, the phone would lock at once.
        isPluggedIn.distinctUntilChanged().transformLatest {
            if (!it) delay(UNPLUGGED_MILLIS)
            emit(it)
        },
        isUnlocked,
    ) { isOn, isPluggedIn, isUnlocked -> isOn && isPluggedIn && isUnlocked }.distinctUntilChanged()

    companion object {
        internal const val UNPLUGGED_MILLIS = 3_000L
        internal const val BRIGHT_MILLIS = 30_000L

        /** Whether the screen is dark: from half a minute after each of [touches] until the next one. */
        @OptIn(ExperimentalCoroutinesApi::class)
        fun isDark(touches: Flow<Unit>): Flow<Boolean> = touches.onStart { emit(Unit) }.transformLatest {
            emit(false)
            delay(BRIGHT_MILLIS)
            emit(true)
        }.distinctUntilChanged()
    }
}

/** Kept in the app's preferences. */
class SavedStayUnlocked(context: Context) : StayUnlocked.Saved {
    private val preferences = context.getSharedPreferences("control", Context.MODE_PRIVATE)

    override var isOn: Boolean
        get() = preferences.getBoolean("stay-unlocked", false)
        set(value) = preferences.edit { putBoolean("stay-unlocked", value) }
}

/** Whether the screen is on and not locked: now, and after each change. */
fun Context.isUnlocked(): Flow<Boolean> = callbackFlow {
    fun isUnlockedNow() = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(
                when (intent.action) {
                    Intent.ACTION_USER_PRESENT -> true
                    Intent.ACTION_SCREEN_OFF -> false // It may lock only a little later.
                    else -> isUnlockedNow()
                },
            )
        }
    }
    val changes = IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_SCREEN_OFF)
        addAction(Intent.ACTION_USER_PRESENT)
    }
    registerReceiver(receiver, changes, Context.RECEIVER_NOT_EXPORTED)
    trySend(isUnlockedNow())
    awaitClose { unregisterReceiver(receiver) }
}.conflate().distinctUntilChanged()
