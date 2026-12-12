package com.praveen.ridernotes.cloud

import android.net.Uri
import android.provider.DocumentsContract

/** Two SAF URI spellings can refer to one cloud folder, which is only one copy. */
internal fun sameLinkedCloudFolder(first: Uri?, second: Uri?): Boolean {
    if (first == null || second == null) return false
    if (first == second) return true
    if (first.scheme != "content" || second.scheme != "content" ||
        first.authority.isNullOrBlank() || !first.authority.equals(second.authority, ignoreCase = true)
    ) return false
    return runCatching {
        DocumentsContract.getTreeDocumentId(first) == DocumentsContract.getTreeDocumentId(second)
    }.getOrDefault(false)
}
