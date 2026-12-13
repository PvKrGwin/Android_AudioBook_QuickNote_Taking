package com.praveen.ridernotes.cloud

import java.util.Locale

internal data class CloudUploadTimingScope(val primaryUri: String?, val secondaryUri: String?)

/** A late worker report must never be shown for a different configured folder pair. */
internal data class ScopedUploadTiming(val scope: CloudUploadTimingScope, val summary: String) {
    fun visibleFor(current: CloudUploadTimingScope): String? = summary.takeIf { scope == current }
}

/** Elapsed times for one manual upload; provider readback stays visible separately from sending. */
class CloudUploadTimings(
    private val clockMs: () -> Long,
    private val onPhase: (Phase) -> Unit = {}
) {
    enum class Phase(val label: String) {
        CHECKING("Checking cloud"), PREPARING("Preparing"), SENDING("Sending files"),
        VERIFYING("Verifying"), PUBLISHING("Publishing")
    }

    private val startedAt = clockMs()
    private val elapsedByPhase = linkedMapOf<Phase, Long>()
    private var currentPhase: Phase? = null

    fun <T> measure(phase: Phase, block: () -> T): T {
        val previous = currentPhase
        currentPhase = phase
        if (previous != phase) onPhase(phase)
        val started = clockMs()
        return try { block() } finally {
            elapsedByPhase[phase] = (elapsedByPhase[phase] ?: 0L) + (clockMs() - started).coerceAtLeast(0L)
            currentPhase = previous
        }
    }

    internal fun elapsed(phase: Phase): Long = elapsedByPhase[phase] ?: 0L

    fun summary(queueWaitMs: Long = 0L): String = buildList {
        add("Waiting to start: ${seconds(queueWaitMs.coerceAtLeast(0L))} s")
        Phase.entries.forEach { add("${it.label}: ${seconds(elapsed(it))} s") }
        add("Total: ${seconds(queueWaitMs.coerceAtLeast(0L) + (clockMs() - startedAt).coerceAtLeast(0L))} s")
    }.joinToString("\n")

    private fun seconds(milliseconds: Long): String = String.format(Locale.ROOT, "%.1f", milliseconds / 1000.0)
}
