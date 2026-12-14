package com.praveen.ridernotes.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceWakeAddressTest {
    @Test
    fun everyFamilyHasDistinctWakeBackAndAddressedStopExitDiagnostics() {
        val families = listOf(
            Triple(VoiceWakeAddress.CHIT_CHAT, "chit_chat", "Chit-Chat"),
            Triple(VoiceWakeAddress.TIK_TIK, "tik_tik", "Tik-Tik"),
            Triple(VoiceWakeAddress.PANDA, "panda", "Panda"),
            Triple(VoiceWakeAddress.HEY, "hey", "Hey"),
            Triple(VoiceWakeAddress.RIDER, "rider", "Rider")
        )
        for ((family, stem, name) in families) {
            assertEquals(family, VoiceWakeAddress.fromKeyword("${stem}_wake"))
            assertEquals(family, VoiceWakeAddress.fromKeyword("${stem}_back"))
            assertEquals(family, VoiceWakeAddress.fromKeyword("${stem}_notes_stop"))
            assertEquals(family, VoiceWakeAddress.fromKeyword("${stem}_notes_exit"))
            assertTrue(VoiceWakeAddress.isWakeKeyword("${stem}_wake"))
            assertTrue(VoiceWakeAddress.isBackKeyword("${stem}_back"))
            assertTrue(VoiceWakeAddress.isStopKeyword("${stem}_notes_stop"))
            assertTrue(VoiceWakeAddress.isExitKeyword("${stem}_notes_exit"))
            assertFalse(VoiceWakeAddress.isWakeKeyword("${stem}_back"))
            assertFalse(VoiceWakeAddress.isBackKeyword("${stem}_wake"))
            assertFalse(VoiceWakeAddress.isStopKeyword("${stem}_wake"))
            assertFalse(VoiceWakeAddress.isExitKeyword("${stem}_wake"))
            assertFalse(VoiceWakeAddress.isExitKeyword("${stem}_notes_stop"))
            assertFalse(VoiceWakeAddress.isStopKeyword("${stem}_notes_exit"))
            assertEquals("$name Notes", VoiceWakeAddress.displayForKeyword("${stem}_wake"))
            assertEquals("$name Back", VoiceWakeAddress.displayForKeyword("${stem}_back"))
            assertEquals("$name Notes Stop", VoiceWakeAddress.displayForKeyword("${stem}_notes_stop"))
            assertEquals("$name Notes Exit", VoiceWakeAddress.displayForKeyword("${stem}_notes_exit"))
        }
        assertEquals(20, families.flatMap { (family, _, _) ->
            listOf(family.wakeKeyword, family.backKeyword, family.stopKeyword, family.exitKeyword)
        }.toSet().size)
    }

    @Test
    fun pandaPronunciationsShareOneWakeFamilyAndPreserveNoteTolerances() {
        assertEquals(listOf("panda", "ponda", "pound", "pan"), VoiceWakeAddress.PANDA.spokenNames)
        for (name in VoiceWakeAddress.PANDA.spokenNames) {
            for (note in VoiceWakeAddress.noteVariants) {
                assertTrue("$name $note ", "$name $note " in VoiceWakeAddress.addressedPrefixes)
            }
            assertTrue("$name ", "$name " in VoiceWakeAddress.shortBackPrefixes)
        }
    }

    @Test
    fun riderPronunciationsShareOneFamilyAndNudesIsAvailableToEveryFamily() {
        assertEquals(listOf("rider", "writer", "write at", "right at", "right or", "write or",
            "raider", "ridar", "radar", "wider"),
            VoiceWakeAddress.RIDER.spokenNames)
        assertEquals(listOf("notes", "nodes", "nuts", "nots", "note", "nudes"), VoiceWakeAddress.noteVariants)
        for (family in VoiceWakeAddress.entries) {
            for (name in family.spokenNames) {
                for (note in VoiceWakeAddress.noteVariants) {
                    assertTrue("$name $note ", "$name $note " in VoiceWakeAddress.addressedPrefixes)
                }
                assertTrue("$name ", "$name " in VoiceWakeAddress.shortBackPrefixes)
            }
        }
        assertEquals(VoiceWakeAddress.RIDER, VoiceWakeAddress.fromKeyword(" RIDER_WAKE "))
        assertEquals("Rider Notes", VoiceWakeAddress.displayForKeyword("rider_wake"))
    }

    @Test
    fun bareRecordingLabelsCannotMasqueradeAsAWakeOrAddressedCommand() {
        assertEquals("recording_stop_command", VoiceWakeAddress.RECORDING_STOP_COMMAND_KEYWORD)
        assertEquals("recording_exit_command", VoiceWakeAddress.RECORDING_EXIT_COMMAND_KEYWORD)
        for (keyword in listOf(VoiceWakeAddress.RECORDING_STOP_COMMAND_KEYWORD, VoiceWakeAddress.RECORDING_EXIT_COMMAND_KEYWORD)) {
            assertNull(VoiceWakeAddress.fromKeyword(keyword))
            assertNull(VoiceWakeAddress.displayForKeyword(keyword))
            assertFalse(VoiceWakeAddress.isWakeKeyword(keyword))
            assertFalse(VoiceWakeAddress.isBackKeyword(keyword))
            assertFalse(VoiceWakeAddress.isStopKeyword(keyword))
            assertFalse(VoiceWakeAddress.isExitKeyword(keyword))
        }
    }

    @Test
    fun unknownLabelsCannotAuthorizeAnyWakeOrStop() {
        for (keyword in listOf(null, "", "stop", "exit", "back", "bag", "pack", "panda_bag", "panda_pack",
            "tik_tok_wake", "rider_notes", "writer_wake", "write_at_wake", "raider_wake", "ridar_back",
            "radar_notes_stop", "wider_notes_exit", "panda_stop", "panda_exit", "hey")) {
            assertNull(VoiceWakeAddress.fromKeyword(keyword))
            assertNull(VoiceWakeAddress.displayForKeyword(keyword))
            assertFalse(VoiceWakeAddress.isWakeKeyword(keyword))
            assertFalse(VoiceWakeAddress.isBackKeyword(keyword))
            assertFalse(VoiceWakeAddress.isStopKeyword(keyword))
            assertFalse(VoiceWakeAddress.isExitKeyword(keyword))
        }
    }
}
