package com.praveen.ridernotes.common

import org.json.JSONObject
import java.util.UUID

/** Immutable per-request sidecar; no note contents or arbitrary local paths. */
data class CloudRepairRequest(
    val requestId: String,
    val requesterId: String,
    val revisionId: String,
    val relativePath: String,
    val sha256: String,
    val sizeBytes: Long,
    val createdAt: Long
) {
    val fileName get() = "$REQUEST_PREFIX$requestId.json"
    val responseName get() = "$RESPONSE_PREFIX$requestId.json"

    fun encode(): String = JSONObject()
        .put("schemaVersion", 2)
        .put("requestId", requestId)
        .put("requesterId", requesterId)
        .put("revisionId", revisionId)
        .put("relativePath", relativePath)
        .put("sha256", sha256)
        .put("sizeBytes", sizeBytes)
        .put("createdAt", createdAt)
        .toString()

    fun response(responder: String): String = JSONObject()
        .put("schemaVersion", 2).put("requestId", requestId)
        .put("sha256", sha256).put("responderId", responder)
        .put("status", "STAGED").toString()

    fun acknowledged(text: String?): Boolean = runCatching {
        if (text == null) return false
        val json = JSONObject(text)
        json.getInt("schemaVersion") == 2 && json.getString("requestId") == requestId &&
            json.getString("sha256") == sha256 && json.getString("status") == "STAGED"
    }.getOrDefault(false)

    fun matches(revision: String, path: String?, hash: String?, size: Long?): Boolean =
        revisionId == revision && relativePath == path && sha256 == hash && sizeBytes == size

    companion object {
        const val REQUEST_PREFIX = "RiderNotes_Repair_Request_"
        const val RESPONSE_PREFIX = "RiderNotes_Repair_Response_"
        const val MAX_BYTES = 4096
        const val RETRY_INTERVAL_MS = 5 * 60 * 1000L
        const val MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000L
        private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val hashPattern = Regex("[0-9a-f]{64}")

        fun validPath(path: String): Boolean =
            path.length in 1..1024 && (path.startsWith("recordings/") || path.startsWith("topic_library/")) &&
                path.split('/').all { it.isNotBlank() && it != "." && it != ".." } &&
                '\\' !in path && ':' !in path && path.none { it.isISOControl() }

        fun isRequest(name: String): Boolean =
            name.startsWith(REQUEST_PREFIX) && name.endsWith(".json") &&
                uuid.matches(name.removePrefix(REQUEST_PREFIX).removeSuffix(".json"))

        fun create(
            requester: String, revision: String, path: String, hash: String, size: Long,
            now: Long = System.currentTimeMillis()
        ): CloudRepairRequest {
            require(uuid.matches(requester) && revision.isNotBlank() && revision.length <= 128)
            require(validPath(path) && hashPattern.matches(hash) && size >= 0)
            // Stable in a short time window to avoid a new cloud file on each UI retry.
            // A later window permits a fresh request if the provider still cannot deliver.
            val key = listOf(requester, revision, path, hash, size.toString(), (now / RETRY_INTERVAL_MS).toString())
                .joinToString("\n")
            return CloudRepairRequest(UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString(),
                requester, revision, path, hash, size, now)
        }

        fun decode(text: String, name: String, now: Long = System.currentTimeMillis()): CloudRepairRequest? = runCatching {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES && isRequest(name))
            val json = JSONObject(text)
            require(json.getInt("schemaVersion") == 2)
            val request = CloudRepairRequest(json.getString("requestId"), json.getString("requesterId"),
                json.getString("revisionId"), json.getString("relativePath"), json.getString("sha256"),
                json.getLong("sizeBytes"), json.getLong("createdAt"))
            require(request.fileName == name && uuid.matches(request.requesterId))
            require(request.revisionId.isNotBlank() && request.revisionId.length <= 128)
            require(validPath(request.relativePath) && hashPattern.matches(request.sha256) && request.sizeBytes >= 0)
            require(request.createdAt >= now - MAX_AGE_MS && request.createdAt <= now + 24 * 60 * 60 * 1000L)
            request
        }.getOrNull()
    }
}
