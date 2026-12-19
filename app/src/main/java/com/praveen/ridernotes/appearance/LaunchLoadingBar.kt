package com.praveen.ridernotes.appearance

import android.animation.ValueAnimator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private const val MinimumLaunchMs = 2_500L

/** One serial IO reader publishes counts. The UI samples them once per frame,
 * without queuing a recomposition for every file or restarting on a stale scan. */
internal class LaunchScan {
    @Volatile private var readFraction = 0f
    private var shown = 0f

    fun fileRead(done: Int, total: Int) {
        if (total > 0) readFraction = maxOf(readFraction, done.coerceIn(0, total).toFloat() / total)
    }

    fun fill(elapsedMs: Long, notesReady: Boolean, artworkReady: Boolean): Float {
        val timed = elapsedMs.coerceIn(0L, MinimumLaunchMs).toFloat() / MinimumLaunchMs
        // Milestone estimate. Reading the last file still leaves sorting, queue
        // counts and publishing a current (non-superseded) result on the UI thread.
        val work = if (notesReady && artworkReady) 1f else
            .06f + (if (artworkReady) .10f else 0f) + (if (notesReady) .76f else .70f * readFraction)
        shown = maxOf(shown, minOf(timed, work))
        return shown
    }
}

@Composable
internal fun LaunchLoadingBar(progress: State<Float?>) {
    val visible by remember(progress) {
        derivedStateOf(structuralEqualityPolicy()) { progress.value != null }
    }
    if (!visible) return
    val motion = remember { ValueAnimator.areAnimatorsEnabled() }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    Box(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(horizontal = 16.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Spacer(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().height(56.dp)
                .semantics {
                    contentDescription = "Loading Rider Notes"
                    progressBarRangeInfo = ProgressBarRangeInfo(progress.value ?: 1f, 0f..1f)
                }
                .drawWithCache {
                    val u = minOf(1.05.dp.toPx(), size.width / 100f)
                    val start = Offset(45f * u, size.height * .74f)
                    val end = Offset(size.width - 23f * u, start.y)
                    val corners = CornerRadius(18f * u)
                    val panel = Brush.verticalGradient(
                        if (dark) listOf(Color(0xF41A3441), Color(0xFA081E2C))
                        else listOf(Color(0xFAFFF9E9), Color(0xF4DAF1EB))
                    )
                    val paint = Brush.horizontalGradient(
                        listOf(Color(0xFF11B3A1), Color(0xFF6DF1CB), Color(0xFFFFCF65)),
                        startX = start.x, endX = end.x
                    )
                    val rim = if (dark) Color(0x886D999E) else Color(0x99926B2C)
                    val gleam = Offset(0f, -1.6f * u)
                    onDrawBehind {
                        val fraction = progress.value ?: 1f
                        val p = if (motion) fraction else (fraction * 10).toInt() / 10f
                        val tip = Offset(start.x + (end.x - start.x) * p, start.y)
                        drawRoundRect(panel, cornerRadius = corners)
                        drawRoundRect(rim, cornerRadius = corners, style = Stroke(.8f * u))
                        drawLine(rim, start, end, 10f * u, StrokeCap.Round)
                        drawLine(Color(0xFF0C242E), start, end, 8f * u, StrokeCap.Round)
                        if (p > 0f) {
                            drawLine(paint, start, tip, 7f * u, StrokeCap.Round)
                            drawLine(Color(0x8CFFFFE8), start + gleam, tip + gleam, 1f * u, StrokeCap.Round)
                            drawCircle(Color(0xFFFFE6A1), 3.5f * u, tip)
                            drawCircle(Color.White, 1.6f * u, tip)
                        }
                        // The front tyre touches the leading edge. Roll by distance
                        // so the wheels also stop when the reader is waiting.
                        val axle = if (motion) tip.x else start.x
                        val top = start.y - 28.2f * u
                        val lamp = Offset(axle - .6f * u, top + 6.5f * u)
                        drawCircle(Color(0x20FFCC5C), 6f * u, lamp)
                        drawCircle(Color(0x48FFCC5C), 3.7f * u, lamp)
                        drawSignatureScooter(axle - 35f * u, top, u, (axle - start.x) / (5.2f * u), 1f)
                    }
                }
        )
    }
}
