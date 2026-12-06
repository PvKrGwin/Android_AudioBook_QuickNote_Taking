package com.praveen.ridernotes.desktop

import com.praveen.ridernotes.appearance.ThemeCatalog
import com.praveen.ridernotes.appearance.PortraitCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PcReadingSettingsTest {
    @Test fun defaultsPrioritizeNotesAndUseSharedCatalog() {
        val settings = PcReadingSettings()
        assertFalse(settings.grouped)
        assertEquals(PcNoteOrder.NEWEST, settings.noteOrder)
        assertEquals("soft-dark", ThemeCatalog.find(settings.themeId).id)
        assertEquals(58, ThemeCatalog.themes.size)
        assertEquals(25, PortraitCatalog.sources.size)
    }

    @Test fun notePreferencesDoNotAffectTopics() {
        val base = PcReadingSettings()
        val changed = base.copy(notesMode = PcReadingMode.COMPACT, notesZoom = PcZoom.EXTRA_LARGE, grouped = true)
        assertEquals(base.topicsMode, changed.topicsMode)
        assertEquals(base.topicsZoom, changed.topicsZoom)
        assertEquals(base.themeId, changed.themeId)
        assertTrue(PcReadingMode.COMPACT.padding < PcReadingMode.DETAILED.padding)
        assertTrue(PcZoom.SMALL.factor < PcZoom.EXTRA_LARGE.factor)
    }

    @Test fun invalidSettingsAreBounded() {
        val fixed = PcReadingSettings(themeId="invalid", artworkStrength=Float.NaN,
            notesSidebar=900f, topicsSidebar=10f).sanitized()
        assertEquals("soft-dark", fixed.themeId)
        assertEquals(.60f, fixed.artworkStrength)
        assertEquals(520f, fixed.notesSidebar)
        assertEquals(165f, fixed.topicsSidebar)
    }
}
