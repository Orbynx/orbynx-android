package com.orbynx.orbynx_android.devices

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.orbynx.orbynx_android.communication.DeviceRules
import com.orbynx.protocol.DeviceDescription
import com.orbynx.protocol.DeviceDescription.Kind
import com.orbynx.protocol.deviceDescription
import java.util.UUID

/** Tells Macs about this phone. Reads files, so call it off the main thread. */
class ThisPhone(private val context: Context) {
    fun describe(): DeviceDescription = deviceDescription {
        id = installationId()
        // The name the user gave the phone, if any.
        name = printable(Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME), Build.MODEL)
        model = printable("${Build.MANUFACTURER} ${Build.MODEL}", "Android device")
        os = printable("Android ${Build.VERSION.RELEASE}", "Android")
        kind = if (context.resources.configuration.smallestScreenWidthDp >= 600) Kind.KIND_TABLET else Kind.KIND_PHONE
    }

    /**
     * Random, made once per installation, not a hardware id. It identifies
     * nothing by itself: this phone's identity is its public key.
     */
    @SuppressLint("ApplySharedPref") // Saved before a Mac stores it: the same key under a new id is refused.
    private fun installationId(): String {
        val preferences = context.getSharedPreferences("device", Context.MODE_PRIVATE)
        return preferences.getString(KEY, null)
            ?: UUID.randomUUID().toString().also { preferences.edit().putString(KEY, it).commit() }
    }

    companion object {
        private const val KEY = "orbynx.installation-id"

        /** [text] within the rules the Mac checks, or [fallback] if nothing is left. */
        fun printable(text: String?, fallback: String, maxLength: Int = DeviceRules.MAX_TEXT_LENGTH): String {
            val clean = text.orEmpty().codePoints().filter { !DeviceRules.isControl(it) }.toArray()
            val trimmed = String(clean, 0, clean.size).trim()
            // Code points, so that no emoji is cut in half.
            val end = trimmed.offsetByCodePoints(0, minOf(maxLength, trimmed.codePointCount(0, trimmed.length)))
            return trimmed.substring(0, end).trim().ifEmpty { fallback }
        }
    }
}
