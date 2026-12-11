package com.praveen.ridernotes.common.topic

import org.json.JSONObject

internal fun equivalentTopicFolderPayload(first: String?, second: String?): Boolean {
    if (first == null || second == null) return false
    return runCatching {
        val left = JSONObject(first)
        val right = JSONObject(second)
        val keys = left.keys().asSequence().toSet() + right.keys().asSequence()
        keys.all { key ->
            when (key) {
                "parentId", "copiedFromPath" -> left.optionalValue(key) == right.optionalValue(key)
                else -> left.opt(key) == right.opt(key)
            }
        }
    }.getOrDefault(false)
}

private fun JSONObject.optionalValue(key: String): Any? =
    opt(key).takeUnless { it === JSONObject.NULL }
