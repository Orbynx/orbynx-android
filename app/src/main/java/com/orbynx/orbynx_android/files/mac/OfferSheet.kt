package com.orbynx.orbynx_android.files.mac

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.settings.Sheet
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.SecondaryButton
import com.orbynx.orbynx_android.shared.Theme

/** Asks whether the user wants the files of a Mac, while the app is open. [onClose] leaves it open for later. */
@Composable
fun OfferSheet(files: IncomingFiles, onAccept: () -> Unit, onDecline: () -> Unit, onClose: () -> Unit) = Sheet(onClose) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(if (files.count == 1) fileIcon(files.title, null) else R.drawable.ic_download, size = 56.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(files.headline, style = Theme.headline, color = Theme.palette.ink)
            Text(files.detail, style = Theme.caption, color = Theme.secondaryInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Text("They are saved in Download/Orbynx on this phone.", style = Theme.body, color = Theme.secondaryInk)
    PrimaryButton("Accept", onAccept, Modifier.fillMaxWidth())
    SecondaryButton("Decline", onDecline, Modifier.fillMaxWidth())
}
