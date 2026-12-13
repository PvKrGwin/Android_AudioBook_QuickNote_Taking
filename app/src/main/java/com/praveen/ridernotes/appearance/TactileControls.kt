package com.praveen.ridernotes.appearance

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val LocalTapFeedbackOutput = staticCompositionLocalOf<TapFeedbackOutput> {
    error("Tap feedback must be provided by the mobile appearance theme")
}

@Composable
internal fun rememberTactileFeedback(playTapSound: Boolean = true): TactileFeedback {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val output = LocalTapFeedbackOutput.current
    val preferences = LocalReadingPreferences.current
    return remember(view, scope, output, preferences, playTapSound) {
        TactileFeedback(scope) {
            val settings = preferences.settings
            output.play(
                view,
                soundEnabled = playTapSound && settings.tapSound,
                vibrationEnabled = settings.tapVibration
            )
        }
    }
}

/** Reuses the control's interaction source, leaving gesture handling to the control itself. */
internal class TactileFeedback(private val scope: CoroutineScope, private val onTap: () -> Unit) {
    val interactionSource = MutableInteractionSource()
    private val sweep = Animatable(1f)
    private var sweepJob: Job? = null
    private var emitStars: () -> Unit = {}

    fun activate(action: () -> Unit) {
        onTap()
        runCatching { emitStars() }
        if (ValueAnimator.areAnimatorsEnabled()) {
            sweepJob?.cancel()
            sweepJob = scope.launch {
                sweep.snapTo(0f)
                sweep.animateTo(1f, tween(durationMillis = 280, easing = LinearEasing))
            }
        }
        action()
    }

    @Composable
    fun motion(shape: Shape, pressedScale: Float = .965f): Modifier {
        val stars = rememberButtonStarEffect(shape)
        SideEffect { emitStars = stars.emit }
        val pressed by interactionSource.collectIsPressedAsState()
        val animate = ValueAnimator.areAnimatorsEnabled()
        val targetScale = if (pressed && animate) pressedScale else 1f
        val pressScale by animateFloatAsState(
            targetValue = targetScale,
            animationSpec = if (targetScale < 1f) tween(65) else spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium
            ),
            label = "Control press"
        )
        val primary = MaterialTheme.colorScheme.primary
        val secondary = MaterialTheme.colorScheme.secondary
        if (!animate) return stars.modifier

        return Modifier.graphicsLayer {
            // A short tap can complete between two frames, so give it a small release dip too.
            val remaining = 1f - sweep.value
            val tapScale = 1f - (1f - pressedScale) * .65f * remaining * remaining
            val scale = minOf(pressScale, tapScale)
            scaleX = scale
            scaleY = scale
        }.drawWithCache {
            val strokeWidth = 1.25.dp.toPx()
            val inset = strokeWidth / 2f
            val innerWidth = size.width - strokeWidth
            val innerHeight = size.height - strokeWidth
            if (innerWidth <= 0f || innerHeight <= 0f) {
                onDrawWithContent { drawContent() }
            } else {
                val outline = shape.createOutline(Size(innerWidth, innerHeight), layoutDirection, this)
                val trailWidth = (innerWidth * .22f).coerceIn(12.dp.toPx(), 54.dp.toPx())
                val stroke = Stroke(strokeWidth)
                onDrawWithContent {
                    drawContent()
                    val position = sweep.value
                    if (position < 1f) {
                        val center = (innerWidth + trailWidth) * position
                        val opacity = .82f * (1f - position)
                        val shine = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                secondary.copy(alpha = opacity * .45f),
                                primary.copy(alpha = opacity),
                                Color.Transparent
                            ),
                            startX = center - trailWidth,
                            endX = center + trailWidth
                        )
                        translate(inset, inset) { drawOutline(outline, brush = shine, style = stroke) }
                    }
                }
            }
        }.then(stars.modifier)
    }
}

@Composable
internal fun TactileButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val feedback = rememberTactileFeedback()
    Button(
        onClick = { feedback.activate(onClick) },
        modifier = modifier.then(feedback.motion(shape)),
        enabled = enabled,
        shape = shape,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = feedback.interactionSource,
        content = content
    )
}

@Composable
internal fun TactileOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    border: BorderStroke? = ButtonDefaults.outlinedButtonBorder(enabled),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val feedback = rememberTactileFeedback()
    OutlinedButton(
        onClick = { feedback.activate(onClick) },
        modifier = modifier.then(feedback.motion(shape)),
        enabled = enabled,
        shape = shape,
        colors = colors,
        border = border,
        contentPadding = contentPadding,
        interactionSource = feedback.interactionSource,
        content = content
    )
}

@Composable
internal fun TactileTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    playTapSound: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val feedback = rememberTactileFeedback(playTapSound)
    TextButton(
        onClick = { feedback.activate(onClick) },
        modifier = modifier.then(feedback.motion(shape)),
        enabled = enabled,
        shape = shape,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = feedback.interactionSource,
        content = content
    )
}

@Composable
internal fun TactileDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    enabled: Boolean = true
) {
    val feedback = rememberTactileFeedback()
    DropdownMenuItem(
        text = text,
        onClick = { feedback.activate(onClick) },
        modifier = modifier.then(feedback.motion(RoundedCornerShape(8.dp), pressedScale = .98f)),
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        enabled = enabled,
        interactionSource = feedback.interactionSource
    )
}

@Composable
internal fun TactileCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: CheckboxColors = CheckboxDefaults.colors()
) {
    val feedback = rememberTactileFeedback()
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange?.let { change ->
            { checkedNow -> feedback.activate { change(checkedNow) } }
        },
        modifier = modifier.then(feedback.motion(CircleShape, pressedScale = .93f)),
        enabled = enabled,
        colors = colors,
        interactionSource = feedback.interactionSource
    )
}

@Composable
internal fun TactileRadioButton(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val feedback = rememberTactileFeedback()
    RadioButton(
        selected = selected,
        onClick = { feedback.activate(onClick) },
        modifier = modifier.then(feedback.motion(CircleShape, pressedScale = .93f)),
        enabled = enabled,
        interactionSource = feedback.interactionSource
    )
}
