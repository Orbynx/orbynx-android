package com.orbynx.orbynx_android.files.mac

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R
import com.orbynx.orbynx_android.communication.displayName
import com.orbynx.orbynx_android.communication.isFolder
import com.orbynx.orbynx_android.devices.fileSize
import com.orbynx.orbynx_android.devices.session.MacFileError
import com.orbynx.orbynx_android.shared.EmptyMessage
import com.orbynx.orbynx_android.shared.IconTile
import com.orbynx.orbynx_android.shared.OrbitMark
import com.orbynx.orbynx_android.shared.PAGE_PADDING
import com.orbynx.orbynx_android.shared.PageBar
import com.orbynx.orbynx_android.shared.PrimaryButton
import com.orbynx.orbynx_android.shared.RoundIconButton
import com.orbynx.orbynx_android.shared.SecondaryButton
import com.orbynx.orbynx_android.shared.Theme
import com.orbynx.orbynx_android.shared.card
import com.orbynx.orbynx_android.shared.reduceMotion
import com.orbynx.protocol.FileEntry
import kotlinx.coroutines.delay

private val MAX_WIDTH = 640.dp

/** What the user can do with the folders of a Mac. */
class FilesActions(
    val open: (FileEntry) -> Unit,
    /** To a folder above, 0 for the top. */
    val goTo: (depth: Int) -> Unit,
    val toggle: (FileEntry) -> Unit,
    val selectAll: () -> Unit,
    val clearSelection: () -> Unit,
    val reload: () -> Unit,
    val loadMore: () -> Unit,
    val download: () -> Unit,
    val openDownloads: () -> Unit,
    val close: () -> Unit,
)

/** The folders that a Mac shares. A tap opens a folder, or picks a file to download. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MacFilesScreen(macName: String, folder: MacFolder, isDownloading: Boolean, actions: FilesActions) {
    // Each folder opens where the user had scrolled to.
    val positions = remember { mutableStateMapOf<String, LazyListState>() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxSize()) {
            PageBar("Files", isCovering = false, onBack = actions.close) {
                RoundIconButton(
                    R.drawable.ic_download, "Downloads", actions.openDownloads, tint = if (isDownloading) Theme.palette.primary else Theme.palette.ink,
                )
            }
            Path(macName, folder.path, actions.goTo)
            val still = reduceMotion()
            AnimatedContent(
                folder, Modifier.weight(1f),
                transitionSpec = {
                    val direction = if (targetState.path.size >= initialState.path.size) 1 else -1
                    if (still) fadeIn(tween(120)) togetherWith fadeOut(tween(120))
                    else (fadeIn(tween(220)) + slideInHorizontally(tween(280)) { direction * it / 6 }) togetherWith
                        (fadeOut(tween(140)) + slideOutHorizontally(tween(280)) { -direction * it / 6 })
                },
                contentKey = { it.path }, label = "folder",
            ) { shown ->
                PullToRefreshBox(shown.isRefreshing, actions.reload, Modifier.fillMaxSize()) {
                    Contents(macName, shown, positions.getOrPut(shown.address) { LazyListState() }, actions)
                }
            }
        }
        AnimatedVisibility(
            folder.selection.isNotEmpty(), enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
        ) { SelectionBar(folder, actions) }
    }
}

/** From the Mac down to the open folder. Each step can be tapped. */
@Composable
private fun Path(macName: String, path: List<String>, onGoTo: (Int) -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(path, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = PAGE_PADDING - 8.dp).padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((depth, name) in (listOf(macName) + path).withIndex()) {
            val isOpen = depth == path.size
            if (depth > 0) Icon(painterResource(R.drawable.ic_forward), null, Modifier.size(12.dp), tint = Theme.tertiaryInk)
            Row(
                Modifier.clip(CircleShape).clickable(enabled = !isOpen, role = Role.Button) { onGoTo(depth) }.heightIn(min = 40.dp).padding(horizontal = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (depth == 0) Icon(painterResource(R.drawable.ic_laptop), null, Modifier.size(16.dp), tint = if (isOpen) Theme.palette.ink else Theme.secondaryInk)
                Text(
                    displayName(name), Modifier.widthIn(max = 200.dp), style = Theme.label, color = if (isOpen) Theme.palette.ink else Theme.secondaryInk,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Contents(macName: String, folder: MacFolder, position: LazyListState, actions: FilesActions) {
    when {
        folder.entries.isNotEmpty() -> Entries(folder, position, actions)
        folder.error != null -> Centered { Failure(macName, folder.error, isTop = folder.path.isEmpty(), actions) }
        !folder.isLoaded -> Centered { Loading() }
        folder.path.isEmpty() -> Centered { Failure(macName, MacFileError.NoAccess(), isTop = true, actions) }
        else -> Centered { EmptyMessage(R.drawable.ic_folder, "This folder is empty", "Hidden files are left out.") }
    }
}

/** It scrolls, so that pulling down also works on an empty page. */
@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) { content() }
}

/** Most folders are here sooner, and then it would only flicker. */
@Composable
private fun Loading() {
    var isVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(350)
        isVisible = true
    }
    AnimatedVisibility(isVisible, enter = fadeIn()) { OrbitMark(72.dp) }
}

@Composable
private fun Failure(macName: String, error: MacFileError, isTop: Boolean, actions: FilesActions) {
    val isNothingShared = error is MacFileError.NoAccess
    EmptyMessage(
        if (isNothingShared) R.drawable.ic_folder else R.drawable.ic_alert, error.title,
        when {
            isNothingShared -> "On $macName, open the settings of Orbynx and choose the folders that this phone may see."
            error is MacFileError.Offline -> "Orbynx connects by itself once this phone and $macName are on the same network."
            else -> error.message.orEmpty()
        },
    ) {
        if (error is MacFileError.NotFound && !isTop) PrimaryButton("Back to $macName", { actions.goTo(0) })
        else SecondaryButton("Try Again", actions.reload)
    }
}

@Composable
private fun Entries(folder: MacFolder, position: LazyListState, actions: FilesActions) {
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        Modifier.fillMaxSize(), position, PaddingValues(start = PAGE_PADDING, end = PAGE_PADDING, top = 6.dp, bottom = bottom + if (folder.selection.isEmpty()) 24.dp else 124.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(folder.entries, key = { it.name }, contentType = { it.kind }) { entry ->
            EntryRow(entry, entry.name in folder.selection, onClick = { if (entry.isFolder) actions.open(entry) else actions.toggle(entry) })
        }
        item(key = "/end") {
            Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    folder.error != null -> {
                        Text(folder.error.message.orEmpty(), style = Theme.caption, color = Theme.secondaryInk)
                        Spacer(Modifier.size(10.dp))
                        SecondaryButton("Try Again", actions.reload)
                    }
                    folder.next != null -> {
                        // Also when a reload is over that was in the way.
                        LaunchedEffect(folder.next, folder.isLoading) { actions.loadMore() }
                        OrbitMark(32.dp)
                    }
                    else -> Text(items(folder.total), style = Theme.caption, color = Theme.tertiaryInk)
                }
            }
        }
    }
}

@Composable
private fun EntryRow(entry: FileEntry, isSelected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val ground by animateColorAsState(if (isSelected) Theme.palette.wash else Theme.palette.wash.copy(alpha = 0f), tween(140), label = "row")
    val modified = remember(entry.modified) {
        entry.modified.takeIf { it > 0 }?.let {
            DateUtils.getRelativeTimeSpanString(it * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        }
    }
    Row(
        Modifier
            .widthIn(max = MAX_WIDTH)
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .clip(shape)
            .background(ground)
            .then(
                if (entry.isFolder) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier.toggleable(isSelected, role = Role.Checkbox) { onClick() },
            )
            .heightIn(min = 64.dp)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.isFolder) {
            Box(Modifier.size(44.dp).background(Theme.palette.gradient, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(entry.icon), null, Modifier.size(20.dp), tint = Theme.onAccent)
            }
        } else {
            IconTile(entry.icon, size = 44.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(displayName(entry.name), style = Theme.title, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(entry.detail(modified), style = Theme.caption, color = Theme.secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (entry.isFolder) Icon(painterResource(R.drawable.ic_forward), null, Modifier.size(16.dp), tint = Theme.tertiaryInk) else Mark(isSelected)
    }
}

@Composable
private fun Mark(isSelected: Boolean) {
    Box(
        Modifier.size(24.dp).then(
            if (isSelected) Modifier.background(Theme.palette.gradient, CircleShape) else Modifier.border(1.5.dp, Theme.tertiaryInk.copy(alpha = 0.6f), CircleShape),
        ),
        contentAlignment = Alignment.Center,
    ) { if (isSelected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(14.dp), tint = Theme.onAccent) }
}

@Composable
private fun SelectionBar(folder: MacFolder, actions: FilesActions) {
    // It keeps its words while it slides away.
    var shown by remember { mutableStateOf(folder.selected) }
    if (folder.selection.isNotEmpty()) shown = folder.selected
    Row(
        Modifier.navigationBarsPadding().padding(16.dp).widthIn(max = MAX_WIDTH).fillMaxWidth().card(28.dp, elevation = 24.dp).padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = actions.clearSelection), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_close), "Clear selection", Modifier.size(18.dp), tint = Theme.secondaryInk)
        }
        val canSelectMore = shown.size < folder.entries.count { !it.isFolder }
        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = canSelectMore, role = Role.Button, onClick = actions.selectAll)) {
            Text(files(shown.size), style = Theme.title, color = Theme.palette.ink, maxLines = 1)
            Text(
                if (canSelectMore) "${fileSize(shown.sumOf { it.size })} · Select all" else fileSize(shown.sumOf { it.size }),
                style = Theme.caption, color = Theme.secondaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        PrimaryButton("Download", actions.download, icon = R.drawable.ic_download)
    }
}
