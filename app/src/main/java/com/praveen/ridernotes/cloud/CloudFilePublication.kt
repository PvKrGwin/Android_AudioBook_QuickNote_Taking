package com.praveen.ridernotes.cloud

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID

/** Promote already verified siblings without destroying the preceding publication on failure. */
internal class CloudFilePromotion<T>(
    val name: String,
    val rollbackName: String,
    var staged: T?,
    val original: T?
) {
    var previous: T? = null
    var published: T? = null
}

internal fun <T> promoteVerifiedCloudFiles(
    files: List<CloudFilePromotion<T>>,
    rename: (T, String) -> T,
    delete: (T) -> Unit,
    verifyName: (T, String) -> Unit
) {
    try {
        files.forEach { file ->
            file.previous = file.original?.let { rename(it, file.rollbackName) }
            val published = rename(requireNotNull(file.staged), file.name)
            file.staged = null
            file.published = published
            verifyName(published, file.name)
        }
    } catch (error: Exception) {
        files.asReversed().forEach { file ->
            try {
                file.published?.let(delete)
                file.previous?.let { rename(it, file.name) }
            } catch (rollbackError: Exception) {
                // Retain a previous copy if the provider refuses to restore its name.
                error.addSuppressed(rollbackError)
            }
        }
        throw error
    }
    files.forEach { file -> file.previous?.let { runCatching { delete(it) } } }
}

internal object CloudFilePublication {
    private const val PENDING_PREFIX = "RiderNotes-pending-"
    private const val PREVIOUS_PREFIX = "RiderNotes-previous-"

    fun isTransactionFile(name: String): Boolean =
        name.startsWith(PENDING_PREFIX) || name.startsWith(PREVIOUS_PREFIX)

    data class Source(
        val name: String,
        val mimeType: String,
        val expectedBytes: Long? = null,
        val expectedSha256: String? = null,
        val open: () -> InputStream
    )
    private val checksumSink = object : OutputStream() {
        override fun write(value: Int) = Unit
        override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
    }

    fun publish(
        context: Context,
        root: DocumentFile,
        sources: List<Source>,
        beforePublish: (String) -> Unit = {},
        timings: CloudUploadTimings? = null,
        checkCanContinue: () -> Unit
    ) {
        val resolver = context.contentResolver
        fun <T> timed(phase: CloudUploadTimings.Phase, block: () -> T): T =
            if (timings == null) block() else timings.measure(phase, block)
        val files = mutableListOf<CloudFilePromotion<Uri>>()
        val transaction = UUID.randomUUID().toString()
        val stagedPrefix = "$PENDING_PREFIX$transaction-"
        fun delete(uri: Uri) {
            check(DocumentsContract.deleteDocument(resolver, uri)) { "Could not clear the staged cloud file." }
        }
        try {
            val originals = timed(CloudUploadTimings.Phase.CHECKING) { CloudDirectorySnapshot.query(context, root.uri) }
            sources.forEachIndexed { index, source ->
                checkCanContinue()
                val old = originals.file(source.name)?.uriIn(root.uri)
                val staged = timed(CloudUploadTimings.Phase.SENDING) {
                    DeltaCloudTransport.createFile(context, root, source.mimeType, "$stagedPrefix$index")
                }
                files += CloudFilePromotion(source.name, "$PREVIOUS_PREFIX$transaction-$index", staged, old)
                val digest = MessageDigest.getInstance("SHA-256")
                val size = timed(CloudUploadTimings.Phase.SENDING) {
                    DigestInputStream(source.open(), digest).use { input ->
                        requireNotNull(resolver.openOutputStream(staged, "wt")).use { output ->
                            copyWhileUploadActive(input, output, checkCanContinue)
                        }
                    }
                }
                val sentHash = digest.digest()
                check((source.expectedBytes == null || size == source.expectedBytes) &&
                    (source.expectedSha256 == null || sentHash.joinToString("") { "%02x".format(it) } == source.expectedSha256)) {
                    "Local file changed during upload: ${source.name}. Retry to sync the newer file."
                }
                val readbackDigest = MessageDigest.getInstance("SHA-256")
                val readbackSize = timed(CloudUploadTimings.Phase.VERIFYING) {
                    DigestInputStream(requireNotNull(resolver.openInputStream(staged)), readbackDigest).use { input ->
                        copyWhileUploadActive(input, checksumSink, checkCanContinue)
                    }
                }
                check(size == readbackSize && sentHash.contentEquals(readbackDigest.digest())) {
                    "Cloud did not return the exact bytes for ${source.name}. Retry before using this backup."
                }
            }
            checkCanContinue()
            timed(CloudUploadTimings.Phase.PUBLISHING) {
                beforePublish(stagedPrefix)
                // This must be fresh: never reuse the pre-staging snapshot for conflict checks.
                CloudDirectorySnapshot.query(context, root.uri).requireUnchanged(
                    files.associate { it.name to it.original?.let(DocumentsContract::getDocumentId) }
                )
                promoteVerifiedCloudFiles(
                    files,
                    rename = { uri, name ->
                        requireNotNull(DocumentsContract.renameDocument(resolver, uri, name)) {
                            "The cloud provider could not safely publish $name."
                        }
                    },
                    delete = ::delete,
                    verifyName = { uri, name ->
                        val published = CloudDirectorySnapshot.query(context, root.uri).file(name)
                        check(published?.documentId == DocumentsContract.getDocumentId(uri)) {
                            "The cloud provider did not confirm the published name $name."
                        }
                    }
                )
            }
        } finally {
            if (files.any { it.staged != null }) {
                // A provider can throw after renaming a stable document ID. Clear only names
                // still in this transaction's staging area, never a document now canonical.
                runCatching {
                    CloudDirectorySnapshot.query(context, root.uri).entries.filter { it.name.startsWith(stagedPrefix) }
                        .forEach { runCatching { delete(it.uriIn(root.uri)) } }
                }
            }
        }
    }
}

internal fun copyWhileUploadActive(input: InputStream, output: OutputStream, checkCanContinue: () -> Unit): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    var nextCheck = 0L
    while (true) {
        if (total >= nextCheck) {
            checkCanContinue()
            nextCheck = total + 1024 * 1024
        }
        val count = input.read(buffer)
        if (count < 0) return total
        output.write(buffer, 0, count)
        total += count
    }
}
