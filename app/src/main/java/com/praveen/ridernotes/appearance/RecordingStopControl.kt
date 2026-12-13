package com.praveen.ridernotes.appearance

import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.PI
import kotlin.math.cos

/** A visible manual Stop action; decoration never owns or changes recording state. */
@Composable
internal fun RecordingStopControl(
    recordingInProgress: Boolean,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val progress = rememberRecordingStopShine(recordingInProgress)
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            if (recordingInProgress) "Recording in progress" else "Preparing recording…",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            Modifier.fillMaxWidth().padding(4.dp).drawWithContent {
                // Read the animation only in drawing: frames do not recompose the screen.
                val phase = progress.value
                val breath = (0.5 - 0.5 * cos(phase * 2.0 * PI)).toFloat()
                val radius = 14.dp.toPx()
                val glow = Color(0xFFFF4662)
                if (recordingInProgress) {
                    drawRoundRect(
                        color = glow.copy(alpha = 0.08f + breath * 0.07f),
                        topLeft = Offset(-2.dp.toPx(), -2.dp.toPx()),
                        size = Size(size.width + 4.dp.toPx(), size.height + 4.dp.toPx()),
                        cornerRadius = CornerRadius(radius + 2.dp.toPx()),
                        style = Stroke(4.dp.toPx())
                    )
                    drawRoundRect(
                        color = glow.copy(alpha = 0.20f + breath * 0.18f),
                        cornerRadius = CornerRadius(radius),
                        style = Stroke(2.dp.toPx())
                    )
                }
                drawContent()
                val inset = 1.dp.toPx()
                if (size.width > inset * 2f && size.height > inset * 2f) {
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.22f),
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - inset * 2f, size.height - inset * 2f),
                        cornerRadius = CornerRadius(radius - inset),
                        style = Stroke(1.dp.toPx())
                    )
                    if (recordingInProgress) {
                        val center = (phase * 1.6f - 0.3f) * size.width
                        drawRoundRect(
                            brush = Brush.linearGradient(
                                listOf(Color.Transparent, Color.White.copy(alpha = 0.65f), Color.Transparent),
                                start = Offset(center - size.width * 0.25f, 0f),
                                end = Offset(center + size.width * 0.25f, size.height)
                            ),
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - inset * 2f, size.height - inset * 2f),
                            cornerRadius = CornerRadius(radius - inset),
                            style = Stroke(1.5.dp.toPx())
                        )
                    }
                }
            }
        ) {
            TactileTextButton(
                onClick = onStop,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                    contentDescription = "Stop and save the current recording"
                    stateDescription = if (recordingInProgress) "Recording in progress" else "Preparing recording"
                },
                shape = shape,
                colors = ButtonDefaults.textButtonColors(
                    containerColor = Color(0xFFB31527),
                    contentColor = Color.White
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                playTapSound = false
            ) {
                Box(Modifier.size(10.dp).background(Color.White, RoundedCornerShape(2.dp)))
                Spacer(Modifier.width(8.dp))
                Text("Stop and save", fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** One slow cycle while resumed; background, finishing and reduced motion stop all frames. */
@Composable
private fun rememberRecordingStopShine(active: Boolean): State<Float> {
    val progress = remember { mutableFloatStateOf(0f) }
    LifecycleResumeEffect(active) {
        val animator = if (active && ValueAnimator.areAnimatorsEnabled()) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 2_800L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                interpolator = LinearInterpolator()
                addUpdateListener { current ->
                    if (!ValueAnimator.areAnimatorsEnabled()) {
                        current.removeAllUpdateListeners()
                        current.cancel()
                        progress.floatValue = 0f
                    } else {
                        progress.floatValue = current.animatedFraction
                    }
                }
                start()
            }
        } else null
        onPauseOrDispose {
            animator?.removeAllUpdateListeners()
            animator?.cancel()
            progress.floatValue = 0f
        }
    }
    return progress
}
