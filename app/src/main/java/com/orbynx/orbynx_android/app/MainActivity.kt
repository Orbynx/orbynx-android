package com.orbynx.orbynx_android.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.LocalActivity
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.orbynx.orbynx_android.BuildConfig
import com.orbynx.orbynx_android.background.ForegroundService
import com.orbynx.orbynx_android.calls.SystemCallLog
import com.orbynx.orbynx_android.devices.DevicesScreen
import com.orbynx.orbynx_android.devices.MacScreen
import com.orbynx.orbynx_android.messages.SystemTexts
import com.orbynx.orbynx_android.notifications.PhoneNotificationListener
import com.orbynx.orbynx_android.pairing.ScanScreen
import com.orbynx.orbynx_android.shared.LocalPalette
import com.orbynx.orbynx_android.shared.ThemePalette
import com.orbynx.orbynx_android.shared.animatedPalette
import com.orbynx.orbynx_android.shared.backdrop
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val palette = model.palette.value
        setTheme(palette.windowTheme)
        super.onCreate(savedInstanceState)
        val bars = if (palette.isDark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        if (savedInstanceState == null) openDebugCode(intent)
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
            if (model.route.value != Route.Scan) {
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
    val route by model.route.collectAsStateWithLifecycle()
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
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colors) {
            Box(Modifier.fillMaxSize().backdrop()) {
                BackHandler(enabled = route != Route.Devices) { model.openDevices() }
                AnimatedContent(
                    targetState = route,
                    transitionSpec = {
                        val direction = if (targetState == Route.Devices) -1 else 1
                        (fadeIn(tween(300)) + slideInHorizontally(tween(350)) { direction * it / 8 }) togetherWith
                            (fadeOut(tween(200)) + slideOutHorizontally(tween(350)) { -direction * it / 8 })
                    },
                    label = "route",
                ) { current ->
                    when (current) {
                        Route.Devices -> {
                            val devices by model.devices.collectAsStateWithLifecycle()
                            val connected by model.connected.collectAsStateWithLifecycle()
                            val identity by model.identity.collectAsStateWithLifecycle()
                            if (!devices.isNullOrEmpty()) AskForNotifications()
                            DevicesScreen(devices, connected, identity, model::openScanner, model::openThemes, model::openMac, model::remove)
                        }
                        is Route.Mac -> {
                            val devices by model.devices.collectAsStateWithLifecycle()
                            val connected by model.connected.collectAsStateWithLifecycle()
                            val mac = devices?.firstOrNull { it.id == current.id }
                            if (mac != null) {
                                val sharesScreenTime by model.sharesScreenTime.collectAsStateWithLifecycle()
                                val sharesFiles by model.sharesFiles.collectAsStateWithLifecycle()
                                val sharesNotifications by model.sharesNotifications.collectAsStateWithLifecycle()
                                val sharesTexts by model.sharesTexts.collectAsStateWithLifecycle()
                                val sharesContacts by model.sharesContacts.collectAsStateWithLifecycle()
                                val sharesCalls by model.sharesCalls.collectAsStateWithLifecycle()
                                val managesCallAudio by model.managesCallAudio.collectAsStateWithLifecycle()
                                val allowsControl by model.allowsControl.collectAsStateWithLifecycle()
                                val sharesClipboard by model.sharesClipboard.collectAsStateWithLifecycle()
                                val staysUnlocked by model.staysUnlocked.collectAsStateWithLifecycle()
                                val runsWithScreenOff by model.runsWithScreenOff.collectAsStateWithLifecycle()
                                // They may have changed in the system settings.
                                LifecycleResumeEffect(Unit) {
                                    model.checkAccess()
                                    onPauseOrDispose {}
                                }
                                val context = LocalContext.current
                                MacScreen(
                                    mac, mac.id in connected, sharesScreenTime, sharesFiles, sharesNotifications, sharesTexts, sharesContacts,
                                    sharesCalls, managesCallAudio, sharesClipboard, allowsControl, staysUnlocked, runsWithScreenOff,
                                    onAllowScreenTime = { context.openUsageAccessSettings() },
                                    onAllowFiles = { context.openFileAccessSettings() },
                                    onAllowNotifications = { context.openNotificationAccessSettings() },
                                    onAllowTexts = rememberAccess(SystemTexts.PERMISSIONS, onAnswer = model::checkAccess),
                                    onAllowCalls = rememberAccess(SystemCallLog.PERMISSIONS, onAnswer = model::checkAccess),
                                    onAllowClipboard = { context.openAccessibilitySettings() },
                                    onAllowControl = { context.openAccessibilitySettings() },
                                    onStayUnlocked = model::stayUnlocked,
                                    onOpenBattery = { context.openBatterySettings() },
                                    onClose = model::openDevices,
                                )
                            } else if (devices != null) {
                                // It is no longer linked.
                                LaunchedEffect(Unit) { model.openDevices() }
                            }
                        }
                        Route.Scan -> {
                            val pairing by model.pairing.collectAsStateWithLifecycle()
                            ScanScreen(pairing, model::onScanned, model::decide, onScanAgain = model::openScanner, onClose = model::openDevices)
                        }
                        Route.Themes -> ThemesScreen(selectedPalette, model::selectTheme, model::openDevices)
                    }
                }
                AnimatedVisibility(
                    visible = showSplash,
                    enter = EnterTransition.None,
                    exit = fadeOut(tween(450)) + scaleOut(tween(450), targetScale = 1.04f),
                ) { SplashScreen { showSplash = false } }
            }
        }
    }
}
