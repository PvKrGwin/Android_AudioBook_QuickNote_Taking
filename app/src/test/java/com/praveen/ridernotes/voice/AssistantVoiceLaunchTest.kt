package com.praveen.ridernotes.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantVoiceLaunchTest {
    @Test
    fun explicitVoiceEntryWorksWithoutCallerInformation() {
        assertTrue(AssistantVoiceLaunch.hasVoiceOrigin(AssistantVoiceLaunch.VOICE_LAUNCHER, null, null))
    }

    @Test
    fun knownGoogleOriginsCanOpenTheRegularAppInVoiceMode() {
        assertTrue(AssistantVoiceLaunch.hasVoiceOrigin(null, "com.google.android.apps.bard", null))
        assertTrue(AssistantVoiceLaunch.hasVoiceOrigin(null, null, "com.google.android.googlequicksearchbox"))
    }

    @Test
    fun normalAndUnknownOpeningsDoNotSelectVoiceFeedback() {
        assertFalse(AssistantVoiceLaunch.hasVoiceOrigin(null, null, null))
        assertFalse(AssistantVoiceLaunch.hasVoiceOrigin(null, null, "com.android.launcher3"))
        assertFalse(
            AssistantVoiceLaunch.hasVoiceOrigin(
                null, "com.android.launcher3", "com.google.android.apps.bard"
            )
        )
    }
}
