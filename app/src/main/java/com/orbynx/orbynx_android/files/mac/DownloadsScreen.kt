package com.orbynx.orbynx_android.files.mac

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.shared.EmptyMessage
import com.orbynx.orbynx_android.shared.Group
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.Meter
import com.orbynx.orbynx_android.shared.Page
import com.orbynx.orbynx_android.shared.RowDivider
import com.orbynx.orbynx_android.shared.SecondaryButton
import com.orbynx.orbynx_android.shared.Theme

/** What the user can do with a download. */
class DownloadActions(
    val pause: (MacDownload) -> Unit,
    /** Goes on, or tries again. */
    val resume: (MacDownload) -> Unit,
    /** Off the list. An unfinished file is deleted, a finished one stays. */
    val remove: (MacDownload) -> Unit,
    val removeFinished: () -> Unit,
    val open: (MacDownload) -> Unit,
    val share: (MacDownload) -> Unit,
)

/** What this phone downloads from its Macs, and what it has downloaded since Orbynx started. */
@Composable
fun DownloadsScreen(downloads: List<MacDownload>, actions: DownloadActions, onClose: () -> Unit) {
    Page("Downloads", onClose) {
        if (downloads.isEmpty()) {
            Spacer(Modifier.height(40.dp))
            EmptyMessage(
                R.drawable.ic_download, "Nothing yet", "Open the files of a Mac and pick some. They are saved in Download/Orbynx on this phone.",
                Modifier.align(Alignment.CenterHorizontally),
            )
            return@Page
        }
        val (finished, open) = downloads.partition { it.state is MacDownload.State.Finished }
        if (open.isNotEmpty()) Rows("On their way", null, open, actions)
        if (finished.isNotEmpty()) {
            Rows("On this phone", "Saved in Download/Orbynx.", finished.asReversed(), actions)
            SecondaryButton("Clear List", actions.removeFinished, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Rows(title: String, footer: String?, downloads: List<MacDownload>, actions: DownloadActions) {
    Group(title, footer = footer) {
        for ((index, download) in downloads.withIndex()) key(download.id) {
            if (index > 0) RowDivider()
            DownloadRow(download, actions)
        }
    }
}

@Composable
private fun DownloadRow(download: MacDownload, actions: DownloadActions) {
    val state = download.state
    val isFinished = state is MacDownload.State.Finished
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (isFinished) Modifier.clickable(onClickLabel = "Open", role = Role.Button) { actions.open(download) } else Modifier)
            .heightIn(min = 68.dp)
            .padding(start = 16.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val isFailed = state is MacDownload.State.Failed
        IconTile(if (isFailed) R.drawable.ic_alert else fileIcon(download.name, download.type), size = 40.dp, tint = if (isFailed) Theme.danger else Theme.palette.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(download.name, style = Theme.title, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(download.words, style = Theme.caption.copy(fontFeatureSettings = "tnum"), color = Theme.secondaryInk)
            if (!download.isOver) Meter(download.progress, Modifier.padding(top = 4.dp), thickness = 5.dp)
        }
        Row {
            when (state) {
                MacDownload.State.Running, MacDownload.State.Waiting -> RowButton(R.drawable.ic_pause, "Pause") { actions.pause(download) }
                MacDownload.State.Paused -> RowButton(R.drawable.ic_play, "Resume") { actions.resume(download) }
                is MacDownload.State.Failed -> RowButton(R.drawable.ic_retry, "Try again") { actions.resume(download) }
                is MacDownload.State.Finished -> RowButton(R.drawable.ic_share, "Share") { actions.share(download) }
            }
            if (!isFinished) RowButton(R.drawable.ic_close, "Cancel") { actions.remove(download) }
        }
    }
}

@Composable
private fun RowButton(icon: Int, description: String, onClick: () -> Unit) {
    Box(Modifier.size(44.dp, 48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), description, Modifier.size(19.dp), tint = Theme.secondaryInk)
    }
}
