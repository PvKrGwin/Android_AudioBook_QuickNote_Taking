package com.praveen.ridernotes.topics

import com.praveen.ridernotes.common.topic.TopicAttachmentFiles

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
