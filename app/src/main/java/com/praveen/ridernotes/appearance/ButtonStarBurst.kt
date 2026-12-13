package com.praveen.ridernotes.appearance

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Decorative, finite click feedback. It never owns a View, focus, or touch input. */
internal object ButtonStarBurst {
    private val layers = WeakHashMap<View, ButtonStarLayer>()

    /** Snapshot the outline before the click action can scroll, navigate or dismiss its window. */
    fun emit(view: View, borderInWindow: Path, visibleBoundsInWindow: RectF) {
        if (Looper.myLooper() != Looper.getMainLooper() || !ValueAnimator.areAnimatorsEnabled()) return
        if (!view.isAttachedToWindow || !view.isShown || borderInWindow.isEmpty) return
        val host = view.rootView
        val activity = findActivity(view.context) ?: findActivity(host.context)
        if (!host.canShowStars() || !activity.canShowStars()) return

        val location = IntArray(2)
        host.getLocationInWindow(location)
        val border = Path(borderInWindow).apply { offset(-location[0].toFloat(), -location[1].toFloat()) }
        val visible = RectF(visibleBoundsInWindow).apply { offset(-location[0].toFloat(), -location[1].toFloat()) }
        if (!visible.intersect(0f, 0f, host.width.toFloat(), host.height.toFloat())) return
        val particles = createButtonStars(border, visible, host.resources.displayMetrics.density)
        if (particles.isEmpty()) return
        val layer = layerFor(host, activity)
        try {
            layer.add(particles)
        } catch (_: RuntimeException) {
            layer.finish(transfer = false)
        }
    }

    private fun layerFor(host: View, activity: Activity?): ButtonStarLayer {
        layers[host]?.takeUnless { it.finished }?.let { return it }
        return ButtonStarLayer(host, activity, ::forget, ::transfer).also { layer ->
            layers[host] = layer
            try {
                layer.install()
            } catch (error: RuntimeException) {
                layer.finish(transfer = false)
                throw error
            }
        }
    }

    private fun forget(layer: ButtonStarLayer) {
        layer.host?.let { host -> if (layers[host] === layer) layers.remove(host) }
    }

    private fun transfer(activity: Activity, survivors: List<SurvivingButtonBurst>, screenX: Int, screenY: Int) {
        if (!activity.canShowStars() || !ValueAnimator.areAnimatorsEnabled()) return
        val decor = activity.window.decorView
        if (!decor.canShowStars()) return
        val destination = IntArray(2)
        decor.getLocationOnScreen(destination)
        val dx = (screenX - destination[0]).toFloat()
        val dy = (screenY - destination[1]).toFloat()
        val layer = layerFor(decor, activity)
        try {
            survivors.forEach { survivor ->
                layer.add(survivor.particles.map { it.copy(x = it.x + dx, y = it.y + dy) }, survivor.elapsedMs)
            }
        } catch (_: RuntimeException) {
            layer.finish(transfer = false)
        }
    }
}

private data class ButtonStar(
    val x: Float,
    val y: Float,
    val radius: Float,
    val drift: Float,
    val rise: Float,
    val rotation: Float,
    val spin: Float,
    val brightness: Float,
    val fivePoint: Boolean,
    val delayMs: Long,
    val lifetimeMs: Long
)

private data class ButtonBurst(val startedAtMs: Long, val particles: List<ButtonStar>) {
    val endsAtMs: Long = startedAtMs + particles.maxOf { it.delayMs + it.lifetimeMs }
}

private data class SurvivingButtonBurst(val elapsedMs: Long, val particles: List<ButtonStar>)

/** One native clock and drawable per active window, capped at four small bursts. */
private class ButtonStarLayer(
    host: View,
    activity: Activity?,
    private val onFinished: (ButtonStarLayer) -> Unit,
    private val onTransfer: (Activity, List<SurvivingButtonBurst>, Int, Int) -> Unit
) : Drawable(), View.OnAttachStateChangeListener {
    private val hostReference = WeakReference(host)
    private val activityReference = WeakReference(activity)
    private val lifecycleReference = WeakReference((activity as? LifecycleOwner)?.lifecycle)
    val host: View? get() = hostReference.get()
    var finished = false
        private set
    private val bursts = ArrayList<ButtonBurst>(MAX_BURSTS)
    private val screenOrigin = IntArray(2)
    private var timelineMs = 0L
    private var drawableAlpha = 255
    private var installed = false

    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFBB831B.toInt() }
    private val gold = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFDF8B.toInt() }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFF8DF.toInt() }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f, 0xFFFFCE6B.toInt(), 0x00FFCE6B, Shader.TileMode.CLAMP)
    }
    private val fourPoint = buttonStarPath(4, .20f)
    private val fivePoint = buttonStarPath(5, .43f)
    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = finish(transfer = false)
        override fun onDestroy(owner: LifecycleOwner) = finish(transfer = false)
    }
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        interpolator = LinearInterpolator()
        addUpdateListener { animation ->
            if (finished) return@addUpdateListener
            val currentHost = hostReference.get()
            if (!ValueAnimator.areAnimatorsEnabled() || !activityReference.get().canShowStars()) {
                finish(transfer = false)
            } else if (currentHost == null || !currentHost.canShowStars()) {
                finish(transfer = true)
            } else {
                // Native play time includes the system's animation-duration scale.
                timelineMs = animation.currentPlayTime.coerceAtLeast(timelineMs)
                updateHostGeometry(currentHost)
                bursts.removeAll { timelineMs >= it.endsAtMs }
                if (bursts.isEmpty()) finish(transfer = false) else invalidateSelf()
            }
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) = finish(transfer = false)
        })
    }

    fun install() {
        val currentHost = host ?: return
        updateHostGeometry(currentHost)
        installed = true
        currentHost.overlay.add(this)
        currentHost.addOnAttachStateChangeListener(this)
        lifecycleReference.get()?.addObserver(lifecycleObserver)
    }

    fun add(particles: List<ButtonStar>, elapsedMs: Long = 0L) {
        if (finished || particles.isEmpty()) return
        host?.let(::updateHostGeometry)
        val remaining = particles.filter { elapsedMs < it.delayMs + it.lifetimeMs }
        if (remaining.isEmpty()) return
        if (bursts.size >= MAX_BURSTS) bursts.removeAt(0)
        bursts += ButtonBurst(timelineMs - elapsedMs, remaining)
        // Extending this finite clock does not restart the particles already in flight.
        animator.duration = bursts.maxOf { it.endsAtMs }.coerceAtLeast(timelineMs + 1L)
        invalidateSelf()
        if (!animator.isStarted) animator.start()
    }

    private fun updateHostGeometry(currentHost: View) {
        setBounds(0, 0, currentHost.width, currentHost.height)
        currentHost.getLocationOnScreen(screenOrigin)
    }

    fun finish(transfer: Boolean) {
        if (finished) return
        finished = true
        val currentHost = host
        val activity = activityReference.get()
        val destination = activity?.window?.decorView
        val survivors = if (transfer && currentHost !== destination && activity.canShowStars() &&
            destination?.canShowStars() == true && ValueAnimator.areAnimatorsEnabled()) {
            bursts.mapNotNull { burst ->
                val elapsed = (timelineMs - burst.startedAtMs).coerceAtLeast(0L)
                val active = burst.particles.filter { elapsed < it.delayMs + it.lifetimeMs }
                if (active.isEmpty()) null else SurvivingButtonBurst(elapsed, active)
            }
        } else emptyList()
        // Cancel emits end callbacks; detach all callbacks first so cleanup is idempotent.
        animator.removeAllUpdateListeners()
        animator.removeAllListeners()
        animator.cancel()
        lifecycleReference.get()?.removeObserver(lifecycleObserver)
        currentHost?.removeOnAttachStateChangeListener(this)
        if (installed) currentHost?.overlay?.remove(this)
        installed = false
        bursts.clear()
        onFinished(this)
        // Transfer only after removing the old drawable: never display two copies.
        if (activity != null && survivors.isNotEmpty()) {
            runCatching { onTransfer(activity, survivors, screenOrigin[0], screenOrigin[1]) }
        }
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = finish(transfer = true)

    override fun draw(canvas: Canvas) {
        if (finished || drawableAlpha == 0) return
        bursts.forEach { burst ->
            val elapsed = timelineMs - burst.startedAtMs
            burst.particles.forEach starLoop@{ star ->
                val age = (elapsed - star.delayMs).toFloat() / star.lifetimeMs
                if (age <= 0f || age >= 1f) return@starLoop
                val alpha = smoothButtonPhase(age, 0f, .14f) *
                    (1f - smoothButtonPhase(age, .42f, 1f)) * star.brightness * drawableAlpha / 255f
                if (alpha <= 0f) return@starLoop
                val rise = 1f - (1f - age).pow(1.7f)
                val x = star.x + star.drift * age
                val y = star.y - star.rise * rise
                val radius = star.radius * (.72f + .28f * smoothButtonPhase(age, 0f, .20f)) * (1f - .12f * age)
                drawStar(canvas, x, y, radius, alpha, star.rotation + star.spin * age, star.fivePoint)
            }
        }
    }

    private fun drawStar(canvas: Canvas, x: Float, y: Float, radius: Float, alpha: Float, rotation: Float, five: Boolean) {
        val save = canvas.save()
        canvas.translate(x, y)
        val glowSave = canvas.save()
        canvas.scale(radius * 4f, radius * 4f)
        glow.alpha = (alpha * .19f * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawCircle(0f, 0f, 1f, glow)
        canvas.restoreToCount(glowSave)
        canvas.rotate(rotation)
        val shape = if (five) fivePoint else fourPoint
        val edgeSave = canvas.save()
        canvas.scale(radius * 1.16f, radius * 1.16f)
        edge.alpha = (alpha * .45f * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawPath(shape, edge)
        canvas.restoreToCount(edgeSave)
        canvas.scale(radius, radius)
        gold.alpha = (alpha * 255f).roundToInt().coerceIn(0, 255)
        core.alpha = (alpha * .9f * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawPath(shape, gold)
        canvas.drawCircle(0f, 0f, .18f, core)
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        edge.colorFilter = colorFilter
        gold.colorFilter = colorFilter
        core.colorFilter = colorFilter
        glow.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val MAX_BURSTS = 4
    }
}

private fun createButtonStars(border: Path, visible: RectF, density: Float): List<ButtonStar> {
    val measure = PathMeasure(border, true)
    val length = measure.length
    if (!length.isFinite() || length <= 0f || !density.isFinite() || density <= 0f) return emptyList()
    val count = (length / (28f * density)).roundToInt().coerceIn(8, 14)
    val random = Random(Random.nextLong())
    val phase = random.nextFloat()
    val position = FloatArray(2)
    val tangent = FloatArray(2)
    val epsilon = .5f * density
    return List(count) { index ->
        val fraction = ((index + random.between(.2f, .8f)) / count + phase) % 1f
        if (!measure.getPosTan(length * fraction, position, tangent) ||
            position[0] < visible.left - epsilon || position[0] > visible.right + epsilon ||
            position[1] < visible.top - epsilon || position[1] > visible.bottom + epsilon) return@List null
        ButtonStar(
            x = position[0], y = position[1],
            radius = random.between(1.7f, 3.2f) * density,
            drift = random.between(-15f, 15f) * density,
            rise = random.between(28f, 54f) * density,
            rotation = random.between(-35f, 35f),
            spin = random.between(-24f, 24f),
            brightness = random.between(.68f, .94f),
            fivePoint = index % 3 == 0,
            delayMs = if (index == 0) 0L else random.nextLong(0L, 76L),
            lifetimeMs = random.nextLong(650L, 776L)
        )
    }.filterNotNull()
}

private fun buttonStarPath(points: Int, innerRadius: Float): Path = Path().apply {
    repeat(points * 2) { index ->
        val angle = -PI / 2 + index * PI / points
        val radius = if (index % 2 == 0) 1f else innerRadius
        val x = cos(angle).toFloat() * radius
        val y = sin(angle).toFloat() * radius
        if (index == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

private fun smoothButtonPhase(value: Float, start: Float, end: Float): Float {
    val t = ((value - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun Random.between(start: Float, end: Float): Float = start + nextFloat() * (end - start)

private fun View.canShowStars(): Boolean = isAttachedToWindow && isShown &&
    windowVisibility == View.VISIBLE && width > 0 && height > 0

private fun Activity?.canShowStars(): Boolean {
    if (this == null) return true
    if (isFinishing || isDestroyed || !window.decorView.canShowStars()) return false
    return (this as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
}

private fun findActivity(context: Context): Activity? {
    var current = context
    val visited = HashSet<Context>()
    while (visited.add(current)) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext ?: return null
    }
    return null
}
