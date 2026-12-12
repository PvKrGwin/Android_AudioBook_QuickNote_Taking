package com.praveen.ridernotes.voice

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log

/** Identifies the voice-command entry so it can play its session cues. */
internal object AssistantVoiceLaunch {
    internal const val VOICE_LAUNCHER = "com.praveen.ridernotes.voice.AssistantVoiceLauncher"
    private val googleAssistants = setOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.bard",
        "com.google.android.apps.googleassistant"
    )

    fun matches(activity: Activity, intent: Intent?, isNewIntent: Boolean = false): Boolean {
        if (intent?.action != Intent.ACTION_MAIN || !intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            return false
        }
        val caller = runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                    (if (isNewIntent) activity.currentCaller else activity.initialCaller).getPackage()
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !isNewIntent ->
                    activity.launchedFromPackage
                else -> activity.callingPackage
            }
        }.getOrNull()
        // The referrer only selects feedback. Every command goes through the usual
        // recognition and permission checks.
        val referrer = runCatching { activity.referrer }.getOrNull()
            ?.takeIf { it.scheme == "android-app" }?.host
        return hasVoiceOrigin(intent.component?.className, caller, referrer)
    }

    internal fun hasVoiceOrigin(component: String?, caller: String?, referrer: String?): Boolean =
        component == VOICE_LAUNCHER || (caller ?: referrer)?.let(googleAssistants::contains) == true

    fun setLauncherEnabled(context: Context, enabled: Boolean) {
        val component = ComponentName(context.packageName, VOICE_LAUNCHER)
        val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        runCatching {
            val packages = context.packageManager
            if (packages.getComponentEnabledSetting(component) != state) {
                packages.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }
        }.onFailure { Log.w("AssistantVoiceLaunch", "Could not update the voice launcher entry", it) }
    }
}
