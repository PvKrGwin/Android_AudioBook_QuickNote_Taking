package com.praveen.ridernotes.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteGroupingTest {
    @Test
    fun capturePackagesAndImportedNamesResolveToTheSameTitleGroup() {
        val expected = mapOf(
            "com.audible.application" to "Audible",
            "com.google.android.youtube" to "YouTube",
            "com.google.android.apps.youtube.music" to "YouTube Music",
            "com.google.android.apps.books" to "Google Play Books",
            "com.netflix.mediaclient" to "Netflix",
            "org.coursera.android" to "Coursera",
            "com.udemy.android" to "Udemy",
            "com.udemy.android.ufb" to "Udemy Business"
        )
        for ((pkg, label) in expected) {
            val variants = listOf(pkg, label, "  ${label.uppercase()}  ")
            assertEquals(mapOf(label to variants), NoteGrouping.byLabel(variants, NoteGrouping::sourceLabel))
            assertTrue(variants.all(NoteGrouping::hasTitleGroups))
        }
    }

    @Test
    fun arbitraryNamedMediaGetTitleGroupsAndStandaloneFallbacksStayFlat() {
        for (name in listOf("Spotify", "Chrome media", "Imported player")) {
            assertTrue(NoteGrouping.hasTitleGroups(name))
            assertEquals(name, NoteGrouping.sourceLabel(" $name "))
        }
        for (name in listOf("", "  ", "Standalone", "  UNKNOWN source", "Metadata unavailable ", "unknown", "unavailable")) {
            assertFalse(NoteGrouping.hasTitleGroups(name))
        }
        assertEquals("Standalone", NoteGrouping.sourceLabel("   "))
    }

    @Test
    fun casingOrOuterWhitespaceNeverDropsNotesOrChangesTheirOrderInAGroup() {
        val titles = listOf("Beta", " Intro ", "beta", "intro", "INTRO", "BETA ")
        val grouped = NoteGrouping.byLabel(titles) { NoteGrouping.titleKey("Coursera", it, null) }
        assertEquals(listOf("Beta", "Intro"), grouped.keys.toList())
        assertEquals(listOf("Beta", "beta", "BETA "), grouped["beta"])
        assertEquals(listOf(" Intro ", "intro", "INTRO"), grouped["INTRO"])
        assertEquals(titles.size, grouped.values.sumOf { it.size })
    }

    @Test
    fun titleGroupsRankByTheirNewestRecordingInBothDateOrders() {
        val notes = listOf("Power" to 10L, "AI" to 20L, "ai" to 30L, "Power" to 40L)
        val groups = NoteGrouping.byLabel(notes) { it.first }
        val newest = NoteGrouping.byLatestRecording(groups, newestFirst = true) { it.second }
        val oldest = NoteGrouping.byLatestRecording(groups, newestFirst = false) { it.second }

        assertEquals(listOf("AI", "Power"), groups.keys.toList())
        assertEquals(listOf("Power", "AI"), newest.map { it.key })
        assertEquals(newest.asReversed(), oldest)
        assertEquals(listOf("AI" to 20L, "ai" to 30L), newest.last().value)
    }

    @Test
    fun youtubeAndMusicKeepSeparateChannelsWhileCoursesGroupByTitle() {
        for (source in listOf(" youtube ", "YouTube Music", "com.google.android.youtube")) {
            val notes = listOf("Talk" to "Channel A", " talk " to " channel a ", "Talk" to "Channel B", "Talk" to "")
            val groups = NoteGrouping.byLabel(notes) { (title, author) -> NoteGrouping.titleKey(source, title, author) }
            val counts = groups.mapKeys { NoteGrouping.titleLabel(source, it.key) }.mapValues { it.value.size }
            assertEquals(mapOf("Talk · Channel A" to 2, "Talk · Channel B" to 1, "Talk" to 1), counts)
        }
        for (source in listOf("Coursera", "Udemy", "Udemy Business")) {
            assertFalse(NoteGrouping.isYouTube(source))
            assertEquals("Intro", NoteGrouping.titleKey(source, " Intro ", "Instructor"))
        }
    }

    @Test
    fun expansionAcceptsLegacySpellingsAndCollapseRemovesEveryEquivalentKey() {
        val unrelated = "YouTube::Talk\u001fDifferent"
        val old = setOf(" YouTube :: Talk \u001f Channel ", " youtube::TALK\u001fCHANNEL", unrelated)
        val key = "YouTube::Talk\u001fChannel"
        assertTrue(NoteGrouping.isExpanded(old, key))
        assertEquals(setOf(unrelated), NoteGrouping.setExpanded(old, key, false))
        assertEquals(setOf(unrelated, key), NoteGrouping.setExpanded(old, key, true))
        assertTrue(NoteGrouping.isExpanded(setOf("YouTube::Talk\u001f"), "YouTube::Talk"))
        assertTrue(NoteGrouping.isExpanded(setOf(" org.coursera.android "), "Coursera"))
    }
}
