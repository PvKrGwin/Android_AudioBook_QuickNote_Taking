package com.praveen.ridernotes.common

object CloudStorageFailure {
    const val resolution = "Changes are kept locally. Free up space in this cloud account, then retry sync."

    private val storageStatus = Regex(
        """\b(?:http(?:/\d(?:\.\d)?)?(?:\s+status)?|status(?:\s+code)?)\s*[:=]?\s*507\b|\b507\s+insufficient storage\b"""
    )

    fun isQuotaExceeded(error: Throwable): Boolean =
        generateSequence(error) { it.cause }
            .take(16)
            .any { isQuotaExceeded(it.message) }

    fun isQuotaExceeded(message: String?): Boolean {
        val reason = message.orEmpty().lowercase().replace('_', ' ').replace('-', ' ')
        return "storagequotaexceeded" in reason || "quotalimitreached" in reason ||
            "insufficientstoragespace" in reason || "quotaexceededexception" in reason ||
            "storage quota exceeded" in reason || "storage quota has been exceeded" in reason ||
            "storage quota has been reached" in reason || "storage quota limit reached" in reason ||
            "drive storage quota" in reason || "cloud storage is full" in reason ||
            "not enough cloud storage" in reason || "onedrive is full" in reason ||
            "google drive storage is full" in reason || storageStatus.containsMatchIn(reason)
    }

    fun message(error: Throwable): String =
        if (isQuotaExceeded(error)) resolution
        else error.message?.takeIf(String::isNotBlank) ?: error.javaClass.simpleName
}
