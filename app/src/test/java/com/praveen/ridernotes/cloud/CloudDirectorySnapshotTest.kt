package com.praveen.ridernotes.cloud

import org.junit.Assert.*
import org.junit.Test

class CloudDirectorySnapshotTest {
    private fun file(id: String, name: String = id) = CloudDirectoryEntry(id, name, "application/octet-stream")

    @Test fun manyNamedLookupsUseOneProviderSnapshotAndVerificationLoadsFresh() {
        var queries = 0
        var rows = (0 until 1_000).map { file("id-$it", "file-$it") }
        fun query(): CloudDirectoryRows { queries++; return CloudDirectoryRows(rows) }
        val before = CloudDirectorySnapshot.load(::query)
        val originals = listOf("file-2", "file-500", "file-999", "new-file")
            .associateWith { before.file(it)?.documentId }
        assertEquals(1, queries)
        repeat(30) { assertEquals("id-500", before.file("file-500")?.documentId) }
        assertEquals(1, queries)
        CloudDirectorySnapshot.load(::query).requireUnchanged(originals)
        assertEquals(2, queries)
        rows = rows.filterNot { it.name == "file-500" } + file("replacement-id", "file-500")
        assertThrows(CloudRevisionNotReady::class.java) {
            CloudDirectorySnapshot.load(::query).requireUnchanged(originals)
        }
        assertEquals(3, queries)
    }

    @Test fun freshChecksRejectNewMissingDuplicateAndWrongTypeCanonicalFiles() {
        val expected = mapOf("index" to "original", "new" to null)
        for (rows in listOf(
            listOf(file("original", "index"), file("other", "new")),
            emptyList(),
            listOf(file("original", "index"), file("duplicate", "index")),
            listOf(CloudDirectoryEntry("original", "index", "vnd.android.document/directory"))
        )) assertThrows(CloudRevisionNotReady::class.java) {
            CloudDirectorySnapshot.load { CloudDirectoryRows(rows) }.requireUnchanged(expected)
        }
    }

    @Test fun incompleteProviderResultsCannotBeMistakenForAnEmptyFolder() {
        assertThrows(CloudRevisionNotReady::class.java) {
            CloudDirectorySnapshot.load { CloudDirectoryRows(emptyList(), loading = true) }
        }
        val rows = mutableListOf(file("original", "index"))
        val snapshot = CloudDirectorySnapshot.load { CloudDirectoryRows(rows) }
        rows.clear()
        assertEquals("original", snapshot.file("index")?.documentId)
    }
}
