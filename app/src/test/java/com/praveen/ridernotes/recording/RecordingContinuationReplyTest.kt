package com.praveen.ridernotes.recording

import org.junit.Assert.*
import org.junit.Test

class RecordingContinuationReplyTest {
    @Test fun onlyWholeExplicitAffirmativeRepliesContinue() {
        for (text in listOf("Yes", " yes! ", "YES PLEASE", "yes continue", "yes continue recording")) {
            assertEquals(text, RecordingContinuationReply.YES, parseRecordingContinuationReply(text))
        }
        for (text in listOf("", "noise", "yesterday", "yes no", "not yes", "I said yes before", "do not continue", "continue", "yeah", "eight")) {
            assertEquals(text, RecordingContinuationReply.UNCLEAR, parseRecordingContinuationReply(text))
        }
    }

    @Test fun noAndExistingStopFormsFinishTheNote() {
        for (text in listOf("No", "no thanks", "no thank you", "Stop", "End recording", "Panda Notes Stop", "Tik-Tik Notes End")) {
            assertEquals(text, RecordingContinuationReply.NO, parseRecordingContinuationReply(text))
        }
    }

    @Test fun exitKeepsItsSeparateSessionEndingIntent() {
        for (text in listOf("Exit", " EXIT! ", "Panda Notes Exit", "Tik-Tik Nodes Exit", "Hey Nuts Exit", "Chit-Chat Notes Exit")) {
            assertEquals(text, RecordingContinuationReply.EXIT, parseRecordingContinuationReply(text))
        }
        for (alias in listOf("ex it", "eggs it", "egg sit", "eggsit", "exsit", "exist")) {
            for (prefix in listOf("", "Panda Notes ", "Hey Nuts ")) {
                val reply = prefix + alias
                assertEquals(reply, RecordingContinuationReply.EXIT, parseRecordingContinuationReply(reply))
            }
        }
        for (text in listOf("exiting", "do not exit", "the exit is ahead", "exit yes", "yes exit")) {
            assertEquals(text, RecordingContinuationReply.UNCLEAR, parseRecordingContinuationReply(text))
        }
    }

    @Test fun amountAliasesAndOrdinaryPhrasesCannotAnswerTheContinuationQuestion() {
        for (text in listOf(
            "plenty", "twin tea", "thirsty", "dirty", "forest", "forrest", "fitty", "six tea",
            "thirsty seconds", "forest seconds", "Back thirsty", "Panda Back forest",
            "Panda Notes Rewind forest", "I am thirsty", "the forest road", "I exist",
            "it exists", "eggs it tomorrow", "yes I am thirsty", "yes exit", "no exit"
        )) {
            assertEquals(text, RecordingContinuationReply.UNCLEAR, parseRecordingContinuationReply(text))
        }
    }
}
