package com.praveen.ridernotes.topics

import com.praveen.ridernotes.common.topic.TopicAttachmentFiles

/** Save the intended folder and heading while Android's document picker owns the screen. */
internal data class TopicAttachmentDraft(
    val groupId: String,
    val zipOnly: Boolean,
    val heading: String = "",
    val notes: String = "",
    val picking: Boolean = false,
    val error: String? = null
) : java.io.Serializable {
    fun forPicker(): TopicAttachmentDraft? =
        if (picking || heading.isBlank()) null else copy(heading = heading.trim(), picking = true, error = null)
}

/** Some document providers label ZIP files as generic binary data. Validate the chosen name too. */
internal object TopicAttachmentPicker {
    fun mimeTypes(zipOnly: Boolean): Array<String> = if (zipOnly) arrayOf(
        "application/zip",
        "application/x-zip",
        "application/x-zip-compressed",
        "multipart/x-zip",
        "application/octet-stream"
    ) else arrayOf("*/*")

    fun requireAcceptedName(displayName: String, zipOnly: Boolean) {
        require(!zipOnly || TopicAttachmentFiles.isZip(displayName)) {
            "Choose a ZIP archive with a .zip filename."
        }
    }
}
