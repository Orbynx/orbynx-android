package com.orbynx.orbynx_android.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbynx.orbynx_android.BuildConfig
import com.orbynx.orbynx_android.communication.ConnectionTestScreen
import com.orbynx.orbynx_android.devices.DevicesScreen
import com.orbynx.orbynx_android.pairing.ScanScreen
import com.orbynx.orbynx_android.shared.LocalPalette
import com.orbynx.orbynx_android.shared.Theme

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lightBars = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(lightBars, lightBars)
        if (savedInstanceState == null) openDebugCode(intent)
        setContent { OrbynxApp(model) }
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

@Composable
private fun OrbynxApp(model: MainViewModel) {
    val palette by model.palette.collectAsStateWithLifecycle()
    val route by model.route.collectAsStateWithLifecycle()
    var showSplash by rememberSaveable { mutableStateOf(true) }

    val colors = lightColorScheme(
        primary = palette.primary,
        onSurface = palette.ink,
        surface = Theme.canvas,
        background = Theme.canvas,
        surfaceContainerHigh = Theme.canvas,
    )
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colors) {
            Box(Modifier.fillMaxSize().background(Theme.canvas)) {
                BackHandler(enabled = route != Route.DEVICES) { model.openDevices() }
                AnimatedContent(
                    targetState = route,
                    transitionSpec = {
                        val direction = if (targetState == Route.DEVICES) -1 else 1
                        (fadeIn(tween(300)) + slideInHorizontally(tween(350)) { direction * it / 8 }) togetherWith
                            (fadeOut(tween(200)) + slideOutHorizontally(tween(350)) { -direction * it / 8 })
                    },
                    label = "route",
                ) { current ->
                    when (current) {
                        Route.DEVICES -> {
                            val devices by model.devices.collectAsStateWithLifecycle()
                            val identity by model.identity.collectAsStateWithLifecycle()
                            DevicesScreen(devices, identity, model::openScanner, model::openThemes, model::remove)
                        }
                        Route.SCAN -> {
                            val pairing by model.pairing.collectAsStateWithLifecycle()
                            ScanScreen(pairing, model::onScanned, onScanAgain = model::openScanner, onClose = model::openDevices)
                        }
                        Route.CONNECTION_TEST -> {
                            val connection by model.connection.collectAsStateWithLifecycle()
                            val messages by model.messages.collectAsStateWithLifecycle()
                            ConnectionTestScreen(connection, messages, model::send, model::openScanner, model::openDevices)
                        }
                        Route.THEMES -> ThemesScreen(palette, model::selectTheme, model::openDevices)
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
