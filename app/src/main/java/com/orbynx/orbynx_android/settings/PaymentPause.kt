package com.orbynx.orbynx_android.settings

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update

/**
 * Turns off Orbynx's switches in the accessibility settings before the user
 * pays. Many payment apps refuse to work while an app that didn't come from a
 * store has one of them, because that is also how fraud works.
 *
 * - It really turns them off. It never hides Orbynx from another app.
 * - Android lets only the phone's user turn them on again. So this remembers
 *   which ones were on, to remind them, until each is on again or they decide
 *   to leave it off.
 */
class PaymentPause(private val saved: Saved, private val switches: Map<SharedFeature, Switch>) {
    /** Where it is kept what was turned off. */
    interface Saved {
        var paused: Set<SharedFeature>
    }

    class Switch(
        val isOn: Flow<Boolean>,
        /** Returns whether it was on. */
        val turnOff: () -> Boolean,
    )

    enum class State {
        /** None is on, and none was paused. */
        Off,
        /** At least one is on. */
        CanPause,
        Paused,
    }

    private val _paused = MutableStateFlow(saved.paused)
    /** What was turned off here, and isn't on again. */
    val paused: StateFlow<Set<SharedFeature>> = _paused.asStateFlow()

    val state: Flow<State> = combine(combine(switches.values.map { it.isOn }) { it.any { isOn -> isOn } }, paused) { isAnyOn, paused ->
        when {
            isAnyOn -> State.CanPause
            paused.isNotEmpty() -> State.Paused
            else -> State.Off
        }
    }.distinctUntilChanged()

    fun pause() {
        val turnedOff = switches.filterValues { it.turnOff() }.keys
        change { it + turnedOff }
    }

    /** The phone's user turned it on in the system settings. */
    fun turnedOn(feature: SharedFeature) = change { it - feature }

    /** The phone's user wants to leave them off. */
    fun forget() = change { emptySet() }

    private fun change(edit: (Set<SharedFeature>) -> Set<SharedFeature>) {
        _paused.update(edit)
        saved.paused = _paused.value
    }
}

/** Kept in the app's preferences. */
class SavedPaymentPause(context: Context) : PaymentPause.Saved {
    private val preferences = context.getSharedPreferences("payment-pause", Context.MODE_PRIVATE)

    override var paused: Set<SharedFeature>
        get() = preferences.getStringSet("paused", null).orEmpty().mapNotNullTo(HashSet()) { name -> SharedFeature.entries.find { it.name == name } }
        set(value) = preferences.edit { putStringSet("paused", value.mapTo(HashSet()) { it.name }) }
}
