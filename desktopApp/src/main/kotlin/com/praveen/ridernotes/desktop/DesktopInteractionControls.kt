package com.praveen.ridernotes.desktop

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun Modifier.desktopPressFeedback(interactionSource: MutableInteractionSource): Modifier =
    desktopPressFeedback(interactionSource) { 1f }

@Composable
private fun Modifier.desktopPressFeedback(
    interactionSource: MutableInteractionSource,
    activationProgress: () -> Float
): Modifier {
    if (!LocalDesktopMotionFeedback.current) return this
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) .97f else 1f,
        animationSpec = tween(if (pressed) 70 else 120),
        label = "Desktop control press"
    )
    // Scale only the drawing so the pointer and keyboard hit targets stay the same size.
    return drawWithContent {
        val activationScale = 1f - .017f * (1f - activationProgress())
        scale(minOf(pressScale, activationScale)) { this@drawWithContent.drawContent() }
    }
}

private class DesktopButtonFeedback(private val scope: CoroutineScope, private val motionEnabled: Boolean) {
    val interactionSource = MutableInteractionSource()
    private val shimmer = Animatable(1f)
    private var shimmerJob: Job? = null

    fun activate(playSound: Boolean, action: () -> Unit) {
        if (playSound) DesktopInteractionSounds.playClick()
        if (motionEnabled) {
            shimmerJob?.cancel()
            shimmerJob = scope.launch {
                shimmer.snapTo(0f)
                shimmer.animateTo(1f, tween(220, easing = LinearEasing))
            }
        }
        action()
    }

    @Composable
    fun modifier(modifier: Modifier, shape: Shape): Modifier {
        if (!motionEnabled) return modifier
        val glow = lerp(MaterialTheme.colorScheme.primary, Color.White, .38f)
        return modifier.desktopPressFeedback(interactionSource) { shimmer.value }.drawWithCache {
            val inset = 1.5.dp.toPx()
            val innerWidth = size.width - 2 * inset
            val innerHeight = size.height - 2 * inset
            if (innerWidth <= 0f || innerHeight <= 0f) {
                onDrawWithContent { drawContent() }
            } else {
                val outline = shape.createOutline(Size(innerWidth, innerHeight), layoutDirection, this)
                val trail = minOf(innerWidth * .32f, 35.dp.toPx())
                val stroke = Stroke(1.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    val progress = shimmer.value
                    if (progress < 1f) {
                        val center = (innerWidth + 2 * trail) * progress - trail
                        val brush = Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, glow.copy(alpha = .56f * (1f - progress)), Color.Transparent),
                            startX = center - trail,
                            endX = center + trail
                        )
                        translate(inset, inset) { drawOutline(outline, brush, style = stroke) }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberDesktopButtonFeedback(): DesktopButtonFeedback {
    val scope = rememberCoroutineScope()
    val motionEnabled = LocalDesktopMotionFeedback.current
    return remember(scope, motionEnabled) { DesktopButtonFeedback(scope, motionEnabled) }
}

@Composable
internal fun DesktopButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    playSound: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val feedback = rememberDesktopButtonFeedback()
    Button(
        onClick = { feedback.activate(playSound, onClick) },
        modifier = feedback.modifier(modifier, ButtonDefaults.shape),
        enabled = enabled,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = feedback.interactionSource,
        content = content
    )
}

@Composable
internal fun DesktopOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    playSound: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val feedback = rememberDesktopButtonFeedback()
    OutlinedButton(
        onClick = { feedback.activate(playSound, onClick) },
        modifier = feedback.modifier(modifier, ButtonDefaults.shape),
        enabled = enabled,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = feedback.interactionSource,
        content = content
    )
}

@Composable
internal fun DesktopTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    playSound: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val feedback = rememberDesktopButtonFeedback()
    TextButton(
        onClick = { feedback.activate(playSound, onClick) },
        modifier = feedback.modifier(modifier, ButtonDefaults.shape),
        enabled = enabled,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = feedback.interactionSource,
        content = content
    )
}

@Composable
internal fun DesktopDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    playSound: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    DropdownMenuItem(
        text = text,
        onClick = {
            if (playSound) DesktopInteractionSounds.playClick()
            onClick()
        },
        modifier = modifier.desktopPressFeedback(interactionSource),
        enabled = enabled,
        interactionSource = interactionSource
    )
}

@Composable
internal fun DesktopCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    playSound: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange?.let { change ->
            { checkedNow ->
                if (playSound) DesktopInteractionSounds.playClick()
                change(checkedNow)
            }
        },
        modifier = modifier.desktopPressFeedback(interactionSource),
        enabled = enabled,
        interactionSource = interactionSource
    )
}

@Composable
internal fun DesktopRadioButton(
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    playSound: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    RadioButton(
        selected = selected,
        onClick = onClick?.let { action ->
            {
                if (playSound) DesktopInteractionSounds.playClick()
                action()
            }
        },
        modifier = modifier.desktopPressFeedback(interactionSource),
        enabled = enabled,
        interactionSource = interactionSource
    )
}
