package com.orbynx.orbynx_android.app

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.files.mac.IncomingFiles
import com.orbynx.orbynx_android.files.mac.MacBrowser
import com.orbynx.orbynx_android.files.mac.MacDownload
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.orbynx_android.pairing.PairingState
import com.orbynx.orbynx_android.security.SecurityError
import com.orbynx.orbynx_android.settings.PaymentPause
import com.orbynx.orbynx_android.settings.PhoneAccess
import com.orbynx.orbynx_android.settings.SharedFeature
import com.orbynx.orbynx_android.shared.ThemePalette
import com.orbynx.protocol.ComputerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Route {
    data object Devices : Route

    /** The dashboard of the linked Mac with this id. */
    data class Mac(val id: String) : Route
    /** The folders that this Mac shares. */
    data class MacFiles(val id: String) : Route
    data object Downloads : Route
    data object Settings : Route
    data object Themes : Route
    data object Scan : Route
}

sealed interface PhoneIdentity {
    data object Loading : PhoneIdentity
    data class Ready(val fingerprint: String) : PhoneIdentity
    data class Unavailable(val message: String) : PhoneIdentity
}

/** Connects the screens to the services. Screens never touch sockets, keys or the database. */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OrbynxApplication

    private val _routes = MutableStateFlow<List<Route>>(listOf(Route.Devices))
    /** The open page is the last one. Back leads to the one before. */
    val routes: StateFlow<List<Route>> = _routes.asStateFlow()

    private val _identity = MutableStateFlow<PhoneIdentity>(PhoneIdentity.Loading)
    val identity: StateFlow<PhoneIdentity> = _identity.asStateFlow()

    /** `null` until the database has answered. */
    val devices: StateFlow<List<TrustedMac>?> =
        app.devices.devices.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** The ids of the Macs with an open session. */
    val connected: StateFlow<Set<String>> =
        app.sessions.connected.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    /** What the Macs said last about themselves, by id. */
    val computers: StateFlow<Map<String, ComputerState>> = app.sessions.computers
    /** The ids of the Macs that can be asked for files now. */
    val answering: StateFlow<Set<String>> =
        app.sessions.answering.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    val downloads: StateFlow<List<MacDownload>> = app.downloads.all
    /** Files that Macs send to this phone. */
    val incoming: StateFlow<List<IncomingFiles>> = app.offers.all
    /** Whether this phone asks before it takes them. */
    val asksBeforeFiles: StateFlow<Boolean> = app.offers.asksFirst

    private val checkedAccess = MutableStateFlow(PhoneAccess())
    /** What this phone's user allowed. The system tells only about changes of control and the clipboard. */
    val access: StateFlow<PhoneAccess> =
        combine(checkedAccess, app.control.isAllowed, app.clipboard.isAllowed) { checked, control, clipboard ->
            checked.copy(control = control, clipboard = clipboard)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PhoneAccess(app.control.isAllowedNow, app.clipboard.isAllowedNow))

    /** Orbynx was opened. If it missed something that was copied, this finds it. */
    fun lookAtClipboard() = app.clipboard.look()

    /** Whether this phone's user wants it to stay unlocked while it charges. */
    val staysUnlocked: StateFlow<Boolean> = app.stayUnlocked.isOn

    fun stayUnlocked(on: Boolean) = app.stayUnlocked.turn(on)

    /** Whether the accessibility switches can be turned off before paying, or were. */
    val paymentPause: StateFlow<PaymentPause.State> =
        app.paymentPause.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PaymentPause.State.Off)
    /** What was turned off for that. */
    val paused: StateFlow<Set<SharedFeature>> = app.paymentPause.paused

    fun pauseForPayments() = app.paymentPause.pause()
    fun leavePaused() = app.paymentPause.forget()

    /** Whether this phone's user wants the panel at the edge of the screen. */
    val wantsPanel: StateFlow<Boolean> = app.panelChoice.isOn

    fun turnPanel(on: Boolean) = app.panelChoice.turn(on)

    private val _phoneName = MutableStateFlow("")
    /** What Macs call this phone. */
    val phoneName: StateFlow<String> = _phoneName.asStateFlow()

    val palette: StateFlow<ThemePalette> = app.themes.palette
    val pairing: StateFlow<PairingState> = app.pairing.state

    /** Whether any Mac is linked. Then the background services should run. */
    val isLinked: Flow<Boolean> = app.devices.devices.map { it.isNotEmpty() }.distinctUntilChanged()

    private var pairingJob: Job? = null

    /** One for each Mac, so that its files open where the user left them. Names stay in memory only. */
    private val browsers = HashMap<String, MacBrowser>()

    init {
        viewModelScope.launch {
            _phoneName.value = withContext(Dispatchers.IO) { app.thisPhone.describe().name }
            _identity.value = try {
                PhoneIdentity.Ready(withContext(Dispatchers.IO) { app.identity.loadOrCreate().fingerprint })
            } catch (e: SecurityError) {
                PhoneIdentity.Unavailable(e.message.orEmpty())
            }
        }
    }

    /** The system doesn't tell when the user changes it. */
    fun checkAccess() {
        checkedAccess.value = PhoneAccess(
            screenTime = app.screenTime.isAllowed(),
            files = app.files.isAllowed(),
            notifications = PhoneNotificationListener.isAllowed(app),
            texts = app.texts.checkAccess(),
            contacts = app.storedTexts.sharesContacts(),
            calls = app.calls.checkAccess(),
            callAudio = app.systemCalls.canManageCalls(),
            ownNotifications = app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            overlay = app.panelChoice.isAllowed(),
            runsWithScreenOff = app.runsWithScreenOff(),
        )
    }

    fun selectTheme(palette: ThemePalette) = app.themes.select(palette)

    // Pages

    /** Twice the same one is a double tap. */
    fun open(route: Route) = _routes.update { if (it.last() == route) it else it + route }

    fun goBack() {
        if (routes.value.last() == Route.Scan) endPairing()
        _routes.update { if (it.size > 1) it.dropLast(1) else it }
    }

    /** Starts over with a new scan, ending any connection. */
    fun openScanner() {
        endPairing()
        open(Route.Scan)
    }

    /** The first page. */
    fun openDevices() {
        endPairing()
        _routes.value = listOf(Route.Devices)
    }

    /** Whether a dashboard is on the screen. Then the Mac also sends what changes all the time. */
    fun watch(isWatched: Boolean) {
        app.isMacWatched.value = isWatched
    }

    // Linking

    /** The camera reports the same code many times: only the first one counts. */
    fun onScanned(text: String) {
        if (app.pairing.state.value != PairingState.Idle || pairingJob?.isActive == true) return
        pairingJob = viewModelScope.launch { app.pairing.connect(text) }
    }

    /** The user compared the digits with the ones on the Mac. */
    fun decide(codesMatch: Boolean) = app.pairing.decide(codesMatch)

    fun remove(mac: TrustedMac) {
        browsers.remove(mac.id)
        app.downloads.forget(mac.id)
        app.offers.forget(mac.id)
        app.tray.forget(mac.id)
        viewModelScope.launch { app.sessions.unlink(mac.id) }
    }

    private fun endPairing() {
        pairingJob?.cancel()
        app.pairing.reset()
    }

    // Files of a Mac

    fun browser(macId: String): MacBrowser = browsers.getOrPut(macId) {
        MacBrowser(viewModelScope) { path, page -> app.sessions.files(macId, path, page) }
    }

    /** Downloads what the user picked. */
    fun downloadSelected(macId: String) {
        val browser = browser(macId)
        val folder = browser.folder.value
        app.downloads.start(macId, folder.address, folder.selected)
        browser.clearSelection()
    }

    fun pause(download: MacDownload) = app.downloads.pause(download.id)
    fun resume(download: MacDownload) = app.downloads.resume(download.id)
    fun remove(download: MacDownload) = app.downloads.remove(download.id)
    fun removeFinishedDownloads() {
        app.downloads.removeFinished()
        app.offers.removeFinished()
    }

    fun accept(files: IncomingFiles) = app.offers.accept(files.id)
    /** Declines or stops it if it isn't over. */
    fun remove(files: IncomingFiles) = app.offers.remove(files.id)
    fun askBeforeFiles(on: Boolean) = app.offers.askFirst(on)

    override fun onCleared() {
        endPairing()
        watch(false)
    }
}
