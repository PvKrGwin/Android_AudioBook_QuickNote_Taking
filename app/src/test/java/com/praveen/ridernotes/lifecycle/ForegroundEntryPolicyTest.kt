package com.praveen.ridernotes.lifecycle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundEntryPolicyTest {
    @Test
    fun freshLaunchAndReturnFromBackgroundAreEntries() {
        val policy = ForegroundEntryPolicy()
        assertTrue(policy.onStarted())
        // Starting listening on this screen changes no activity-entry state.
        assertFalse(policy.onStarted())
        policy.onStopped(changingConfigurations = false)
        assertTrue(policy.onStarted())
    }

    @Test
    fun configurationReplacementKeepsNewlyStartedListeningAlive() {
        val retainedPolicy = ForegroundEntryPolicy()
        assertTrue(retainedPolicy.onStarted())
        repeat(2) {
            retainedPolicy.onStopped(changingConfigurations = true)
            assertFalse(retainedPolicy.onStarted())
        }
        retainedPolicy.onStopped(changingConfigurations = false)
        assertTrue(retainedPolicy.onStarted())
    }

    @Test
    fun backgroundNotificationOrDeepLinkIsHandledOnceBeforeStart() {
        val policy = ForegroundEntryPolicy()
        policy.onStarted()
        policy.onStopped(changingConfigurations = false)
        policy.onExplicitOpenIntent()
        assertFalse(policy.onStarted())
        // Suppression is consumed; a later ordinary return is a new entry.
        policy.onStopped(changingConfigurations = false)
        assertTrue(policy.onStarted())
    }

    @Test
    fun visibleExplicitReopenDoesNotSuppressTheNextBackgroundReturn() {
        val policy = ForegroundEntryPolicy()
        policy.onStarted()
        policy.onExplicitOpenIntent()
        assertFalse(policy.onStarted())
        policy.onStopped(changingConfigurations = false)
        assertTrue(policy.onStarted())
    }

    @Test
    fun explicitIntentDuringConfigurationReplacementStillConsumesOnlyOneEntry() {
        val policy = ForegroundEntryPolicy()
        policy.onStarted()
        policy.onStopped(changingConfigurations = true)
        policy.onExplicitOpenIntent()
        assertFalse(policy.onStarted())
        policy.onStopped(changingConfigurations = false)
        assertTrue(policy.onStarted())
    }
}
