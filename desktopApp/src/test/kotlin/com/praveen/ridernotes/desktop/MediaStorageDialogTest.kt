package com.praveen.ridernotes.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.praveen.ridernotes.common.MediaRetentionSettings
import com.praveen.ridernotes.common.MediaStorageDialog
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertTrue

class MediaStorageDialogTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cleanupActionsStayVisibleWithLongVerificationDetails() {
        var verifyClicked = false
        compose.setContent {
            MaterialTheme {
                MediaStorageDialog(
                    settings = MediaRetentionSettings(enabled = true, days = 5),
                    statistics = listOf("On this PC 9.0 MB", "Temporary cache 0 B", "Cloud 1 folder 7.9 MB", "Cloud 2 folder 7.9 MB"),
                    status = (1..20).joinToString("\n") { "Cloud 1 waiting for file $it" },
                    busy = false,
                    unmeteredLabel = "Unmetered connections only",
                    anyNetworkLabel = "Any connection",
                    onSave = {},
                    onRun = {},
                    onDownloadAll = {},
                    onDismiss = {},
                    onVerifyCloudDownload = { verifyClicked = true }
                )
            }
        }

        val inScrollableDetails = hasAnyAncestor(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        )
        for (label in listOf("Keep media for", "Check and free space now", "Verify Cloud 1 download…", "Download all media")) {
            compose.onNodeWithText(label).assert(!inScrollableDetails).assertIsDisplayed()
        }
        compose.onNodeWithText("Verify Cloud 1 download…").performClick()
        compose.runOnIdle { assertTrue(verifyClicked) }
    }
}
