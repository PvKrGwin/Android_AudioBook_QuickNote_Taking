package com.praveen.ridernotes.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceWakeAddressTest {
    @Test
    fun everyFamilyHasDistinctWakeBackAndAddressedStopDiagnostics() {
        val families = listOf(
            Triple(VoiceWakeAddress.CHIT_CHAT, "chit_chat", "Chit-Chat"),
            Triple(VoiceWakeAddress.TIK_TIK, "tik_tik", "Tik-Tik"),
            Triple(VoiceWakeAddress.PANDA, "panda", "Panda"),
            Triple(VoiceWakeAddress.HEY, "hey", "Hey")
        )
        for ((family, stem, name) in families) {
            assertEquals(family, VoiceWakeAddress.fromKeyword("${stem}_wake"))
            assertEquals(family, VoiceWakeAddress.fromKeyword("${stem}_back"))
            assertEquals(family, VoiceWakeAddress.fromKeyword("${stem}_notes_stop"))
            assertTrue(VoiceWakeAddress.isWakeKeyword("${stem}_wake"))
            assertTrue(VoiceWakeAddress.isBackKeyword("${stem}_back"))
            assertTrue(VoiceWakeAddress.isStopKeyword("${stem}_notes_stop"))
            assertFalse(VoiceWakeAddress.isWakeKeyword("${stem}_back"))
            assertFalse(VoiceWakeAddress.isBackKeyword("${stem}_wake"))
            assertFalse(VoiceWakeAddress.isStopKeyword("${stem}_wake"))
            assertEquals("$name Notes", VoiceWakeAddress.displayForKeyword("${stem}_wake"))
            assertEquals("$name Back", VoiceWakeAddress.displayForKeyword("${stem}_back"))
            assertEquals("$name Notes Stop", VoiceWakeAddress.displayForKeyword("${stem}_notes_stop"))
        }
        assertEquals(12, families.flatMap { (family, _, _) ->
            listOf(family.wakeKeyword, family.backKeyword, family.stopKeyword)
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
    fun bareRecordingStopLabelCannotMasqueradeAsAWakeOrAddressedStop() {
        val keyword = VoiceWakeAddress.RECORDING_STOP_COMMAND_KEYWORD
        assertEquals("recording_stop_command", keyword)
        assertNull(VoiceWakeAddress.fromKeyword(keyword))
        assertNull(VoiceWakeAddress.displayForKeyword(keyword))
        assertFalse(VoiceWakeAddress.isWakeKeyword(keyword))
        assertFalse(VoiceWakeAddress.isBackKeyword(keyword))
        assertFalse(VoiceWakeAddress.isStopKeyword(keyword))
    }

    @Test
    fun unknownLabelsCannotAuthorizeAnyWakeOrStop() {
        for (keyword in listOf(null, "", "stop", "back", "tik_tok_wake", "rider_notes", "panda_stop", "hey")) {
            assertNull(VoiceWakeAddress.fromKeyword(keyword))
            assertNull(VoiceWakeAddress.displayForKeyword(keyword))
            assertFalse(VoiceWakeAddress.isWakeKeyword(keyword))
            assertFalse(VoiceWakeAddress.isBackKeyword(keyword))
            assertFalse(VoiceWakeAddress.isStopKeyword(keyword))
        }
    }
}
