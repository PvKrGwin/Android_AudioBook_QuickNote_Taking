package com.praveen.ridernotes.common.topic

/** File presentation shared by Android and Windows; archives remain ordinary attachments. */
object TopicAttachmentFiles {
    private val generatedIdPrefix = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}_"
    )

    fun isZip(target: String?): Boolean = fileName(target).endsWith(".zip", ignoreCase = true)

    fun displayName(target: String?): String = fileName(target).replaceFirst(generatedIdPrefix, "")

    fun openMimeType(target: String?, reportedMimeType: String?): String =
        if (isZip(target)) "application/zip"
        else reportedMimeType?.trim()?.takeIf(String::isNotEmpty) ?: "*/*"

    private fun fileName(target: String?): String =
        target.orEmpty().replace('\\', '/').substringAfterLast('/')
}
