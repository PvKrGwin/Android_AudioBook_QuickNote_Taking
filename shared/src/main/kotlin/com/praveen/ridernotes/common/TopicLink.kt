package com.praveen.ridernotes.common

import java.io.File
import java.net.URI

object TopicLink {
    const val unavailable = "This link is invalid, missing, or no app can open it."

    fun parse(target: String?): URI {
        val uri = URI(target.orEmpty().trim())
        require(uri.isAbsolute && uri.rawSchemeSpecificPart.isNotBlank())
        when (uri.scheme.lowercase()) {
            "http", "https" -> require(!uri.rawAuthority.isNullOrBlank())
            "file" -> require(File(uri).exists())
        }
        return uri
    }
}
