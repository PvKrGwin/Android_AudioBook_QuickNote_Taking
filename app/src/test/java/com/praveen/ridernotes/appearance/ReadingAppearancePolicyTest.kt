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
    fun portraitSourcesAreUniqueLicensedAndCoverAllPersonalities() {
        val sources = PortraitCatalog.sources
        val ids = sources.map { it.themeId }
        assertEquals(25, sources.size)
        assertEquals(ids.size, ids.toSet().size)
        val personalities = ThemeCatalog.themes.filter {
            it.category in setOf("Indian & Indian-origin Nobel scientists",
                "Indian science & mathematics", "Global science & mathematics",
                "Indian philosophers & gurus")
        }.map { it.id }.toSet()
        assertEquals(personalities - setOf("bhaskara", "madhava"), ids.toSet())
        assertTrue(sources.all { it.creator.isNotBlank() && it.license.isNotBlank() &&
            it.licenseUrl.startsWith("https://") &&
            it.sourceUrl.startsWith("https://commons.wikimedia.org/wiki/File:") &&
            it.asset == "theme-portraits/${it.themeId}.png" })
        assertEquals("Historical photograph", PortraitCatalog.find("tesla")?.kind)
        assertEquals("Historical artistic depiction", PortraitCatalog.find("shankara")?.kind)
        assertTrue(PortraitCatalog.find("madhva")?.kind?.contains("sculpture") == true)
    }

    @Test
    fun devotionalAndTempleThemesAreAdditionsNotReplacements() {
        assertEquals(58, ThemeCatalog.themes.size)
        assertEquals(6, ThemeCatalog.themes.count { it.motif == ArtMotif.DEVOTIONAL_READING })
        assertEquals(7, ThemeCatalog.themes.count { it.motif == ArtMotif.INDIAN_ARCHITECTURE &&
            it.category == "Indian temple architecture" })
        assertEquals(ArtMotif.COIL, ThemeCatalog.find("tesla").motif)
        assertEquals(ArtMotif.FLUTE, ThemeCatalog.find("krishna").motif)
        assertEquals(ArtMotif.CONCH, ThemeCatalog.find("vishnu").motif)
        assertEquals(ArtMotif.ELEPHANT, ThemeCatalog.find("ganesha").motif)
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
