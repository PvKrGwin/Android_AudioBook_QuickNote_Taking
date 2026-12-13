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
}
