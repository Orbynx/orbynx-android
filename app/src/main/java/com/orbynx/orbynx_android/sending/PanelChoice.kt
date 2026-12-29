package com.orbynx.orbynx_android.sending

import android.app.AppOpsManager
import android.content.Context
import android.provider.Settings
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
import kotlinx.coroutines.flow.transformLatest

/**
 * Where the handle of the panel is.
 *
 * @param height of its middle on the screen: 0 is the top and 1 the bottom.
 */
data class PanelPlace(val isRight: Boolean = true, val height: Float = 0.42f) {
    companion object {
        /** Under a finger at this point. */
        fun at(x: Float, y: Float, width: Int, height: Int) =
            PanelPlace(x >= width / 2f, if (height <= 0) 0.5f else (y / height).coerceIn(0.08f, 0.92f))
    }

    /** The top of something with this [size] that has the same middle, but stays on the screen. */
    fun top(size: Int, screen: Int): Int = (height * screen - size / 2f).toInt().coerceIn(0, maxOf(0, screen - size))
}

/** Whether the user wants the panel, and where. Kept in the app's preferences. */
class PanelChoice(private val context: Context) {
    private val preferences = context.getSharedPreferences("panel", Context.MODE_PRIVATE)

    private val _isOn = MutableStateFlow(preferences.getBoolean(ON, true))
    /** On at first: Android asks the user before it is shown anyway. */
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    /** Whether it should be on the screen now. */
    val isWanted: Flow<Boolean> = combine(isOn, permissions(), Boolean::and).distinctUntilChanged()

    var place: PanelPlace
        get() = PanelPlace(preferences.getBoolean(RIGHT, true), preferences.getFloat(HEIGHT, PanelPlace().height))
        set(value) = preferences.edit {
            putBoolean(RIGHT, value.isRight)
            putFloat(HEIGHT, value.height)
        }

    fun turn(on: Boolean) {
        preferences.edit { putBoolean(ON, on) }
        _isOn.value = on
    }

    /** Whether the user lets Orbynx draw over other apps. */
    fun isAllowed(): Boolean = Settings.canDrawOverlays(context)

    /** [isAllowed], and again after each change. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun permissions(): Flow<Boolean> = callbackFlow {
        val system = context.getSystemService(AppOpsManager::class.java)
        val listener = AppOpsManager.OnOpChangedListener { _, _ -> trySend(Unit) }
        system.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, context.packageName, listener)
        trySend(Unit)
        awaitClose { system.stopWatchingMode(listener) }
    }.conflate().transformLatest {
        emit(isAllowed())
        // Some versions tell about it a moment too early.
        delay(SETTLE_MILLIS)
        emit(isAllowed())
    }

    private companion object {
        const val ON = "on"
        const val RIGHT = "right"
        const val HEIGHT = "height"
        const val SETTLE_MILLIS = 1_000L
    }
}
