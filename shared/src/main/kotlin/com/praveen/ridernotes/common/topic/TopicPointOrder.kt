package com.praveen.ridernotes.common.topic

import org.json.JSONObject

/**
 * A user exchanges display positions, never the timestamps on the actual points.
 * The position is valid until the item or its placement is edited. Keep the
 * original ID tie-breaker too, for legacy rows with identical dates and order.
 */
data class TopicPointPosition(
    val forEditAt: Long,
    val sortEditedAt: Long,
    val sortCreatedAt: Long,
    val sortId: String
) {
    internal fun writeTo(json: JSONObject) {
        json.put("positionForEdit", forEditAt).put("positionEdited", sortEditedAt)
            .put("positionCreated", sortCreatedAt).put("positionId", sortId)
    }

    companion object {
        internal fun read(json: JSONObject): TopicPointPosition? {
            if (!json.has("positionForEdit")) return null
            return runCatching {
                TopicPointPosition(json.getLong("positionForEdit"), json.getLong("positionEdited"),
                    json.getLong("positionCreated"), json.getString("positionId"))
            }.getOrNull()
        }
    }
}

/** Both clients use this exact ordering for display and for moving points. */
internal data class TopicPointRow<T>(
    val value: T, val id: String, val groupId: String, val order: Int,
    val editedAt: Long, val createdAt: Long, val position: TopicPointPosition?
) {
    val natural = TopicPointPosition(editedAt, editedAt, createdAt, id)
    val current = position?.takeIf { it.forEditAt == editedAt } ?: natural

    fun positionFrom(other: TopicPointRow<T>): TopicPointPosition? =
        other.current.copy(forEditAt = editedAt).takeUnless { it == natural }
}

internal class TopicPointOrder<T>(private val row: (T) -> TopicPointRow<T>) {
    private val byPosition = compareByDescending<TopicPointRow<T>> { it.current.sortEditedAt }
        .thenByDescending { it.current.sortCreatedAt }.thenBy { it.order }
        .thenBy { it.current.sortId }.thenBy { it.id }

    fun sorted(values: List<T>): List<T> = values.map(row).sortedWith(byPosition).map { it.value }

    /** A filter can hide intervening rows. Exchange only the two visible slots.
     * A stale tap cannot reverse a completed move or cross a folder boundary. */
    fun move(
        values: List<T>, placementId: String, delta: Int, neighborId: String?,
        update: (T, Int, TopicPointPosition?) -> T
    ): List<T> {
        if (delta != -1 && delta != 1) return values
        val rows = values.map(row)
        val source = rows.firstOrNull { it.id == placementId } ?: return values
        val siblings = rows.filter { it.groupId == source.groupId }.sortedWith(byPosition)
        val from = siblings.indexOfFirst { it.id == placementId }
        val to = if (neighborId == null) from + delta else siblings.indexOfFirst { it.id == neighborId }
        val target = siblings.getOrNull(to) ?: return values
        if (to.compareTo(from) != delta) return values
        return rows.map {
            when (it.id) {
                source.id -> update(it.value, target.order, source.positionFrom(target))
                target.id -> update(it.value, source.order, target.positionFrom(source))
                else -> it.value
            }
        }
    }
}
