package com.praveen.ridernotes.common.topic

/** File presentation shared by Android and Windows; archives remain ordinary attachments. */
object TopicAttachmentFiles {
    private val generatedIdPrefix = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}_"
    )

    fun isZip(target: String?): Boolean = fileName(target).endsWith(".zip", ignoreCase = true)

    fun displayName(target: String?): String = fileName(target).replaceFirst(generatedIdPrefix, "")

    /** Stored targets may contain sanitized characters and a replacement ID. */
    fun displayName(target: String?, originalName: String?): String =
        originalName?.takeIf { it.isNotBlank() } ?: displayName(target)

    fun requireHeading(input: String): String =
        input.trim().also { require(it.isNotBlank()) { "Enter a heading for this attachment." } }

    fun openMimeType(target: String?, reportedMimeType: String?): String =
        if (isZip(target)) "application/zip"
        else reportedMimeType?.trim()?.takeIf(String::isNotEmpty) ?: "*/*"

    private fun fileName(target: String?): String =
        target.orEmpty().replace('\\', '/').substringAfterLast('/')
}
