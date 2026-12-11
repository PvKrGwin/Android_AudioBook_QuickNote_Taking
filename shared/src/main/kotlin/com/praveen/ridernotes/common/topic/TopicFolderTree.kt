package com.praveen.ridernotes.common.topic

data class TopicFolderNode(val id: String, val name: String, val parentId: String?, val order: Int)

data class TopicFolderTransfer(
    val folders: List<TopicFolderNode>,
    val copiedFolderIds: Map<String, String>,
    val resultFolderId: String,
    val sourcePath: String,
    val destinationPath: String,
    val summary: String
)

object TopicFolderTree {
    // Independent edits merged by folder ID can leave a cycle or a missing parent.
    // Recover one root per disconnected branch without changing any folder or point ID.
    fun displacedRoots(folders: List<TopicFolderNode>): Set<String> {
        val byId = folders.associateBy { it.id }
        val resolved = mutableSetOf<String>()
        val roots = mutableSetOf<String>()
        for (folder in folders) {
            val ancestry = linkedSetOf<String>()
            var current: TopicFolderNode? = folder
            while (current != null && current.id !in resolved) {
                val currentId = current.id
                if (!ancestry.add(currentId)) {
                    roots.add(ancestry.dropWhile { it != currentId }.min())
                    break
                }
                val parentId = current.parentId ?: break
                if (parentId !in byId) {
                    roots.add(current.id)
                    break
                }
                current = byId[parentId]
            }
            resolved.addAll(ancestry)
        }
        return roots
    }

    fun subtreeIds(folders: List<TopicFolderNode>, sourceId: String): Set<String> {
        val children = folders.groupBy { it.parentId }
        val visited = linkedSetOf<String>()
        val pending = ArrayDeque<String>()
        pending.add(sourceId)
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (visited.add(id)) children[id].orEmpty().forEach { pending.add(it.id) }
        }
        return visited
    }

    fun path(folders: List<TopicFolderNode>, folderId: String?): String {
        val byId = folders.associateBy { it.id }
        val names = mutableListOf<String>()
        val visited = mutableSetOf<String>()
        var current = folderId
        while (current != null && visited.add(current)) {
            val folder = byId[current] ?: break
            names.add(folder.name)
            current = folder.parentId
        }
        return (listOf("Topics") + names.asReversed()).joinToString(" / ")
    }

    fun destinationError(
        folders: List<TopicFolderNode>,
        sourceId: String,
        destinationId: String?,
        copy: Boolean
    ): String? {
        val byId = folders.associateBy { it.id }
        val source = byId[sourceId] ?: return "The selected folder no longer exists."
        val visited = mutableSetOf<String>()
        var current = destinationId
        while (current != null) {
            if (current == sourceId) return "Choose a destination outside the selected folder."
            val parent = byId[current] ?: return "The destination folder no longer exists."
            if (!visited.add(current)) return "The destination folder has an invalid parent."
            current = parent.parentId
        }
        if (!copy && source.parentId == destinationId) return "This is already the folder's location."
        if (folders.any {
                it.parentId == destinationId && it.name.trim().equals(source.name.trim(), ignoreCase = true)
            }) {
            return "A folder named ${source.name} already exists here."
        }
        return null
    }

    fun transfer(
        folders: List<TopicFolderNode>,
        sourceId: String,
        destinationId: String?,
        copy: Boolean,
        newId: () -> String
    ): TopicFolderTransfer {
        destinationError(folders, sourceId, destinationId, copy)?.let { throw IllegalArgumentException(it) }
        val sourcePath = path(folders, sourceId)
        val destinationOrder = folders.filter { it.parentId == destinationId }.maxOfOrNull { it.order }
            ?.let { it.coerceAtMost(Int.MAX_VALUE - 1) + 1 } ?: 0
        val copiedIds = if (copy) subtreeIds(folders, sourceId).associateWith { newId() } else emptyMap()
        val resultId = copiedIds[sourceId] ?: sourceId
        val updatedFolders = if (copy) {
            val copies = folders.mapNotNull { folder ->
                val id = copiedIds[folder.id] ?: return@mapNotNull null
                if (folder.id == sourceId) {
                    folder.copy(id = id, parentId = destinationId, order = destinationOrder)
                } else {
                    folder.copy(id = id, parentId = copiedIds.getValue(folder.parentId.orEmpty()))
                }
            }
            folders + copies
        } else {
            folders.map { folder ->
                if (folder.id == sourceId) folder.copy(parentId = destinationId, order = destinationOrder) else folder
            }
        }
        val destinationPath = path(updatedFolders, resultId)
        val verb = if (copy) "copied" else "moved"
        return TopicFolderTransfer(
            updatedFolders, copiedIds, resultId, sourcePath, destinationPath,
            "Folder $verb from $sourcePath to $destinationPath"
        )
    }
}
