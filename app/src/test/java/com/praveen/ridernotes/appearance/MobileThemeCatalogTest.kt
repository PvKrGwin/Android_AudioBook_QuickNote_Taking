package com.praveen.ridernotes.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileThemeCatalogTest {
    @Test
    fun mobileThemesExtendTheExistingCatalogWithUniqueIds() {
        val sharedIds = ThemeCatalog.themes.map { it.id }.toSet()
        val themes = MobileThemeCatalog.themes
        val mobileThemes = themes.filter { MobileThemeCatalog.isMobileTheme(it.id) }

        assertTrue(mobileThemes.isNotEmpty())
        assertEquals(ThemeCatalog.themes, themes.take(sharedIds.size))
        assertEquals(themes.size, themes.map { it.id }.toSet().size)
        assertTrue(mobileThemes.none { it.id in sharedIds })
        assertTrue(mobileThemes.all { it.category in MobileThemeCatalog.categories })
    }

    @Test
    fun eachMobileThemePersistsAndResolvesItsBundledWallpaper() {
        MobileThemeCatalog.themes.filter { MobileThemeCatalog.isMobileTheme(it.id) }.forEach { theme ->
            assertTrue(theme.hasArtwork)
            assertEquals(theme, MobileThemeCatalog.find(theme.id))
            assertEquals(theme.id, ReadingSettings(themeId = theme.id).sanitized().themeId)
            assertEquals("theme-mobile/${theme.id}.webp", MobileSceneArtwork.environmentAsset(theme))
        }

        assertEquals("sun", ReadingSettings(themeId = "sun").sanitized().themeId)
        assertEquals("soft-dark", ReadingSettings(themeId = "missing").sanitized().themeId)
    }
}
