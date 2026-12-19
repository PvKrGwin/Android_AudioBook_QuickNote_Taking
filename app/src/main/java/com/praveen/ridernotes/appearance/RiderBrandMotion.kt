package com.praveen.ridernotes.appearance

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.praveen.ridernotes.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

internal const val OpeningDurationMs = 5_200
internal const val HomeLogoDurationMs = 2_800

/** Start after 120 ms of consecutive frames. A layout or bitmap upload that
 * misses a frame restarts the stable interval. Also accommodate low refresh rates. */
internal class StartupFrames {
    private var first = -1L
    private var stableSince = -1L
    private var previous = -1L

    fun accept(frameNs: Long): Boolean {
        if (first < 0L) first = frameNs
        if (previous < 0L || frameNs - previous > 40_000_000L) stableSince = frameNs
        previous = frameNs
        return frameNs - stableSince >= 120_000_000L || frameNs - first >= 850_000_000L
    }
}

internal fun entranceProgress(clock: Float, durationMs: Int) =
    (clock * OpeningDurationMs / durationMs).coerceIn(0f, 1f)

/** One timeline for every visible part of the opening. Derived states stop
 * invalidating the shorter animations once they reach their final positions. */
internal class RiderEntrance(val stars: State<Float>, val loading: State<Float?>) {
    val header = derivedStateOf(structuralEqualityPolicy()) { entranceProgress(stars.value, 3_000) }
    val logo = derivedStateOf(structuralEqualityPolicy()) { entranceProgress(stars.value, HomeLogoDurationMs) }
}

internal fun nextHomeLogoVisit(visit: Int, fromTab: Int, toTab: Int): Int =
    if (toTab == 0 && fromTab != 0) visit + 1 else visit

/** Launching on Home shares the opening clock. Later visits always start at
 * frame zero, even when the opening is still running on another tab. */
@Composable
internal fun rememberHomeLogoProgress(opening: State<Float>, visit: Int): State<Float> {
    if (visit == 0) return opening
    val owner = LocalLifecycleOwner.current
    val progress = remember(visit) { Animatable(if (ValueAnimator.areAnimatorsEnabled()) 0f else 1f) }
    LaunchedEffect(owner, progress) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (progress.value >= 1f) return@repeatOnLifecycle
            try {
                if (ValueAnimator.areAnimatorsEnabled()) {
                    progress.animateTo(1f, tween(HomeLogoDurationMs, easing = LinearEasing))
                }
            } finally {
                // A pause settles this visit. Returning from the background cannot restart it.
                withContext(NonCancellable) { progress.snapTo(1f) }
            }
        }
    }
    return progress.asState()
}

/** Claim once, before waiting for data. Leaving the foreground at any point
 * settles the artwork and cancels the optional audio, including during preparation. */
@Composable
internal fun rememberBrandEntrance(
    alreadyPlayed: Boolean,
    onStarted: () -> Unit,
    dataReady: Boolean,
    loadFailed: Boolean,
    scan: LaunchScan,
    startupMusicEnabled: Boolean
): RiderEntrance {
    val owner = LocalLifecycleOwner.current
    val progress = remember {
        Animatable(if (alreadyPlayed || !ValueAnimator.areAnimatorsEnabled()) 1f else 0f)
    }
    val loading = remember { mutableStateOf<Float?>(if (alreadyPlayed) null else 0f) }
    val onStart by rememberUpdatedState(onStarted)
    val musicEnabled by rememberUpdatedState(startupMusicEnabled)
    val notesReady by rememberUpdatedState(dataReady)
    val failed by rememberUpdatedState(loadFailed)
    val artwork by rememberUpdatedState(LocalStartupArtworkReady.current)
    val window = LocalWindowInfo.current
    val app = LocalContext.current.applicationContext
    // Deliberately not keyed by alreadyPlayed: claiming the entrance must not cancel its tween.
    LaunchedEffect(owner, progress) {
        var claimed = alreadyPlayed
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!claimed) {
                claimed = true
                onStart()
                try {
                    // Measure from the first rendered frame, in parallel with the IO reader.
                    // The timeout for the decorative opening must never cut a real scan short.
                    val startNs = withFrameNanos { it }
                    while (true) {
                        val elapsedMs = (withFrameNanos { it } - startNs) / 1_000_000L
                        if (failed) return@repeatOnLifecycle
                        val fill = scan.fill(elapsedMs, notesReady, artwork.value)
                        loading.value = fill
                        if (fill >= 1f) break
                    }
                    // Present the full pipe for a frame before releasing its bottom inset.
                    withFrameNanos { }
                    loading.value = null
                    if (!ValueAnimator.areAnimatorsEnabled()) return@repeatOnLifecycle
                    fun ready() = notesReady && artwork.value && window.isWindowFocused
                    // This holds only the decoration. No network request, modal
                    // splash, recording control or navigation waits on this clock.
                    val settled = withTimeoutOrNull(10_000L) {
                        do {
                            snapshotFlow { ready() }.first { it }
                            val frames = StartupFrames()
                            while (ready() && !frames.accept(withFrameNanos { it })) Unit
                        } while (!ready())
                        true
                    }
                    if (settled != true || !ValueAnimator.areAnimatorsEnabled()) return@repeatOnLifecycle
                    if (musicEnabled) {
                        val begin = CompletableDeferred<Unit>()
                        launch {
                            try {
                                playRiderStartupMusic(app,
                                    enabled = { musicEnabled && ready() && ValueAnimator.areAnimatorsEnabled() },
                                    onFirstNote = { begin.complete(Unit) })
                            } finally {
                                // Muted, unavailable or interrupted audio still allows a silent entrance.
                                begin.complete(Unit)
                            }
                        }
                        begin.await()
                    }
                    if (ready() && ValueAnimator.areAnimatorsEnabled())
                        progress.animateTo(1f, tween(OpeningDurationMs, easing = LinearEasing))
                } finally {
                    loading.value = null
                    withContext(NonCancellable) { progress.snapTo(1f) }
                }
            }
        }
    }
    return remember(progress) { RiderEntrance(progress.asState(), loading) }
}

/** Decorative drawing stays above the app surface and below Android dialog windows. */
@Composable
internal fun RiderOpeningScaffold(
    entrance: RiderEntrance,
    content: @Composable (PaddingValues) -> Unit
) {
    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = { LaunchLoadingBar(entrance.loading) },
            content = content
        )
        GoldenStarFlourish(entrance.stars, Modifier.matchParentSize())
    }
}

/** The moving foreground blends into the exact existing logo, which is the final still. */
@Composable
internal fun RiderArrivalLogo(
    progress: State<Float>,
    modifier: Modifier = Modifier
) {
    val moving by remember(progress) { derivedStateOf { progress.value < 1f } }
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(170.dp)
                .semantics(mergeDescendants = true) { contentDescription = "Rider Notes logo" }
                .clip(RoundedCornerShape(34.dp))
        ) {
            if (moving) {
                Canvas(Modifier.fillMaxSize()) { drawArrivalStage(progress.value) }
                Image(
                    painterResource(R.drawable.rider_notes_mascot_motion),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        val t = progress.value
                        val arrival = easeOutCubic(phase(t, .04f, .52f))
                        val settling = phase(t, .48f, .70f)
                        val bounce = sin(settling * PI * 2).toFloat() *
                            exp(-4f * settling) * (1f - settling)
                        translationX = size.width * (-.60f * (1f - arrival))
                        translationY = size.height * (.035f * (1f - arrival) - .022f * bounce)
                        rotationZ = -5f * (1f - arrival) + 2.4f * bounce
                        scaleX = .96f + .04f * arrival
                        scaleY = scaleX
                        alpha = phase(t, .03f, .15f) * (1f - phase(t, .71f, .86f))
                    }
                )
                Canvas(Modifier.fillMaxSize()) { drawWheelGlints(progress.value) }
            }
            Image(
                painterResource(R.drawable.rider_notes_logo),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    alpha = smoothPhase(progress.value, .71f, .86f)
                }
            )
            if (moving) {
                Canvas(Modifier.fillMaxSize()) { drawArrivalFinish(progress.value) }
            }
        }
    }
}

private fun DrawScope.drawArrivalStage(t: Float) {
    val u = size.minDimension
    val visibility = 1f - smoothPhase(t, .72f, .87f)
    drawRoundRect(
        Brush.linearGradient(listOf(Color(0xFF075C60), Color(0xFF003B42), Color(0xFF012A32))),
        cornerRadius = CornerRadius(u * .20f), alpha = visibility
    )
    // A restrained halo makes the entrance read like the original teal-and-gold artwork.
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFFFFD56D).copy(alpha = .30f * visibility), Color.Transparent),
            center = Offset(u * .58f, u * .32f), radius = u * .53f
        ),
        radius = u * .53f, center = Offset(u * .58f, u * .32f)
    )
    drawRoundRect(
        color = Color(0xFFE7BA64).copy(alpha = .30f * visibility),
        topLeft = Offset(u * .018f, u * .018f),
        size = Size(u * .964f, u * .964f),
        cornerRadius = CornerRadius(u * .19f), style = Stroke(u * .004f)
    )
    val arrival = easeOutCubic(phase(t, .04f, .52f))
    val travelling = phase(t, .04f, .14f) * (1f - phase(t, .45f, .68f))
    val rearX = u * (.38f - .60f * (1f - arrival))
    val groundY = u * .77f
    // Warm speed ribbons taper behind the scooter; all geometry stays inside the logo bounds.
    repeat(3) { index ->
        val y = groundY - u * (.038f + index * .035f)
        val path = Path().apply {
            moveTo(rearX - u * .35f, y + u * .04f)
            cubicTo(rearX - u * .25f, y - u * .025f,
                rearX - u * .08f, y + u * .025f, rearX, y)
        }
        drawPath(path, Color(0xFFFFCE68).copy(alpha = travelling * (.38f - .08f * index)),
            style = Stroke(u * (.008f - index * .0015f), cap = StrokeCap.Round))
    }
    repeat(16) { i ->
        val birth = .08f + i * .019f
        val age = phase(t, birth, birth + .26f)
        if (t >= birth && age < 1f) {
            val bornX = .38f - .60f * (1f - easeOutCubic(phase(birth, .04f, .52f)))
            val x = u * (bornX - .12f * age)
            val y = u * (.74f - (i % 3) * .026f - .16f * age)
            val radius = u * (.005f + .032f * age)
            val alpha = sin(age * PI).toFloat() * .28f * visibility
            drawCircle(
                Brush.radialGradient(listOf(Color(0xFFFFD998).copy(alpha = alpha), Color.Transparent),
                    center = Offset(x, y), radius = radius),
                radius, Offset(x, y)
            )
        }
    }
    // Contact shadow lands with the rider, then disappears into the original snapshot.
    drawOval(
        Color.Black.copy(alpha = .22f * arrival * visibility),
        topLeft = Offset(u * (.29f - .60f * (1f - arrival)), u * .755f),
        size = Size(u * .56f, u * .065f)
    )
}

private fun DrawScope.drawWheelGlints(t: Float) {
    val travel = easeOutCubic(phase(t, .04f, .52f))
    val alpha = phase(t, .12f, .22f) * (1f - phase(t, .46f, .65f)) * .42f
    if (alpha <= 0f) return
    val u = size.minDimension
    // A single short highlight on each rim suggests rotation without distorting the illustration.
    for ((x, y, radius) in listOf(Triple(.44f, .685f, .040f), Triple(.77f, .713f, .062f))) {
        val cx = u * (x - .60f * (1f - travel))
        val cy = u * y
        drawArc(
            Color(0xFFFFE6A2).copy(alpha = alpha),
            startAngle = t * 1_800f, sweepAngle = 95f, useCenter = false,
            topLeft = Offset(cx - radius * u, cy - radius * u),
            size = Size(radius * u * 2, radius * u * 2),
            style = Stroke(u * .006f, cap = StrokeCap.Round)
        )
    }
}

private fun DrawScope.drawArrivalFinish(t: Float) {
    val u = size.minDimension
    val reveal = phase(t, .79f, 1f)
    val envelope = sin(reveal * PI).toFloat().coerceAtLeast(0f)
    if (envelope <= 0f) return
    // One diagonal light pass and a few small glints, then an exact stationary logo.
    val x = u * (-.5f + 2f * reveal)
    drawRect(
        Brush.linearGradient(
            listOf(Color.Transparent, Color(0xFFFFF3CC).copy(alpha = .17f * envelope), Color.Transparent),
            start = Offset(x - u * .18f, 0f), end = Offset(x + u * .18f, u)
        )
    )
    for ((index, point) in listOf(Offset(.23f, .16f), Offset(.85f, .43f), Offset(.20f, .83f)).withIndex()) {
        val twinkle = sin((reveal * 1.1f - index * .12f).coerceIn(0f, 1f) * PI)
            .toFloat().coerceAtLeast(0f) * envelope
        val center = Offset(u * point.x, u * point.y)
        val r = u * .023f * twinkle
        val color = Color(0xFFFFF1C4).copy(alpha = twinkle * .85f)
        drawLine(color, center - Offset(r, 0f), center + Offset(r, 0f), u * .003f,
            cap = StrokeCap.Round)
        drawLine(color, center - Offset(0f, r), center + Offset(0f, r), u * .003f,
            cap = StrokeCap.Round)
        drawCircle(color, u * .004f * twinkle, center)
    }
}

private fun phase(t: Float, start: Float, end: Float): Float =
    ((t - start) / (end - start)).coerceIn(0f, 1f)

private fun smoothPhase(t: Float, start: Float, end: Float): Float {
    val p = phase(t, start, end)
    return p * p * (3f - 2f * p)
}

private fun easeOutCubic(p: Float): Float {
    val inverse = 1f - p
    return 1f - inverse * inverse * inverse
}
