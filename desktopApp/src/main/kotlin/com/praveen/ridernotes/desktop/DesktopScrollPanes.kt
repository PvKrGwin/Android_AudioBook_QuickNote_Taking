package com.praveen.ridernotes.desktop

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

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
    unhoverColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f),
    hoverColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
)
