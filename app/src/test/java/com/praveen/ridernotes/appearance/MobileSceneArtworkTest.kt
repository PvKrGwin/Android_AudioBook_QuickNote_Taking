package com.praveen.ridernotes.appearance

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileSceneArtworkTest {
    @Test fun allThirteenEnvironmentThemesHaveTheirOwnBundledFile() {
        val expected = setOf("galaxy", "deep-space", "stars", "sky", "planets", "sun",
            "temple-hoysala", "temple-dravida", "temple-gopuram", "temple-nagara",
            "temple-mandapa", "temple-lamps", "temple-sanctum")
        val assets = ThemeCatalog.themes.mapNotNull { theme ->
            MobileSceneArtwork.environmentAsset(theme)?.let { theme.id to it }
        }.toMap()

        assertEquals(expected.associateWith { "theme-environments/$it.webp" }, assets)
    }

    @Test fun appliedEnvironmentsRetainBrightExposureEvenWhenTheImageIsMissing() {
        for (step in 0..100) {
            val strength = step / 100f
            val character = CharacterScenes.scrimAlpha(strength)
            assertEquals(character, MobileSceneArtwork.scrimAlpha(strength, fullScene = true, environment = true), .0001f)
            assertEquals(character, MobileSceneArtwork.scrimAlpha(strength, fullScene = false, environment = true), .0001f)
            assertEquals(character, MobileSceneArtwork.scrimAlpha(strength, fullScene = true, environment = false), .0001f)
            assertEquals(ThemeCatalog.scrimAlpha(strength),
                MobileSceneArtwork.scrimAlpha(strength, fullScene = false, environment = false), .0001f)
        }
        assertEquals(.20f, MobileSceneArtwork.scrimAlpha(.60f, false, true), .0001f)
        assertEquals(.10f, MobileSceneArtwork.scrimAlpha(1f, false, true), .0001f)
    }

    @Test fun smallPreviewsAndFullScreenScenesHaveSeparateDecodeLimits() {
        assertEquals(256 to 384, MobileSceneArtwork.decodeSize(2400, 3600, preview = true))
        assertEquals(1440 to 2160, MobileSceneArtwork.decodeSize(2400, 3600, preview = false))
        assertEquals(2160 to 1440, MobileSceneArtwork.decodeSize(3600, 2400, preview = false))
        assertEquals(98 to 60, MobileSceneArtwork.decodeSize(98, 60, preview = true))
        assertEquals(1 to 2160, MobileSceneArtwork.decodeSize(1, 5000, preview = false))
    }

    @Test fun headerButtonsRemainReadableOverWhiteAtMaximumStrength() {
        fun linear(channel: Double): Double =
            if (channel <= .04045) channel / 12.92 else ((channel + .055) / 1.055).pow(2.4)
        // The mobile dark scheme uses #B8DBFF for unselected header buttons.
        val button = .2126 * linear(184 / 255.0) + .7152 * linear(219 / 255.0) + .0722
        val scene = 1.0 - MobileSceneArtwork.scrimAlpha(1f, fullScene = true, environment = true)
        for (alpha in listOf(MobileSceneArtwork.HEADER_TOP_ALPHA, MobileSceneArtwork.HEADER_MID_ALPHA)) {
            val background = linear(scene * (1.0 - alpha))
            assertTrue((button + .05) / (background + .05) >= 4.5)
        }
    }
}
