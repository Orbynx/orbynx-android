package com.orbynx.orbynx_android.shared

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.orbynx.orbynx_android.R

private val BAR_HEIGHT = 64.dp

/** Wider than this, lines get hard to read on a tablet. */
private val MAX_WIDTH = 640.dp

/** The space on both sides of every page. */
val PAGE_PADDING = 20.dp

/**
 * A page that scrolls below a bar. The large [title] scrolls away, and then
 * shows small in the bar.
 *
 * @param onBack `null` for the first page, which shows [leading] instead.
 */
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)?,
    leading: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    /** Whether the title is also shown large. Without it, it is only in the bar. */
    hasLargeTitle: Boolean = true,
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .windowInsetsPadding(WindowInsets.safeDrawing),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.widthIn(max = MAX_WIDTH).fillMaxWidth().padding(horizontal = PAGE_PADDING).padding(top = BAR_HEIGHT + 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (hasLargeTitle) {
                    Text(title, Modifier.padding(top = 4.dp, bottom = 6.dp).semantics { heading() }, style = Theme.display, color = Theme.palette.ink)
                }
                content()
            }
        }
        val isScrolled by remember { derivedStateOf { scroll.value > 8 } }
        val isTitleGone by remember { derivedStateOf { scroll.value > 150 } }
        PageBar(title.takeIf { !hasLargeTitle || isTitleGone }, isScrolled, onBack, leading, actions)
    }
}

/** What stays at the top of a page. */
@Composable
fun PageBar(
    title: String?,
    /** Something is behind it, so it needs a ground. */
    isCovering: Boolean,
    onBack: (() -> Unit)?,
    leading: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val canvas = Theme.canvas
    val ground by animateFloatAsState(if (isCovering) 1f else 0f, tween(180), label = "bar")
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(Brush.verticalGradient(0f to canvas, 0.86f to canvas, 1f to canvas.copy(alpha = 0f)), alpha = ground)
            }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            Modifier.widthIn(max = MAX_WIDTH).fillMaxWidth().height(BAR_HEIGHT).padding(horizontal = PAGE_PADDING),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) RoundIconButton(R.drawable.ic_back, "Back", onBack)
            leading()
            val alpha by animateFloatAsState(if (title != null) 1f else 0f, tween(180), label = "title")
            Text(
                title.orEmpty(), Modifier.weight(1f).alpha(alpha),
                style = Theme.title, color = Theme.palette.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            actions()
        }
    }
}

/** A titled group of rows on one card. */
@Composable
fun Group(title: String?, modifier: Modifier = Modifier, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(top = if (title != null) 10.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (title != null) {
            Text(title, Modifier.padding(horizontal = 6.dp).semantics { heading() }, style = Theme.label, color = Theme.secondaryInk)
        }
        Column(Modifier.fillMaxWidth().card().padding(vertical = 4.dp), content = content)
        if (footer != null) Text(footer, Modifier.padding(horizontal = 6.dp), style = Theme.caption, color = Theme.tertiaryInk)
    }
}

/** Between two rows of a group, as wide as their text. */
@Composable
fun RowDivider(start: Dp = 70.dp) =
    Box(Modifier.padding(start = start, end = 16.dp).fillMaxWidth().height(1.dp).background(Theme.hairline))

/** One line of a group: an icon, what it is, and what it is set to. */
@Composable
fun GroupRow(
    @DrawableRes icon: Int?,
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    iconTint: Color = Theme.palette.primary,
    titleColor: Color = Theme.palette.ink,
    onClick: (() -> Unit)? = null,
    showsArrow: Boolean = onClick != null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.semantics(mergeDescendants = true) {})
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) IconTile(icon, size = 40.dp, tint = iconTint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = Theme.title, color = titleColor)
            if (detail != null) Text(detail, style = Theme.caption, color = Theme.secondaryInk)
        }
        trailing()
        if (showsArrow) Icon(painterResource(R.drawable.ic_forward), null, Modifier.size(16.dp), tint = Theme.tertiaryInk)
    }
}

/** Why a page is empty, and what to do. */
@Composable
fun EmptyMessage(@DrawableRes icon: Int, title: String, detail: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier.widthIn(max = 380.dp).fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconTile(icon, size = 72.dp)
        Spacer(Modifier.height(20.dp))
        Text(title, style = Theme.headline, color = Theme.palette.ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(detail, style = Theme.body, color = Theme.secondaryInk, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(22.dp))
            action()
        }
    }
}
