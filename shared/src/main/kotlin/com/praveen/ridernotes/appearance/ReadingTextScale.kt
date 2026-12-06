package com.praveen.ridernotes.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** Scales text throughout one reading view, including its line heights and rich-text spans. */
@Composable
internal fun ReadingTextScale(factor: Float, content: @Composable () -> Unit) {
    val device = LocalDensity.current
    val readingDensity = remember(device, factor) {
        if (factor == 1f) device else Density(device.density, device.fontScale * factor)
    }
    CompositionLocalProvider(LocalDensity provides readingDensity, content = content)
}
