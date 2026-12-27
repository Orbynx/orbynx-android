package com.orbynx.orbynx_android.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.accessibilityservice.InputMethod.AccessibilityInputConnection
import android.content.Intent
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.mirroring.PixelSize
import com.orbynx.protocol.PressKey.Key
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How Android lets an app touch and type in others. The system starts it once
 * the user turned it on in the accessibility settings, and not Orbynx.
 *
 * It asks for no events and can't read what is on the screen. It does nothing by
 * itself: [PhoneControl] decides.
 */
class PhoneControlService : AccessibilityService(), ControlTarget {
    private val control get() = (application as OrbynxApplication).control

    /** The last movement, while the finger is down. */
    private var finger: StrokeDescription? = null

    override fun onServiceConnected() = control.connected(this)

    override fun onUnbind(intent: Intent?): Boolean {
        control.disconnected(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        control.disconnected(this)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    // Touch

    @Suppress("DEPRECATION") // The same as for the video: the whole screen, as it is turned now.
    override val screenSize: PixelSize
        get() {
            val screen = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            val metrics = DisplayMetrics().also(screen::getRealMetrics)
            return PixelSize(metrics.widthPixels, metrics.heightPixels)
        }

    override suspend fun stroke(points: List<ScreenPoint>, millis: Long, begins: Boolean, continues: Boolean): Boolean =
        withContext(Dispatchers.Main) {
            val path = Path().apply {
                moveTo(points.first().x.toFloat(), points.first().y.toFloat())
                points.drop(1).forEach { lineTo(it.x.toFloat(), it.y.toFloat()) }
            }
            mayOpenField = true
            val last = finger
            finger = null
            val stroke = when {
                begins -> StrokeDescription(path, 0, millis, continues)
                last != null -> last.continueStroke(path, 0, millis, continues)
                else -> return@withContext false
            }
            val isDone = dispatch(GestureDescription.Builder().addStroke(stroke).build(), millis)
            if (isDone && continues) finger = stroke
            isDone
        }

    private suspend fun dispatch(gesture: GestureDescription, millis: Long): Boolean =
        // A busy system answers late. Then the finger counts as down, because giving it up here would leave it there
        // for good. The next movement either goes on, or the system lifts the finger and says so.
        withTimeoutOrNull(millis + PATIENCE_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : GestureResultCallback() {
                    override fun onCompleted(description: GestureDescription) {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onCancelled(description: GestureDescription) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                }
                if (!dispatchGesture(gesture, callback, null)) continuation.resume(false)
            }
        } ?: true

    // Keys

    override suspend fun press(key: Key): Unit = withContext(Dispatchers.Main) {
        if (key !in TYPING_KEYS) mayOpenField = true
        when (key) {
            Key.KEY_BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            Key.KEY_HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            Key.KEY_RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            Key.KEY_NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            Key.KEY_VOLUME_UP -> changeVolume(AudioManager.ADJUST_RAISE)
            Key.KEY_VOLUME_DOWN -> changeVolume(AudioManager.ADJUST_LOWER)
            Key.KEY_POWER -> pressPower()
            Key.KEY_POWER_MENU -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            Key.KEY_BACKSPACE -> field()?.press(KeyEvent.KEYCODE_DEL)
            Key.KEY_DELETE -> field()?.press(KeyEvent.KEYCODE_FORWARD_DEL)
            Key.KEY_ENTER -> field()?.pressEnter()
            Key.KEY_TAB -> field()?.press(KeyEvent.KEYCODE_TAB)
            Key.KEY_LEFT -> field()?.press(KeyEvent.KEYCODE_DPAD_LEFT)
            Key.KEY_RIGHT -> field()?.press(KeyEvent.KEYCODE_DPAD_RIGHT)
            Key.KEY_UP -> field()?.press(KeyEvent.KEYCODE_DPAD_UP)
            Key.KEY_DOWN -> field()?.press(KeyEvent.KEYCODE_DPAD_DOWN)
            Key.KEY_UNSPECIFIED, Key.UNRECOGNIZED -> Unit // From a newer Mac.
        }
    }

    /** Like the phone's own buttons, with the system's slider. */
    private fun changeVolume(direction: Int) {
        try {
            getSystemService(AudioManager::class.java).adjustVolume(direction, AudioManager.FLAG_SHOW_UI)
        } catch (_: SecurityException) {
            // It would turn on Do Not Disturb, which only the user may.
        }
    }

    private fun pressPower() {
        val power = getSystemService(PowerManager::class.java)
        if (power.isInteractive) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            @Suppress("DEPRECATION") // What replaces it needs a window.
            power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "orbynx:power").acquire(WAKE_MILLIS)
        }
    }

    // Typing

    /** A tap or a button may be opening a text field now. */
    private var mayOpenField = true

    /** The text field that has the cursor. Someone who taps one types at once, so this waits a moment for it. */
    private suspend fun field(): AccessibilityInputConnection? {
        openField?.let { return it }
        if (!mayOpenField) return null
        val field = withTimeoutOrNull(FIELD_MILLIS) {
            while (openField == null) delay(20)
            openField
        }
        // Otherwise typing without a text field would hold up everything after each key.
        if (field == null) mayOpenField = false
        return field
    }

    private val openField: AccessibilityInputConnection? get() = inputMethod?.takeIf { it.currentInputStarted }?.currentInputConnection

    override suspend fun type(text: String): Unit = withContext(Dispatchers.Main) {
        field()?.run {
            afterKeys()
            commitText(text, 1, null)
        }
    }

    /** Keys that the app may not have handled yet. */
    private var hasSentKeys = false

    /**
     * An app handles a key one step later than text, so text would overtake it.
     * It answers this question only after it has got the key. The answer says
     * nothing about what is in the field.
     */
    private suspend fun AccessibilityInputConnection.afterKeys() {
        if (!hasSentKeys) return
        hasSentKeys = false
        withContext(Dispatchers.IO) { getCursorCapsMode(0) }
    }

    private fun AccessibilityInputConnection.press(code: Int) {
        hasSentKeys = true
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            sendKeyEvent(
                KeyEvent(
                    now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                ),
            )
        }
    }

    /** What the Enter key of the phone's keyboard does: search, send and more, or a new line. */
    private suspend fun AccessibilityInputConnection.pressEnter() {
        val options = inputMethod?.currentInputEditorInfo?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        val hasAction = action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED &&
            options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0
        if (hasAction) {
            afterKeys()
            performEditorAction(action)
        } else {
            press(KeyEvent.KEYCODE_ENTER)
        }
    }

    private companion object {
        const val PATIENCE_MILLIS = 2_000L
        const val WAKE_MILLIS = 1_000L
        const val FIELD_MILLIS = 1_000L
        val TYPING_KEYS = setOf(
            Key.KEY_BACKSPACE, Key.KEY_DELETE, Key.KEY_ENTER, Key.KEY_TAB, Key.KEY_LEFT, Key.KEY_RIGHT, Key.KEY_UP, Key.KEY_DOWN,
        )
    }
}
