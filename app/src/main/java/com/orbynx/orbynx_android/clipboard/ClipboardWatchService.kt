package com.orbynx.orbynx_android.clipboard

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Notification
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.settings.SharedFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How [PhoneClipboard] works while another app is in front. The system starts it
 * once the user turned it on in the accessibility settings, and not Orbynx.
 *
 * It is not a part of `PhoneControlService`, because that one gets no events.
 * This one hears of taps, short messages and changes of windows in all apps, only
 * to notice that something was copied. It can't read what is on the screen. Never
 * keep or log an event.
 */
class ClipboardWatchService : AccessibilityService(), ClipboardReader {
    private val app get() = application as OrbynxApplication
    private val clipboard get() = app.clipboard
    private var signs: CopySigns? = null
    private val windows = WindowTrail()

    override fun onServiceConnected() {
        signs = copySigns()
        clipboard.connected(this)
        app.paymentPause.turnedOn(SharedFeature.Clipboard)
    }

    override fun turnOff() = disableSelf()

    override fun onUnbind(intent: Intent?): Boolean {
        clipboard.disconnected(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clipboard.disconnected(this)
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return windowChanged(event)
        // The same event stands for notifications and for toasts.
        if (event.parcelableData is Notification) return
        if (signs?.isCopy(event.text + event.contentDescription) == true) clipboard.look()
    }

    /** Only the names of the app and of the window's class are used, although a dialog's text can be in the event. */
    private fun windowChanged(event: AccessibilityEvent) {
        // The change of a part of a window, not of the window in front.
        if (event.contentChangeTypes != 0) return
        val app = event.packageName?.toString() ?: return
        // The window that reads the clipboard.
        if (app == packageName) return
        if (windows.isBack(app, event.className?.toString() ?: return)) clipboard.look(isLikely = false)
    }

    private fun copySigns() = CopySigns(getString(android.R.string.copy), getString(android.R.string.cut), systemMessages())

    /** What Android 13 and later say after each copy, in the phone's language. Some makers leave it out. */
    @SuppressLint("DiscouragedApi") // They have no public name.
    private fun systemMessages(): List<String> = try {
        val resources = createPackageContext(SYSTEM_UI, 0).resources
        listOf("clipboard_text_copied", "clipboard_content_copied")
            .map { resources.getIdentifier(it, "string", SYSTEM_UI) }.filter { it != 0 }.map(resources::getString)
    } catch (_: PackageManager.NameNotFoundException) {
        emptyList()
    }

    /**
     * Android gives the clipboard only to the app that has the focus. So a
     * window of one transparent pixel takes it, for a few milliseconds. It
     * leaves the keyboard open, and lets touches through.
     */
    override suspend fun read(): Clip? = withContext(Dispatchers.Main) {
        val hasFocus = CompletableDeferred<Unit>()
        val view = object : View(this@ClipboardWatchService) {
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus) hasFocus.complete(Unit)
            }
        }
        val layout = WindowManager.LayoutParams(
            1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "Orbynx reads the clipboard"
        }
        val windows = getSystemService(WindowManager::class.java)
        try {
            windows.addView(view, layout)
        } catch (_: WindowManager.BadTokenException) {
            return@withContext null // The user turned it off just now.
        }
        try {
            withTimeoutOrNull(FOCUS_MILLIS) { hasFocus.await() }?.let { currentClip() }
        } finally {
            // The system takes it away itself when it ends this service.
            if (view.parent != null) windows.removeViewImmediate(view)
        }
    }

    private fun Context.currentClip(): Clip? = try {
        val manager = getSystemService(ClipboardManager::class.java)
        manager.primaryClipDescription?.let { about ->
            // Password managers mark what they copy. It stays on this phone, and isn't even read.
            val isSensitive = about.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
            Clip(about.timestamp, if (isSensitive) null else manager.text())
        }
    } catch (_: RuntimeException) {
        null // The system refused, or it was too large.
    }

    /** Only what is text or a web link itself: anything else would have to be loaded from another app. */
    private fun ClipboardManager.text(): String? {
        val clip = primaryClip ?: return null
        return (0..<clip.itemCount).mapNotNull { index ->
            val item = clip.getItemAt(index)
            item.text?.toString() ?: item.uri?.takeIf { it.scheme == "https" || it.scheme == "http" }?.toString()
        }.joinToString("\n").ifEmpty { null }
    }

    private companion object {
        const val SYSTEM_UI = "com.android.systemui"
        const val FOCUS_MILLIS = 1_000L
    }
}
