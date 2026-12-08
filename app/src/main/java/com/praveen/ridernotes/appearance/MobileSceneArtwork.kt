package com.praveen.ridernotes.appearance

import kotlin.math.roundToInt

/** Android's offline scene assets, decode limits and reading exposure. */
internal object MobileSceneArtwork {
    fun environmentAsset(theme: ArtTheme): String? = when {
        MobileThemeCatalog.isMobileTheme(theme.id) -> "theme-mobile/${theme.id}.webp"
        theme.category == ThemeCatalog.SPACE || theme.motif == ArtMotif.INDIAN_ARCHITECTURE ->
            "theme-environments/${theme.id}.webp"
        else -> null
    }

    fun scrimAlpha(strength: Float, fullScene: Boolean, environment: Boolean): Float =
        if (fullScene || environment) CharacterScenes.scrimAlpha(strength) else ThemeCatalog.scrimAlpha(strength)

    /** Cap the longest decoded edge before bitmap allocation. Never upscale the source. */
    fun decodeSize(width: Int, height: Int, preview: Boolean): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val edge = if (preview) 384 else 2160
        val scale = (edge.toDouble() / maxOf(width, height)).coerceAtMost(1.0)
        return (width * scale).roundToInt().coerceAtLeast(1) to
            (height * scale).roundToInt().coerceAtLeast(1)
    }

    const val HEADER_HEIGHT_DP = 248
    const val HEADER_MIDPOINT = .42f
    const val HEADER_TOP_ALPHA = .68f
    const val HEADER_MID_ALPHA = .62f
}
