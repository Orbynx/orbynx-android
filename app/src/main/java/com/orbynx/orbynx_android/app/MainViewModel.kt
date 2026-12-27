package com.orbynx.orbynx_android.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Route {
    data object Devices : Route

    /** The page of the linked Mac with this id. */
    data class Mac(val id: String) : Route
    data object Scan : Route
    data object Themes : Route
}

sealed interface PhoneIdentity {
    data object Loading : PhoneIdentity
    data class Ready(val fingerprint: String) : PhoneIdentity
    data class Unavailable(val message: String) : PhoneIdentity
}

/** Connects the screens to the services. Screens never touch sockets, keys or the database. */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OrbynxApplication

    private val _route = MutableStateFlow<Route>(Route.Devices)
    val route: StateFlow<Route> = _route.asStateFlow()

    private val _identity = MutableStateFlow<PhoneIdentity>(PhoneIdentity.Loading)
    val identity: StateFlow<PhoneIdentity> = _identity.asStateFlow()

    /** `null` until the database has answered. */
    val devices: StateFlow<List<TrustedMac>?> =
        app.devices.devices.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** The ids of the Macs with an open session. */
    val connected: StateFlow<Set<String>> =
        app.sessions.connected.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _sharesScreenTime = MutableStateFlow(false)
    /** Whether this phone's user allowed Orbynx to read the screen time. */
    val sharesScreenTime: StateFlow<Boolean> = _sharesScreenTime.asStateFlow()

    private val _sharesFiles = MutableStateFlow(false)
    /** Whether this phone's user allowed Orbynx to read the files. */
    val sharesFiles: StateFlow<Boolean> = _sharesFiles.asStateFlow()

    private val _sharesNotifications = MutableStateFlow(false)
    /** Whether this phone's user allowed Orbynx to read the notifications. */
    val sharesNotifications: StateFlow<Boolean> = _sharesNotifications.asStateFlow()

    private val _sharesTexts = MutableStateFlow(false)
    /** Whether this phone's user allowed Orbynx to read and send texts. */
    val sharesTexts: StateFlow<Boolean> = _sharesTexts.asStateFlow()

    private val _sharesContacts = MutableStateFlow(false)
    /** Whether this phone's user allowed Orbynx to read the contacts. */
    val sharesContacts: StateFlow<Boolean> = _sharesContacts.asStateFlow()

    private val _sharesCalls = MutableStateFlow(false)
    /** Whether this phone's user allowed Orbynx to list, make and handle calls. */
    val sharesCalls: StateFlow<Boolean> = _sharesCalls.asStateFlow()

    private val _managesCallAudio = MutableStateFlow(false)
    /** Whether the system lets Orbynx mute calls and choose their microphone. */
    val managesCallAudio: StateFlow<Boolean> = _managesCallAudio.asStateFlow()

    /** Whether this phone's user allowed Macs to control it. The system tells about a change. */
    val allowsControl: StateFlow<Boolean> =
        app.control.isAllowed.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), app.control.isAllowedNow)

    /** Whether this phone's user allowed to share what is copied. The system tells about a change. */
    val sharesClipboard: StateFlow<Boolean> =
        app.clipboard.isAllowed.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), app.clipboard.isAllowedNow)

    /** Orbynx was opened. If it missed something that was copied, this finds it. */
    fun lookAtClipboard() = app.clipboard.look()

    /** Whether this phone's user wants it to stay unlocked while it charges. */
    val staysUnlocked: StateFlow<Boolean> = app.stayUnlocked.isOn

    fun stayUnlocked(on: Boolean) = app.stayUnlocked.turn(on)

    private val _runsWithScreenOff = MutableStateFlow(false)
    /** Whether this phone's user exempted Orbynx from the battery optimization. */
    val runsWithScreenOff: StateFlow<Boolean> = _runsWithScreenOff.asStateFlow()
    val palette: StateFlow<ThemePalette> = app.themes.palette
    val pairing: StateFlow<PairingState> = app.pairing.state

    /** Whether any Mac is linked. Then the background services should run. */
    val isLinked: Flow<Boolean> = app.devices.devices.map { it.isNotEmpty() }.distinctUntilChanged()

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

    /** The system doesn't tell when the user changes it. */
    fun checkAccess() {
        _sharesScreenTime.value = app.screenTime.isAllowed()
        _sharesFiles.value = app.files.isAllowed()
        _sharesNotifications.value = PhoneNotificationListener.isAllowed(app)
        _sharesTexts.value = app.texts.checkAccess()
        _sharesContacts.value = app.storedTexts.sharesContacts()
        _sharesCalls.value = app.calls.checkAccess()
        _managesCallAudio.value = app.systemCalls.canManageCalls()
        _runsWithScreenOff.value = app.runsWithScreenOff()
    }

    fun selectTheme(palette: ThemePalette) = app.themes.select(palette)

    fun openThemes() {
        _route.value = Route.Themes
    }

    fun openMac(mac: TrustedMac) {
        _route.value = Route.Mac(mac.id)
    }

    /** Starts over with a new scan, ending any connection. */
    fun openScanner() {
        endPairing()
        _route.value = Route.Scan
    }

    fun openDevices() {
        endPairing()
        _route.value = Route.Devices
    }

    /** The camera reports the same code many times: only the first one counts. */
    fun onScanned(text: String) {
        if (app.pairing.state.value != PairingState.Idle || pairingJob?.isActive == true) return
        pairingJob = viewModelScope.launch { app.pairing.connect(text) }
    }

    /** The user compared the digits with the ones on the Mac. */
    fun decide(codesMatch: Boolean) = app.pairing.decide(codesMatch)

    fun remove(mac: TrustedMac) {
        viewModelScope.launch { app.sessions.unlink(mac.id) }
    }

    private fun endPairing() {
        pairingJob?.cancel()
        app.pairing.reset()
    }

    override fun onCleared() = endPairing()
}
