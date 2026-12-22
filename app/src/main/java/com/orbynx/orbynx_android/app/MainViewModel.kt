package com.orbynx.orbynx_android.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.orbynx.orbynx_android.communication.ConnectionState
import com.orbynx.orbynx_android.communication.TestMessage
import com.orbynx.orbynx_android.devices.LinkedMac
import com.orbynx.orbynx_android.pairing.PairingService
import com.orbynx.orbynx_android.pairing.PairingState
import com.orbynx.orbynx_android.security.SecurityError
import com.orbynx.orbynx_android.shared.NetworkError
import com.orbynx.orbynx_android.shared.ThemePalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Route { DEVICES, SCAN, CONNECTION_TEST, THEMES }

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

    private val _messages = MutableStateFlow<List<TestMessage>>(emptyList())
    val messages: StateFlow<List<TestMessage>> = _messages.asStateFlow()

    /** `null` until the database has answered. */
    val devices: StateFlow<List<LinkedMac>?> =
        app.devices.devices.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val palette: StateFlow<ThemePalette> = app.themes.palette
    val pairing: StateFlow<PairingState> = app.pairing.state
    val connection: StateFlow<ConnectionState> = app.communication.state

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
        pairingJob = viewModelScope.launch {
            app.pairing.connect(text)
            val state = app.pairing.state.value
            if (state is PairingState.Connected) {
                _messages.value = listOf(
                    TestMessage(0, PairingService.TEST_MESSAGE, TestMessage.Result.Echoed(state.roundTripMillis)),
                )
                _route.value = Route.CONNECTION_TEST
            }
        }
    }

    fun send(text: String) {
        val message = TestMessage(_messages.value.size, text, TestMessage.Result.Waiting)
        _messages.update { it + message }
        viewModelScope.launch {
            val started = System.nanoTime()
            val result = try {
                val reply = app.communication.exchange(text.toByteArray())
                val millis = (System.nanoTime() - started) / 1_000_000
                if (reply.contentEquals(text.toByteArray())) TestMessage.Result.Echoed(millis)
                else TestMessage.Result.Failed("The reply was different")
            } catch (e: NetworkError) {
                TestMessage.Result.Failed(e.message.orEmpty())
            }
            _messages.update { list -> list.map { if (it === message) it.copy(result = result) else it } }
        }
    }

    fun remove(mac: LinkedMac) {
        viewModelScope.launch { app.devices.remove(mac.id) }
    }

    private fun endPairing() {
        pairingJob?.cancel()
        app.pairing.cancel()
        _messages.value = emptyList()
    }

    override fun onCleared() = endPairing()
}
