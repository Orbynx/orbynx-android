package com.orbynx.orbynx_android.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.orbynx.orbynx_android.devices.TrustedMac
import com.orbynx.orbynx_android.pairing.PairingState
import com.orbynx.orbynx_android.security.SecurityError
import com.orbynx.orbynx_android.shared.ThemePalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Route { DEVICES, SCAN, THEMES }

sealed interface PhoneIdentity {
    data object Loading : PhoneIdentity
    data class Ready(val fingerprint: String) : PhoneIdentity
    data class Unavailable(val message: String) : PhoneIdentity
}

/** Connects the screens to the services. Screens never touch sockets, keys or the database. */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OrbynxApplication

    private val _route = MutableStateFlow(Route.DEVICES)
    val route: StateFlow<Route> = _route.asStateFlow()

    private val _identity = MutableStateFlow<PhoneIdentity>(PhoneIdentity.Loading)
    val identity: StateFlow<PhoneIdentity> = _identity.asStateFlow()

    /** `null` until the database has answered. */
    val devices: StateFlow<List<TrustedMac>?> =
        app.devices.devices.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val palette: StateFlow<ThemePalette> = app.themes.palette
    val pairing: StateFlow<PairingState> = app.pairing.state

    /**
     * Linked Macs see this phone while someone collects this. It goes on for a
     * moment afterwards, so turning the phone doesn't make it disappear.
     */
    val announcing: Flow<Unit> = flow<Unit> {
        try {
            app.announcer.run()
        } catch (_: SecurityError) {
            // The home screen already says that the identity can't be read.
        }
    }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000))

    private var pairingJob: Job? = null

    init {
        viewModelScope.launch {
            _identity.value = try {
                PhoneIdentity.Ready(withContext(Dispatchers.IO) { app.identity.loadOrCreate().fingerprint })
            } catch (e: SecurityError) {
                PhoneIdentity.Unavailable(e.message.orEmpty())
            }
        }
    }

    fun selectTheme(palette: ThemePalette) = app.themes.select(palette)

    fun openThemes() {
        _route.value = Route.THEMES
    }

    /** Starts over with a new scan, ending any connection. */
    fun openScanner() {
        endPairing()
        _route.value = Route.SCAN
    }

    fun openDevices() {
        endPairing()
        _route.value = Route.DEVICES
    }

    /** The camera reports the same code many times: only the first one counts. */
    fun onScanned(text: String) {
        if (app.pairing.state.value != PairingState.Idle || pairingJob?.isActive == true) return
        pairingJob = viewModelScope.launch { app.pairing.connect(text) }
    }

    /** The user compared the digits with the ones on the Mac. */
    fun decide(codesMatch: Boolean) = app.pairing.decide(codesMatch)

    fun remove(mac: TrustedMac) {
        viewModelScope.launch { app.devices.revoke(mac.id) }
    }

    private fun endPairing() {
        pairingJob?.cancel()
        app.pairing.reset()
    }

    override fun onCleared() = endPairing()
}
