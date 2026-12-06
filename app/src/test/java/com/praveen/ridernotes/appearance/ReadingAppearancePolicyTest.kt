package com.praveen.ridernotes.appearance

import org.junit.Assert.*
import org.junit.Test

class ReadingAppearancePolicyTest {
    @Test
    fun compactModeReducesSpacingAndZoomIsOrdered() {
        assertTrue(ReadingMode.COMPACT.padding < ReadingMode.COMFORT.padding)
        assertTrue(ReadingMode.COMFORT.padding < ReadingMode.DETAILED.padding)
        assertTrue(ReadingMode.COMPACT.gap < ReadingMode.DETAILED.gap)
        assertEquals(1f, ReadingZoom.MEDIUM.factor, 0f)
        assertTrue(ReadingZoom.entries.zipWithNext().all { (a, b) -> a.factor < b.factor })
    }

    @Test
    fun defaultPrioritizesNotesAndSettingsAreIndependent() {
        val defaults = ReadingSettings()
        assertEquals(1, defaults.startTab)
        assertFalse(defaults.notesGrouped)
        assertEquals(NoteOrder.NEWEST, defaults.noteOrder)
        val changed = defaults.copy(notesMode = ReadingMode.COMPACT, notesZoom = ReadingZoom.LARGE)
        assertEquals(defaults.topicsMode, changed.topicsMode)
        assertEquals(defaults.topicsZoom, changed.topicsZoom)
        assertEquals(defaults.themeId, changed.themeId)
    }

    @Test
    fun invalidSavedChoicesFallBackSafely() {
        val settings = ReadingSettings(themeId = "missing", startTab = 99, artworkStrength = Float.NaN).sanitized()
        assertEquals("soft-dark", settings.themeId)
        assertEquals(1, settings.startTab)
        assertEquals(.60f, settings.artworkStrength, 0f)
        assertEquals(1f, ReadingSettings(artworkStrength = 2f).sanitized().artworkStrength, 0f)
        assertEquals(0f, ReadingSettings(artworkStrength = -1f).sanitized().artworkStrength, 0f)
    }

    @Test
    fun catalogHasUniqueIdsAndAllRequiredCategories() {
        val themes = ThemeCatalog.themes
        assertEquals(themes.size, themes.map { it.id }.toSet().size)
        assertTrue(themes.size >= 45)
        assertTrue(ThemeCatalog.categories.size >= 8)
        val required = setOf("raman", "chandrasekhar", "khorana", "ramakrishnan", "ramanujan", "aryabhata",
            "jc-bose", "einstein", "tesla", "newton", "da-vinci", "schrodinger", "bohr",
            "vishnu", "vishwaroopam", "ganesha", "krishna", "rama", "narasimha", "meditation",
            "shankara", "ramanuja", "madhva", "vyasa", "custom")
        assertTrue(themes.map { it.id }.containsAll(required))
        assertEquals(4, themes.count { it.category == "Indian & Indian-origin Nobel scientists" })
        assertTrue(themes.all { it.base in 0xFF000000L..0xFFFFFFFFL && it.accent in 0xFF000000L..0xFFFFFFFFL })
    }

    @Test
    fun artworkOpacityAlwaysKeepsAProtectiveScrim() {
        assertEquals(.94f, ThemeCatalog.scrimAlpha(0f), .0001f)
        assertEquals(.64f, ThemeCatalog.scrimAlpha(1f), .0001f)
        for (i in 0..100) {
            assertTrue(ThemeCatalog.scrimAlpha(i / 100f) >= .639f)
        }
    }
}
