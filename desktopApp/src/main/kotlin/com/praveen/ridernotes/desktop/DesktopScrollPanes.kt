package com.praveen.ridernotes.desktop

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp

@Composable
internal fun DesktopScrollRow(
    label: String,
    modifier: Modifier = Modifier,
    state: ScrollState = rememberScrollState(),
    minimumWidth: Dp = Dp.Unspecified,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable RowScope.() -> Unit
) {
    Column(modifier.fillMaxWidth()) {
        // Weighted header fields need a finite row width even when the viewport is narrow.
        val rowWidth = if (minimumWidth == Dp.Unspecified) Modifier
            else Modifier.width(minimumWidth * LocalDensity.current.fontScale.coerceAtLeast(1f))
        Row(Modifier.fillMaxWidth().horizontalScroll(state).then(rowWidth), horizontalArrangement, verticalAlignment, content)
        if (state.canScrollBackward || state.canScrollForward) {
            HorizontalScrollbar(
                adapter = rememberScrollbarAdapter(state),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                style = desktopScrollbarStyle()
            )
        }
    }
}

@Composable
internal fun DesktopSplitPane(sidebarWidth: Dp, content: @Composable RowScope.(Dp) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val visibleWidth = minOf(sidebarWidth, maxWidth - minOf(280.dp, maxWidth * .55f))
        Row(Modifier.fillMaxSize()) { content(visibleWidth) }
    }
}

@Composable
internal fun DesktopOverflowMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    itemCount: Int,
    content: @Composable ColumnScope.() -> Unit
) {
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val available = with(LocalDensity.current) { (windowHeight.toDp() / 2 - 48.dp).coerceAtLeast(72.dp) }
    val paneHeight = minOf(available, 48.dp * itemCount)
    DropdownMenu(expanded, onDismissRequest) {
        DesktopScrollColumn("More menu scrollbar", Modifier.size(260.dp, paneHeight), content = content)
    }
}

@Composable
internal fun DesktopFormDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    AlertDialog(onDismissRequest = onDismissRequest, title = title,
        text = {
            DesktopScrollColumn("Dialog content scrollbar", Modifier.heightIn(max = 480.dp)) { text() }
        },
        confirmButton = confirmButton, dismissButton = dismissButton)
}

@Composable
internal fun DesktopScrollColumn(
    label: String,
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    state: ScrollState = rememberScrollState(),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit
) {
    DesktopScrollViewport(
        modifier,
        label,
        state.canScrollBackward || state.canScrollForward,
        scrollbar = {
            VerticalScrollbar(adapter = rememberScrollbarAdapter(state), modifier = it, style = desktopScrollbarStyle())
        }
    ) { viewport ->
        Column(viewport.verticalScroll(state).then(contentModifier), verticalArrangement, content = content)
    }
}

@Composable
internal fun DesktopLazyColumn(
    label: String,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyListScope.() -> Unit
) {
    DesktopScrollViewport(
        modifier,
        label,
        state.canScrollBackward || state.canScrollForward,
        scrollbar = {
            VerticalScrollbar(adapter = rememberScrollbarAdapter(state), modifier = it, style = desktopScrollbarStyle())
        }
    ) { viewport ->
        LazyColumn(viewport, state = state, verticalArrangement = verticalArrangement, content = content)
    }
}

@Composable
private fun DesktopScrollViewport(
    modifier: Modifier,
    label: String,
    overflows: Boolean,
    scrollbar: @Composable (Modifier) -> Unit,
    content: @Composable (Modifier) -> Unit
) {
    Box(modifier) {
        content(Modifier.fillMaxWidth().padding(end = 14.dp))
        if (overflows) {
            scrollbar(
                Modifier.matchParentSize()
                    .wrapContentWidth(Alignment.End)
                    .semantics { contentDescription = label }
            )
        }
    }
}

@Composable
private fun desktopScrollbarStyle() = LocalScrollbarStyle.current.copy(
    thickness = 10.dp,
    minimalHeight = 28.dp,
    unhoverColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
    hoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.94f)
)
