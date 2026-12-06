package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.appearance.ArtMotif
import com.praveen.ridernotes.appearance.ThemeCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopEnvironmentArtworkTest {
    @Test fun everyEnvironmentHasDecodablePortraitAndLandscapeThumbnails() {
        val themes = ThemeCatalog.themes.filter {
            it.category == ThemeCatalog.SPACE || it.motif == ArtMotif.INDIAN_ARCHITECTURE
        }
        assertEquals(13, themes.size)
        for (theme in themes) {
            val portrait = assertNotNull(decodeEnvironmentResource("theme-environments", theme.id, preview = true), theme.id)
            val landscape = assertNotNull(decodeEnvironmentResource("theme-environments-wide", theme.id, preview = true), theme.id)
            assertTrue(portrait.height in 1..384 && portrait.width in 1 until portrait.height, theme.id)
            assertTrue(landscape.width in 1..384 && landscape.height in 1 until landscape.width, theme.id)
        }
    }

    @Test fun appliedWallpaperRetainsMoreDetailThanItsPickerThumbnail() {
        for (directory in listOf("theme-environments", "theme-environments-wide")) {
            val full = assertNotNull(decodeEnvironmentResource(directory, "sun", preview = false))
            val tile = assertNotNull(decodeEnvironmentResource(directory, "sun", preview = true))
            assertTrue(full.width > tile.width && full.height > tile.height)
        }
    }
}
