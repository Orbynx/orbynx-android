package com.orbynx.orbynx_android.app

import android.Manifest
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.orbynx.orbynx_android.BuildConfig
import com.orbynx.orbynx_android.background.ForegroundService
import com.orbynx.orbynx_android.calls.SystemCallLog
import com.orbynx.orbynx_android.devices.DevicesScreen
import com.orbynx.orbynx_android.devices.HomeActions
import com.orbynx.orbynx_android.devices.MacScreen
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.orbynx_android.devices.storage.TrustedMac
import com.orbynx.orbynx_android.files.mac.DownloadActions
import com.orbynx.orbynx_android.files.mac.DownloadsScreen
import com.orbynx.orbynx_android.files.mac.FilesActions
import com.orbynx.orbynx_android.files.mac.IncomingFiles
import com.orbynx.orbynx_android.files.mac.MacDownload
import com.orbynx.orbynx_android.files.mac.MacFilesScreen
import com.orbynx.orbynx_android.files.mac.OfferSheet
import com.orbynx.orbynx_android.files.mac.summary
import com.orbynx.orbynx_android.messages.SystemTexts
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.orbynx_android.pairing.ScanScreen
import com.orbynx.orbynx_android.settings.SettingsActions
import com.orbynx.orbynx_android.settings.SettingsScreen
import com.orbynx.orbynx_android.settings.SharedFeature
import com.orbynx.orbynx_android.shared.LocalPalette
import com.orbynx.orbynx_android.shared.ThemePalette
import com.orbynx.orbynx_android.shared.animatedPalette
import com.orbynx.orbynx_android.shared.backdrop
import com.orbynx.orbynx_android.shared.reduceMotion
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val palette = model.palette.value
        setTheme(palette.windowTheme)
        super.onCreate(savedInstanceState)
        val bars = if (palette.isDark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        if (savedInstanceState == null) follow(intent)
        setContent { OrbynxApp(model) }
        lifecycleScope.launch { model.palette.collect(::applyToWindow) }
        // They go on when the app is closed, but only an app on screen may start them.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.lookAtClipboard()
                model.isLinked.collect { if (it) ForegroundService.start(this@MainActivity) }
            }
        }
    }

    /** What Compose doesn't draw: the system's icons, the window, and the launch screen of the next start. */
    private fun applyToWindow(palette: ThemePalette) {
        WindowCompat.getInsetsController(window, window.decorView).run {
            // The scanner has its own, and nobody can pick a theme there.
            if (model.routes.value.last() != Route.Scan) {
                isAppearanceLightStatusBars = !palette.isDark
                isAppearanceLightNavigationBars = !palette.isDark
            }
        }
        window.setBackgroundDrawable(palette.tones.canvas.toArgb().toDrawable())
        // The system keeps it, also after the app was closed.
        splashScreen.setSplashScreenTheme(palette.windowTheme)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        if (intent.action == ACTION_SHOW_DOWNLOADS) model.open(Route.Downloads)
        openDebugCode(intent)
    }

    /**
     * Debug builds only: takes the text of a QR code from adb, for emulators
     * that cannot see one. It is checked exactly like a scanned code.
     */
    private fun openDebugCode(intent: Intent) {
        if (!BuildConfig.DEBUG) return
        val code = intent.getStringExtra("code") ?: return
        model.openScanner()
        model.onScanned(code)
    }

    companion object {
        /** For a notification about files from a Mac. */
        const val ACTION_SHOW_DOWNLOADS = "com.orbynx.orbynx_android.SHOW_DOWNLOADS"
    }
}

/** Orbynx's own page if the phone has one, otherwise the list of apps. */
private fun Context.openUsageAccessSettings() =
    openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS, Settings.ACTION_USAGE_ACCESS_SETTINGS)

/** The same for "All files access". */
private fun Context.openFileAccessSettings() =
    openSettings(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)

/** The same for "Notification access". */
private fun Context.openNotificationAccessSettings() = openSettings(
    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, PhoneNotificationListener.component(this).flattenToString()),
    Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
)

/** Orbynx's own page there has no public address. */
private fun Context.openAccessibilitySettings() = openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Settings.ACTION_SETTINGS)

/** Orbynx's app info. Its battery page has no public address of its own. */
private fun Context.openBatterySettings() =
    openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

/** Orbynx's own notifications, such as the one that says which Mac is connected. */
private fun Context.openOwnNotificationSettings() = openSettings(
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName), Settings.ACTION_SETTINGS,
)

/** Shows a downloaded file in the app that the user has for it. */
private fun Context.openDownload(address: String) = startFor(Intent(Intent.ACTION_VIEW), address)

private fun Context.shareDownload(address: String) = startFor(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, address.toUri()), address)

/** The phone's own list of downloads, for files that arrived together. */
private fun Context.openDownloadsApp() = try {
    startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
} catch (_: ActivityNotFoundException) {
    Toast.makeText(this, "The files are in Download/Orbynx.", Toast.LENGTH_LONG).show()
}

/** The other app may read this one file, and only until the user is done with it. */
private fun Context.startFor(intent: Intent, address: String) {
    val file = address.toUri()
    val type = contentResolver.getType(file) ?: "application/octet-stream"
    // Sending has the file in its extras, and needs it here too for the permission.
    if (intent.action == Intent.ACTION_SEND) intent.setType(type).setClipData(ClipData.newRawUri(null, file)) else intent.setDataAndType(file, type)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        startActivity(if (intent.action == Intent.ACTION_SEND) Intent.createChooser(intent, null) else intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "No app on this phone opens this file. It is in Download/Orbynx.", Toast.LENGTH_LONG).show()
    }
}

/** Orbynx's app info, with its permissions. */
private fun Context.openAppInfo() = openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Settings.ACTION_APPLICATION_SETTINGS)

private fun Context.openSettings(pageOfThisApp: String, listOfApps: String) =
    openSettings(Intent(pageOfThisApp, "package:$packageName".toUri()), listOfApps)

private fun Context.openSettings(pageOfThisApp: Intent, listOfApps: String) = try {
    startActivity(pageOfThisApp)
} catch (_: ActivityNotFoundException) {
    startActivity(Intent(listOfApps))
}

/**
 * For the notification that says whether a Mac is connected. The background
 * services run without it too. The system stops asking after two refusals.
 */
@Composable
private fun AskForNotifications() {
    val context = LocalContext.current
    val request = rememberLauncherForActivityResult(RequestPermission()) { isAllowed ->
        // The system dropped the notification that was posted before.
        if (isAllowed) ForegroundService.start(context)
    }
    // Does nothing if it is allowed already. Saved, so turning the phone doesn't ask again.
    var hasAsked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!hasAsked) request.launch(Manifest.permission.POST_NOTIFICATIONS)
        hasAsked = true
    }
}

/**
 * Asks for permissions, such as those for the texts and contacts. If the system doesn't ask any more, or has
 * nothing left to ask, it opens the app info instead.
 */
@Composable
private fun rememberAccess(permissions: Array<String>, onAnswer: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val request = rememberLauncherForActivityResult(RequestMultiplePermissions()) { answers ->
        val refused = answers.filterValues { !it }.keys
        // It is true after the first refusal, so then the system did ask.
        if (refused.isNotEmpty() && refused.none { activity?.shouldShowRequestPermissionRationale(it) == true }) context.openAppInfo()
        onAnswer()
    }
    return {
        val isAllowed = permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        if (isAllowed) context.openAppInfo() else request.launch(permissions)
    }
}

@Composable
private fun OrbynxApp(model: MainViewModel) {
    val selectedPalette by model.palette.collectAsStateWithLifecycle()
    val palette = animatedPalette(selectedPalette)
    val routes by model.routes.collectAsStateWithLifecycle()
    var showSplash by rememberSaveable { mutableStateOf(true) }

    val tones = palette.tones
    val colors = (if (palette.isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = palette.primary,
        onPrimary = tones.onAccent,
        onSurface = palette.ink,
        onSurfaceVariant = tones.secondaryInk,
        surface = tones.surface,
        background = tones.canvas,
        surfaceContainerHigh = tones.surface,
    )
    // They may have changed in the system settings.
    LifecycleResumeEffect(Unit) {
        model.checkAccess()
        onPauseOrDispose {}
    }
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colors) {
            Box(Modifier.fillMaxSize().backdrop()) {
                BackHandler(enabled = routes.size > 1, model::goBack)
                val still = reduceMotion()
                val pages = rememberSaveableStateHolder()
                var known by remember { mutableStateOf(emptySet<String>()) }
                LaunchedEffect(routes) {
                    val open = routes.mapTo(HashSet()) { it.toString() }
                    // A page that was closed starts at its top again.
                    (known - open).forEach(pages::removeState)
                    known = open
                }
                AnimatedContent(
                    targetState = routes,
                    transitionSpec = {
                        val direction = if (targetState.size < initialState.size) -1 else 1
                        if (still) fadeIn(tween(150)) togetherWith fadeOut(tween(150))
                        else (fadeIn(tween(260)) + slideInHorizontally(tween(340)) { direction * it / 8 }) togetherWith
                            (fadeOut(tween(180)) + slideOutHorizontally(tween(340)) { -direction * it / 8 })
                    },
                    contentKey = { it.last() },
                    label = "route",
                ) { shown ->
                    // A page that is still below keeps its place, such as how far it was scrolled.
                    pages.SaveableStateProvider(shown.last().toString()) { RoutePage(shown.last(), model, selectedPalette) }
                }
                if (!showSplash) OfferQuestion(model)
                AnimatedVisibility(
                    visible = showSplash,
                    enter = EnterTransition.None,
                    exit = fadeOut(tween(450)) + scaleOut(tween(450), targetScale = 1.04f),
                ) { SplashScreen { showSplash = false } }
            }
        }
    }
}

/** Asks about the files that a Mac wants to send, over whatever page is open. */
@Composable
private fun OfferQuestion(model: MainViewModel) {
    val incoming by model.incoming.collectAsStateWithLifecycle()
    // Closed without an answer: the list of downloads and the notification still ask.
    var later by rememberSaveable { mutableStateOf(emptyList<Long>()) }
    val files = incoming.firstOrNull { it.state == IncomingFiles.State.Asking && it.id !in later } ?: return
    key(files.id) {
        OfferSheet(
            files,
            onAccept = { model.accept(files) },
            onDecline = { model.remove(files) },
            onClose = { later = later + files.id },
        )
    }
}

@Composable
private fun RoutePage(route: Route, model: MainViewModel, palette: ThemePalette) {
    val context = LocalContext.current
    val devices by model.devices.collectAsStateWithLifecycle()
    val connected by model.connected.collectAsStateWithLifecycle()
    val computers by model.computers.collectAsStateWithLifecycle()
    val downloads by model.downloads.collectAsStateWithLifecycle()
    val incoming by model.incoming.collectAsStateWithLifecycle()

    /** The Mac of a page, or `null` if it is no longer linked. Then the page closes. */
    @Composable
    fun mac(id: String): TrustedMac? {
        val mac = devices?.firstOrNull { it.id == id }
        if (mac == null && devices != null) LaunchedEffect(Unit) { model.openDevices() }
        return mac
    }

    when (route) {
        Route.Devices -> {
            val identity by model.identity.collectAsStateWithLifecycle()
            val access by model.access.collectAsStateWithLifecycle()
            if (!devices.isNullOrEmpty()) AskForNotifications()
            DevicesScreen(
                devices, connected, computers, identity, access, summary(downloads, incoming),
                HomeActions(
                    link = model::openScanner,
                    openSettings = { model.open(Route.Settings) },
                    openMac = { model.open(Route.Mac(it.id)) },
                    openFiles = { model.open(Route.MacFiles(it.id)) },
                    openDownloads = { model.open(Route.Downloads) },
                ),
            )
        }
        is Route.Mac -> {
            val mac = mac(route.id) ?: return
            LifecycleStartEffect(Unit) {
                model.watch(true)
                onStopOrDispose { model.watch(false) }
            }
            MacScreen(
                mac, mac.id in connected, computers[mac.id], summary(downloads, incoming),
                onOpenFiles = { model.open(Route.MacFiles(mac.id)) },
                onOpenDownloads = { model.open(Route.Downloads) },
                onRemove = { model.remove(mac) },
                onClose = model::goBack,
            )
        }
        is Route.MacFiles -> {
            val mac = mac(route.id) ?: return
            val browser = remember(route.id) { model.browser(route.id) }
            val folder by browser.folder.collectAsStateWithLifecycle()
            val answering by model.answering.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { browser.appear() }
            // Only a folder that nobody could ask for. After a lost connection, the user decides: a
            // Mac app that can't do it would end each new one.
            LaunchedEffect(mac.id in answering) { if (mac.id in answering && browser.folder.value.error is MacFileError.Offline) browser.appear() }
            BackHandler { if (folder.selection.isNotEmpty()) browser.clearSelection() else if (!browser.goUp()) model.goBack() }
            MacFilesScreen(
                mac.name, folder, isDownloading = downloads.any { !it.isOver },
                FilesActions(
                    open = browser::open, goTo = browser::goTo, toggle = browser::toggle, selectAll = browser::selectAll, clearSelection = browser::clearSelection,
                    reload = browser::reload, loadMore = browser::loadMore,
                    download = {
                        model.downloadSelected(mac.id)
                        model.open(Route.Downloads)
                    },
                    openDownloads = { model.open(Route.Downloads) }, close = model::goBack,
                ),
            )
        }
        Route.Downloads -> DownloadsScreen(
            downloads, incoming,
            DownloadActions(
                pause = model::pause, resume = model::resume, remove = model::remove, removeFinished = model::removeFinishedDownloads,
                open = { (it.state as? MacDownload.State.Finished)?.let { file -> context.openDownload(file.address) } },
                share = { (it.state as? MacDownload.State.Finished)?.let { file -> context.shareDownload(file.address) } },
                accept = model::accept, dismiss = model::remove,
                openIncoming = { (it.state as? IncomingFiles.State.Finished)?.address?.let(context::openDownload) ?: context.openDownloadsApp() },
            ),
            onClose = model::goBack,
        )
        Route.Settings -> {
            val phoneName by model.phoneName.collectAsStateWithLifecycle()
            val identity by model.identity.collectAsStateWithLifecycle()
            val access by model.access.collectAsStateWithLifecycle()
            val staysUnlocked by model.staysUnlocked.collectAsStateWithLifecycle()
            val asksBeforeFiles by model.asksBeforeFiles.collectAsStateWithLifecycle()
            val allowTexts = rememberAccess(SystemTexts.PERMISSIONS, onAnswer = model::checkAccess)
            val allowCalls = rememberAccess(SystemCallLog.PERMISSIONS, onAnswer = model::checkAccess)
            SettingsScreen(
                phoneName, identity, access, staysUnlocked, asksBeforeFiles, palette.name,
                SettingsActions(
                    allow = {
                        when (it) {
                            SharedFeature.Notifications -> context.openNotificationAccessSettings()
                            SharedFeature.Messages -> allowTexts()
                            SharedFeature.Calls -> allowCalls()
                            SharedFeature.Files -> context.openFileAccessSettings()
                            SharedFeature.Clipboard, SharedFeature.Control -> context.openAccessibilitySettings()
                            SharedFeature.ScreenTime -> context.openUsageAccessSettings()
                        }
                    },
                    openAppInfo = { context.openAppInfo() },
                    openBattery = { context.openBatterySettings() },
                    openOwnNotifications = { context.openOwnNotificationSettings() },
                    stayUnlocked = model::stayUnlocked, askBeforeFiles = model::askBeforeFiles,
                    openThemes = { model.open(Route.Themes) },
                ),
                onClose = model::goBack,
            )
        }
        Route.Themes -> ThemesScreen(palette, model::selectTheme, model::goBack)
        Route.Scan -> {
            val pairing by model.pairing.collectAsStateWithLifecycle()
            ScanScreen(pairing, model::onScanned, model::decide, onScanAgain = model::openScanner, onClose = model::openDevices)
        }
    }
}
