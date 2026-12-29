package com.orbynx.orbynx_android.sending

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.orbynx_android.background.ForegroundService
import com.orbynx.orbynx_android.settings.Sheet
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.OrbynxTheme
import com.orbynx.orbynx_android.shared.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The tray as a sheet over the app that is open: for "Orbynx" in Android's Share
 * sheet, and to pick files. Any app can open it, so what it gets is untrusted,
 * and nothing is sent before the user taps Send.
 */
class SendActivity : ComponentActivity() {
    private val app get() = application as OrbynxApplication

    private val picker = registerForActivityResult(OpenMultipleDocuments()) { add(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Turned: what was shared is in the tray already.
        if (savedInstanceState == null) follow(intent)
        setContent {
            val palette by app.themes.palette.collectAsStateWithLifecycle()
            OrbynxTheme(palette) {
                Sheet(::close) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        OrbitMark(34.dp, animated = false)
                        Text("Send to your Mac", style = Theme.headline, color = Theme.palette.ink)
                    }
                    TrayContent(app.tray, onPick = ::pick)
                }
            }
        }
        // The Mac connects only while it runs, and it can start only from the screen.
        lifecycleScope.launch { if (app.devices.devices.first().isNotEmpty()) ForegroundService.start(this@SendActivity) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val files = sharedFiles(intent)
                if (files.isNotEmpty()) return add(files)
                Toast.makeText(this, "Orbynx sends files. There is none in this.", Toast.LENGTH_LONG).show()
                finish()
            }
            ACTION_PICK -> pick()
        }
    }

    private fun sharedFiles(intent: Intent): List<Uri> = try {
        val files = if (intent.action == Intent.ACTION_SEND) listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
        files.ifEmpty { intent.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri }.filterNotNull() }.orEmpty() }
    } catch (_: RuntimeException) {
        // Another app can put anything in it.
        emptyList()
    }

    private fun pick() = try {
        picker.launch(arrayOf("*/*"))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "This phone has no app to pick files.", Toast.LENGTH_LONG).show()
    }

    /** Orbynx may read them until this activity ends. They are open long before that. */
    private fun add(files: List<Uri>) {
        lifecycleScope.launch(Dispatchers.IO) { app.tray.add(files.map(Uri::toString)) }
    }

    private fun close() {
        app.tray.removeFinished()
        finish()
    }

    companion object {
        private const val ACTION_PICK = "com.orbynx.orbynx_android.PICK_FILES"

        /** @param picks opens the system's list of files at once. */
        fun intent(context: Context, picks: Boolean = false): Intent =
            Intent(context, SendActivity::class.java).setAction(if (picks) ACTION_PICK else Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
