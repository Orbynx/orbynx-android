package com.orbynx.orbynx_android.sending

import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.ContentInfo
import android.view.Display
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.OrbynxTheme
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.ThemePalette
import com.orbynx.orbynx_android.shared.card
import java.lang.ref.Reference
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A handle at the edge of the screen, over other apps. It grows into a place to
 * drop files as soon as someone drags some, and a tap opens the tray.
 *
 * It needs "Display over other apps". It never takes the keyboard, and only
 * touches on what it draws are for it.
 */
class EdgePanel(
    private val context: Context,
    private val tray: FileTray,
    private val palette: StateFlow<ThemePalette>,
    private val choice: PanelChoice,
) {
    /** Shows it until cancelled. */
    suspend fun show(): Unit = withContext(Dispatchers.Main.immediate) {
        coroutineScope {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            // Knows how large the screen is, and when it is turned.
            val windowContext = context.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            val owner = PanelOwner()
            val view = PanelView(windowContext, tray, palette, choice, scope = this)
            view.setViewTreeLifecycleOwner(owner)
            view.setViewTreeSavedStateRegistryOwner(owner)
            try {
                view.attach()
                awaitCancellation()
            } catch (_: WindowManager.BadTokenException) {
                // The user took the permission back just now.
            } finally {
                view.detach()
                owner.end()
            }
        }
    }
}

/** What Compose needs from an activity. */
private class PanelOwner : SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = saved.savedStateRegistry

    init {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun end() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}

/** Whether what is dragged has files in it. Text alone hasn't, and neither has an app from the home screen. */
internal fun mayHaveFiles(types: List<String>): Boolean = types.any {
    it != ClipDescription.MIMETYPE_TEXT_PLAIN && it != ClipDescription.MIMETYPE_TEXT_HTML && it != ClipDescription.MIMETYPE_TEXT_INTENT &&
        it != ClipDescription.MIMETYPE_UNKNOWN && !it.startsWith("vnd.android.") && !it.startsWith("application/vnd.android.")
}

/** The window of the panel, and all touches and drags in it. */
@SuppressLint("ViewConstructor")
private class PanelView(
    context: Context,
    private val tray: FileTray,
    private val palette: StateFlow<ThemePalette>,
    private val choice: PanelChoice,
    /** Ends with the panel. */
    private val scope: CoroutineScope,
) : FrameLayout(context) {
    private enum class Mode { Handle, DropZone, Tray }

    private val windows = context.getSystemService(WindowManager::class.java)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var mode by mutableStateOf(Mode.Handle)
    /** Whether files are over the panel. */
    private var isTarget by mutableStateOf(false)
    private var place by mutableStateOf(choice.place)
    private var isAttached = false
    private val area = Rect()
    private val areas = listOf(area)

    /** Where the finger went down on the handle. */
    private var down = 0f to 0f
    private var isMoving = false
    private var isIgnored = false

    init {
        // Not called Content: in `apply`, that is the one of ComposeView, which would call itself forever.
        addView(ComposeView(context).apply { setContent { PanelContent() } })
        contentDescription = "Send files to your Mac"
        setOnClickListener { change(Mode.Tray) }
        // It only looks: with `false`, the view itself handles the drag. It takes the permission for
        // the files then, which an app can do only for an activity.
        setOnDragListener { _, event ->
            follow(event)
            false
        }
        setOnReceiveContentListener(TYPES) { _, content -> receive(content) }
    }

    fun attach() {
        windows.addView(this, params())
        isAttached = true
    }

    fun detach() {
        if (isAttached) windows.removeViewImmediate(this)
        isAttached = false
    }

    // The window

    private fun change(mode: Mode) {
        if (this.mode == mode) return
        // The user has seen what became of them.
        if (this.mode == Mode.Tray) tray.removeFinished()
        this.mode = mode
        isClickable = mode == Mode.Handle
        importantForAccessibility = if (mode == Mode.Handle) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        layOut()
    }

    private fun layOut() {
        if (isAttached) windows.updateViewLayout(this, params())
    }

    /** Without the bars of the system. */
    private fun screen(): Pair<Int, Int> {
        val metrics = windows.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        return (metrics.bounds.width() - bars.left - bars.right) to (metrics.bounds.height() - bars.top - bars.bottom)
    }

    private fun params(): WindowManager.LayoutParams {
        val (width, height) = when (mode) {
            Mode.Handle -> HANDLE_WIDTH to HANDLE_HEIGHT
            Mode.DropZone -> ZONE_WIDTH to ZONE_HEIGHT
            Mode.Tray -> TRAY_WIDTH to WindowManager.LayoutParams.WRAP_CONTENT
        }
        return WindowManager.LayoutParams(
            minOf(pixels(width), screen().first), if (height > 0) pixels(height) else height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Without the focus, the app behind it keeps the keyboard.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or if (place.isRight) Gravity.RIGHT else Gravity.LEFT
            // The system moves a tray that is higher than the rest of the screen up.
            y = place.top(pixels(if (height > 0) height else TRAY_GUESS), screen().second)
            title = "Orbynx panel"
        }
    }

    private fun pixels(dp: Int) = (dp * resources.displayMetrics.density).toInt()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layOut()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Otherwise a swipe on the handle would be Android's own Back.
        area.set(0, 0, width, height)
        systemGestureExclusionRects = if (mode == Mode.Handle) areas else emptyList()
    }

    // Touches

    /** The handle has nothing in it that reacts by itself. */
    override fun onInterceptTouchEvent(event: MotionEvent) = mode == Mode.Handle

    @SuppressLint("ClickableViewAccessibility") // A tap calls `performClick`.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            if (mode == Mode.Tray) change(Mode.Handle)
            return true
        }
        if (mode != Mode.Handle) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = event.rawX to event.rawY
                isMoving = false
                isIgnored = false
            }
            MotionEvent.ACTION_MOVE -> if (!isIgnored) drag(event)
            MotionEvent.ACTION_UP -> if (isMoving) choice.place = place else if (!isIgnored) performClick()
            MotionEvent.ACTION_CANCEL -> if (isMoving) choice.place = place
        }
        return true
    }

    /** Away from the edge opens the tray, and along it moves the handle. */
    private fun drag(event: MotionEvent) {
        val (x, y) = (event.rawX - down.first) to (event.rawY - down.second)
        if (!isMoving) {
            if (maxOf(abs(x), abs(y)) < slop) return
            if (abs(x) > abs(y)) {
                isIgnored = true
                if (x < 0 == place.isRight) change(Mode.Tray)
                return
            }
            isMoving = true
        }
        val metrics = windows.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val (width, height) = screen()
        place = PanelPlace.at(event.rawX - bars.left, event.rawY - bars.top, width, height)
        layOut()
    }

    // Drags

    private fun follow(event: DragEvent) {
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                val description = event.clipDescription
                val types = if (description == null) emptyList() else List(description.mimeTypeCount, description::getMimeType)
                if (mode == Mode.Handle && mayHaveFiles(types)) change(Mode.DropZone)
            }
            DragEvent.ACTION_DRAG_ENTERED -> {
                // A single text file looks like text from outside.
                if (mode == Mode.Handle) change(Mode.DropZone)
                isTarget = true
            }
            DragEvent.ACTION_DRAG_EXITED -> isTarget = false
            DragEvent.ACTION_DRAG_ENDED -> {
                isTarget = false
                if (mode == Mode.DropZone) change(Mode.Handle)
            }
        }
    }

    /** @return what isn't a file. All of it means that nothing was taken. */
    private fun receive(content: ContentInfo): ContentInfo? {
        val clip = content.clip
        val addresses = List(clip.itemCount) { clip.getItemAt(it).uri?.toString() }.filterNotNull()
        if (addresses.isEmpty()) return content
        isTarget = false
        change(Mode.Tray)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { tray.add(addresses) }
            } finally {
                // Until here: the permission for the files is lost with the last reference to it.
                Reference.reachabilityFence(content)
            }
        }
        return null
    }

    // What is in it

    @Composable
    private fun PanelContent() {
        val palette by palette.collectAsStateWithLifecycle()
        OrbynxTheme(palette) {
            // The window has its new size at once, so only the new content can fade in.
            key(mode) {
                val appearance = remember { Animatable(0f) }
                LaunchedEffect(Unit) { appearance.animateTo(1f, tween(180)) }
                Box(Modifier.graphicsLayer { alpha = appearance.value }) {
                    when (mode) {
                        Mode.Handle -> Handle()
                        Mode.DropZone -> Box(Modifier.fillMaxSize().padding(8.dp).card(elevation = 6.dp).padding(8.dp)) {
                            DropZone(if (isTarget) "Drop to add" else "Drop files for your Mac", isTarget, Modifier.fillMaxSize())
                        }
                        Mode.Tray -> Tray()
                    }
                }
            }
        }
    }

    @Composable
    private fun Handle() {
        val files by tray.files.collectAsStateWithLifecycle()
        val sendings by tray.sendings.collectAsStateWithLifecycle()
        val progress = progress(sendings)
        Box(Modifier.fillMaxSize().padding(horizontal = 3.dp), contentAlignment = if (place.isRight) Alignment.CenterEnd else Alignment.CenterStart) {
            // Fills up from the bottom while files are sent.
            Box(
                Modifier.size(7.dp, 72.dp).clip(CircleShape).background(handleTrack()).border(0.5.dp, Theme.hairline, CircleShape),
                contentAlignment = Alignment.BottomCenter,
            ) { Box(Modifier.fillMaxWidth().fillMaxHeight(progress ?: 1f).background(Theme.palette.gradient, CircleShape)) }
            if (files.isNotEmpty()) {
                Box(Modifier.align(Alignment.TopCenter).size(20.dp).background(Theme.palette.primary, CircleShape), contentAlignment = Alignment.Center) {
                    Text(if (files.size > 9) "9+" else "${files.size}", style = Theme.caption.copy(fontSize = 10.sp), color = Theme.onAccent)
                }
            }
        }
    }

    @Composable
    private fun Tray() {
        Column(
            Modifier.fillMaxWidth().padding(10.dp).card(elevation = 8.dp).heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OrbitMark(26.dp, animated = false)
                Text("Send to your Mac", Modifier.weight(1f), style = Theme.title, color = Theme.palette.ink)
                SmallButton(R.drawable.ic_close, "Close") { change(Mode.Handle) }
            }
            TrayContent(
                tray, isTarget = isTarget,
                onPick = {
                    // The system's list would open behind it.
                    change(Mode.Handle)
                    context.startActivity(SendActivity.intent(context, picks = true))
                },
            )
        }
    }

    private companion object {
        // In dp.
        const val HANDLE_WIDTH = 26
        const val HANDLE_HEIGHT = 96
        const val ZONE_WIDTH = 132
        const val ZONE_HEIGHT = 220
        const val TRAY_WIDTH = 320
        /** Only to begin near the handle. */
        const val TRAY_GUESS = 300

        /** Only a hint for the system: it gives the panel everything. Android refuses a wildcard for all types. */
        val TYPES = arrayOf("image/*", "video/*", "audio/*", "text/*", "application/*", "font/*", "model/*")
    }
}
