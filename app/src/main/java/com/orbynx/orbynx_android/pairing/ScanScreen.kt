package com.orbynx.orbynx_android.pairing

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.RoundIconButton
import com.orbynx.orbynx_android.shared.SecondaryButton
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.card
import com.orbynx.orbynx_android.shared.reduceMotion

private val requiredPermissions = buildList {
    add(Manifest.permission.CAMERA)
    // Before Android 17 the permission is not needed and must not be requested.
    if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
}

/**
 * Full-screen scanner. A card at the bottom shows what to do or what
 * happened, and the digits to compare with the Mac.
 */
@Composable
fun ScanScreen(
    pairing: PairingState,
    onScanned: (String) -> Unit,
    onDecide: (codesMatch: Boolean) -> Unit,
    onScanAgain: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    fun missing() = requiredPermissions.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    var missingPermissions by remember { mutableStateOf(missing()) }
    var cameraFailed by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(RequestMultiplePermissions()) { missingPermissions = missing() }
    LaunchedEffect(Unit) { if (missingPermissions.isNotEmpty()) request.launch(missingPermissions.toTypedArray()) }
    // The user may come back from the system settings.
    LifecycleResumeEffect(Unit) {
        missingPermissions = missing()
        onPauseOrDispose { }
    }

    // White status and navigation bar icons on the dark camera image.
    val view = LocalView.current
    val window = LocalActivity.current?.window
    val isDark = Theme.palette.isDark
    DisposableEffect(window) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        fun setLight(light: Boolean) {
            bars?.isAppearanceLightStatusBars = light
            bars?.isAppearanceLightNavigationBars = light
        }
        setLight(false)
        onDispose { setLight(!isDark) }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0C0F))) {
        if (missingPermissions.isEmpty()) {
            CameraScanner(onScanned, onFailed = { cameraFailed = true }, Modifier.fillMaxSize())
            if (!cameraFailed) ScannerFrame(active = pairing == PairingState.Idle)
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding(), verticalArrangement = Arrangement.SpaceBetween) {
            RoundIconButton(R.drawable.ic_back, "Back", onClose, Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
            AnimatedContent(pairing, Modifier.fillMaxWidth().padding(24.dp), contentKey = { it::class }, label = "status") { state ->
                when {
                    state is PairingState.Failed -> StatusCard("Not linked", state.error.message.orEmpty(), R.drawable.ic_alert) {
                        PrimaryButton("Scan Again", onScanAgain, Modifier.fillMaxWidth(), R.drawable.ic_scan)
                    }
                    state is PairingState.Connecting -> StatusCard("Connecting to your Mac", state.host, icon = null)
                    state is PairingState.Confirm -> CodeCard(state.macName, state.code, "Does your Mac show the same code?") {
                        PrimaryButton("Codes Match", { onDecide(true) }, Modifier.fillMaxWidth())
                        SecondaryButton("They Don't Match", { onDecide(false) }, Modifier.fillMaxWidth())
                    }
                    state is PairingState.WaitingForMac -> CodeCard(state.macName, state.code, "Now confirm the code on your Mac.")
                    state is PairingState.Linked -> StatusCard("${state.macName} is linked", "This phone trusts it from now on.", R.drawable.ic_check) {
                        PrimaryButton("Done", onClose, Modifier.fillMaxWidth())
                    }
                    missingPermissions.isNotEmpty() -> StatusCard(
                        "Permission needed",
                        "Orbynx uses the camera to scan your Mac's code" +
                            (if (requiredPermissions.size > 1) " and your local network to reach it." else "."),
                        R.drawable.ic_scan,
                    ) {
                        PrimaryButton("Allow", { request.launch(missingPermissions.toTypedArray()) }, Modifier.fillMaxWidth())
                        SecondaryButton("Open Settings", {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                            )
                        }, Modifier.fillMaxWidth())
                    }
                    cameraFailed -> StatusCard("The camera isn't available", "Close other apps that use it, then try again.", R.drawable.ic_alert)
                    else -> StatusCard(
                        "Scan your Mac's code",
                        "On your Mac, open Orbynx and click Link New Device. Keep both devices on the same Wi-Fi network.",
                        R.drawable.ic_laptop,
                    )
                }
            }
        }
    }
}

/** @param icon `null` shows the moving logo, for work in progress. */
@Composable
private fun StatusCard(title: String, detail: String, icon: Int?, actions: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().card(26.dp).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon == null) OrbitMark(52.dp) else IconTile(icon, size = 52.dp)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = Theme.title, color = Theme.palette.ink)
                Text(detail, style = Theme.caption, color = Theme.secondaryInk)
            }
        }
        actions?.invoke()
    }
}

/** The six digits, large enough to compare at a glance. */
@Composable
private fun CodeCard(macName: String, code: String, question: String, actions: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().card(26.dp).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_laptop), null, Modifier.size(20.dp), tint = Theme.palette.primary)
            Text(macName, style = Theme.title, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(
            code.chunked(3).joinToString(" "),
            // Read out digit by digit, not as two numbers.
            Modifier.semantics { contentDescription = code.toList().joinToString(" ") },
            style = Theme.code,
            color = Theme.palette.ink,
            maxLines = 1,
        )
        Text(question, style = Theme.body, color = Theme.secondaryInk, textAlign = TextAlign.Center)
        actions?.invoke()
    }
}

/** Darkens the camera image around a rounded window with corner marks. */
@Composable
private fun ScannerFrame(active: Boolean) {
    val color = Theme.palette.highlight
    val sweep = if (active && !reduceMotion()) {
        rememberInfiniteTransition(label = "sweep")
            .animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Reverse), label = "sweep")
    } else {
        null
    }
    Canvas(Modifier.fillMaxSize()) {
        val side = minOf(size.width * 0.72f, size.height * 0.42f)
        val window = Rect(Offset((size.width - side) / 2, size.height * 0.40f - side / 2), Size(side, side))
        val radius = 30.dp.toPx()
        val outline = Path().apply { addRoundRect(RoundRect(window, CornerRadius(radius))) }
        clipPath(outline, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = 0.55f)) }

        // Corner marks: the outline without the middle of each side.
        val arm = side * 0.2f
        clipRect(window.left + arm, 0f, window.right - arm, size.height, ClipOp.Difference) {
            clipRect(0f, window.top + arm, size.width, window.bottom - arm, ClipOp.Difference) {
                drawPath(outline, color, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        sweep?.let {
            val y = window.top + radius + (side - 2 * radius) * it.value
            drawLine(
                Brush.horizontalGradient(listOf(Color.Transparent, color, Color.Transparent), window.left, window.right),
                Offset(window.left, y),
                Offset(window.right, y),
                2.dp.toPx(),
            )
        }
    }
}
