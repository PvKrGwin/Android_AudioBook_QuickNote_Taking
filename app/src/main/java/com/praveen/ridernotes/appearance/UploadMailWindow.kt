package com.praveen.ridernotes.appearance

import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.praveen.ridernotes.cloud.CloudSyncManager
import com.praveen.ridernotes.common.UploadMailOverlay
import com.praveen.ridernotes.common.UploadMailState

internal fun canAnimateUpload(state: CloudSyncManager.SyncState, motionEnabled: Boolean) =
    motionEnabled && state == CloudSyncManager.SyncState.COMPLETED

/** One decorative application sub-window for every tab and open dialog. No
 * dimming, touch target, keyboard focus, back interception or external overlay. */
@Composable
internal fun UploadMailWindow(state: UploadMailState) {
    if (state.request == null) return
    Popup(properties = PopupProperties(
        flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        inheritSecurePolicy = true,
        dismissOnBackPress = false,
        dismissOnClickOutside = false,
        excludeFromSystemGesture = false,
        usePlatformDefaultWidth = false
    )) {
        UploadMailOverlay(state, Modifier.fillMaxSize())
    }
}
