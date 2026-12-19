package com.praveen.ridernotes.recording

/** Reader-owned, one capability snapshot per enabled phone-wake session.
 * Profiles are trial configurations only. Active mapping and PCM health
 * are checked separately before an array can be used. */
internal class WakeArrayRoutes(
    ports: List<Port>,
    private val rawSupported: Boolean,
    microphoneCount: Int?,
    positioned: Int?
) {
    data class Port(
        val channels: List<Int> = emptyList(),
        val rates: List<Int> = emptyList(),
        val indexMasks: List<Int> = emptyList()
    ) {
        /** Read two slots even on a wider endpoint. Never request three
         * channels or equate channel numbers with physical mic positions. */
        fun pairMask(): Int? {
            val masks = indexMasks.filter { it > 0 && Integer.bitCount(it) >= 2 }
            masks.firstOrNull { Integer.bitCount(it) == 2 }?.let { return it }
            masks.firstOrNull()?.let { return Integer.lowestOneBit(it) or Integer.highestOneBit(it) }
            if (indexMasks.isNotEmpty()) return null
            // An empty mask list permits arbitrary indices, but only try
            // them when the port explicitly advertises multiple channels.
            val width = channels.filter { it in 2..24 }.maxOrNull() ?: return null
            return 1 or (1 shl (width - 1))
        }
    }

    data class Attempt(val port: Int, val raw: Boolean, val indexMask: Int? = null) {
        val legacy get() = port == 0 && !raw && indexMask == null
        val description get() = (if (raw) "unprocessed" else "recognition") +
            (indexMask?.let { " index 0x${it.toString(16)}" } ?: " stereo")
    }

    private val candidates = buildList<Attempt> {
        if (ports.isEmpty()) return@buildList
        val preferred = ports.indices.maxByOrNull { i ->
            val p = ports[i]
            (if (p.pairMask() != null) 4 else if (p.channels.any { it >= 2 }) 2 else 0) +
                (if (16_000 in p.rates) 1 else 0)
        } ?: 0
        val mask = ports[preferred].pairMask()
        if (rawSupported) {
            if (mask != null) add(Attempt(preferred, true, mask))
            add(Attempt(preferred, true))
        }
        if (mask != null) add(Attempt(preferred, false, mask))
        if (preferred != 0) add(Attempt(preferred, false))
        add(Attempt(0, false))
    }
    private val failed = mutableSetOf<Attempt>()
    var reason: String? = null
        private set
    val failureCount get() = failed.size

    // Keep probes bounded. A successful configuration remains first in
    // line on later wake turns. Never probe during commands or pocket use.
    fun next(idlePhone: Boolean, needsFilters: Boolean): Attempt? {
        if (!idlePhone) return null
        return candidates.firstOrNull { it !in failed && (!it.raw || !needsFilters) }
    }

    fun reject(attempt: Attempt, detail: String) {
        failed += attempt
        reason = detail
    }

    val summary: String = run {
        fun list(values: List<Int>) = values.filter { it > 0 }.distinct().sorted()
            .joinToString("/", limit = 8, truncated = "…").ifBlank { "unspecified" }
        val rates = ports.flatMap { it.rates }
        // Include 16/48 kHz even when the device advertises many other rates.
        val compact = if (rates.distinct().size > 8) {
            val common = listOf(16_000, 44_100, 48_000).filter { it in rates }
            list(common + rates.minOrNull()!! + rates.maxOrNull()!!) + " + others"
        } else list(rates)
        "Built-in mics ${microphoneCount ?: "?"} · positions ${positioned ?: "?"}" +
            " · advertised ${list(ports.flatMap { it.channels })} ch · $compact Hz" +
            " · unprocessed ${if (rawSupported) "supported" else "unconfirmed"}"
    }
}
