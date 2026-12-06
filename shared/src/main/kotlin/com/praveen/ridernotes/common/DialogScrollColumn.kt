package com.praveen.ridernotes.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

internal typealias DialogColumn = @Composable (
    String, Modifier, Arrangement.Vertical, @Composable ColumnScope.() -> Unit
) -> Unit

// Android uses touch scrolling. The desktop provider adds the draggable scrollbar to the same viewport.
internal val LocalDialogScrollColumn = staticCompositionLocalOf<DialogColumn> {
    { _, modifier, arrangement, content ->
        Column(modifier.verticalScroll(rememberScrollState()), arrangement, content = content)
    }
}

@Composable
internal fun DialogScrollColumn(
    label: String,
    modifier: Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit
) {
    LocalDialogScrollColumn.current(label, modifier, verticalArrangement, content)
}
