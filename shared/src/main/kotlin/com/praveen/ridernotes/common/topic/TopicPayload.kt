package com.praveen.ridernotes.common.topic

import org.json.JSONObject

private val optionalTopicStrings = setOf("parentId", "copiedFromPath", "text", "target", "additionalNotes", "richText",
    "attachmentName")

/** Android and PC can serialize the same Topic fields in a different order. */
internal fun equivalentTopicPayload(first: String?, second: String?): Boolean {
    if (first == null || second == null) return false
    return runCatching {
        val left = JSONObject(first)
        val right = JSONObject(second)
        val keys = left.keys().asSequence().toSet() + right.keys().asSequence()
        keys.all { key ->
            if (key in optionalTopicStrings) {
                left.optionalValue(key) == right.optionalValue(key)
            } else {
                left.has(key) == right.has(key) && left.opt(key) == right.opt(key)
            }
        }
    }.getOrDefault(false)
}

private fun JSONObject.optionalValue(key: String): Any? =
    opt(key).takeUnless { it === JSONObject.NULL || it is String && it.isBlank() }
