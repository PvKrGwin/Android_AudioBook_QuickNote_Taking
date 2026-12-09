package com.praveen.ridernotes.appearance

import com.praveen.ridernotes.media.androidMediaSourceNames

internal object NoteGrouping {
    private const val CHANNEL_SEPARATOR = '\u001F'
    private val directSources = setOf("Standalone", "Unknown source", "Metadata unavailable", "Unknown", "Unavailable")
    private val displayNames = (androidMediaSourceNames.values + directSources).associateBy { it.lowercase() }

    fun sourceLabel(source: String): String {
        val label = source.trim().ifEmpty { "Standalone" }
        val lookup = label.lowercase()
        return androidMediaSourceNames[lookup] ?: displayNames[lookup] ?: label
    }

    fun hasTitleGroups(source: String): Boolean = sourceLabel(source) !in directSources

    fun isYouTube(source: String): Boolean = when (sourceLabel(source)) {
        "YouTube", "YouTube Music" -> true
        else -> false
    }

    fun titleKey(source: String, title: String, author: String?): String {
        val name = title.trim().ifEmpty { "Untitled" }
        val channel = author.orEmpty().trim()
        return if (isYouTube(source) && channel.isNotEmpty()) "$name$CHANNEL_SEPARATOR$channel" else name
    }

    fun titleLabel(source: String, key: String): String {
        if (!isYouTube(source)) return key
        val title = key.substringBefore(CHANNEL_SEPARATOR)
        val channel = key.substringAfter(CHANNEL_SEPARATOR, "")
        return if (channel.isEmpty()) title else "$title · $channel"
    }

    fun <T> byLabel(notes: Iterable<T>, label: (T) -> String): Map<String, List<T>> =
        notes.groupByTo(sortedMapOf(String.CASE_INSENSITIVE_ORDER)) { label(it).trim() }

    fun <T> byLatestRecording(
        titles: Map<String, List<T>>,
        newestFirst: Boolean,
        recordedAt: (T) -> Long
    ): List<Map.Entry<String, List<T>>> {
        val latestRecordingTimes = titles.mapValues { (_, notes) -> notes.maxOf(recordedAt) }
        val newestTitles = titles.entries.sortedByDescending { latestRecordingTimes.getValue(it.key) }
        return if (newestFirst) newestTitles else newestTitles.asReversed()
    }

    fun sameLabel(first: String?, second: String?): Boolean =
        first?.trim().equals(second?.trim(), ignoreCase = true)

    // Older saved keys used the original source spelling and a trailing separator for an unknown channel.
    private fun expansionKey(key: String): String {
        val source = sourceLabel(key.substringBefore("::"))
        if ("::" !in key) return source
        val stored = key.substringAfter("::")
        val title = if (isYouTube(source)) {
            titleKey(source, stored.substringBefore(CHANNEL_SEPARATOR), stored.substringAfter(CHANNEL_SEPARATOR, ""))
        } else stored.trim()
        return "$source::$title"
    }

    fun isExpanded(saved: Set<String>, key: String): Boolean {
        if (key in saved) return true
        val canonical = expansionKey(key)
        return saved.any { sameLabel(expansionKey(it), canonical) }
    }

    fun setExpanded(saved: Set<String>, key: String, expanded: Boolean): Set<String> {
        val canonical = expansionKey(key)
        val result = saved.filterNotTo(mutableSetOf()) { sameLabel(expansionKey(it), canonical) }
        if (expanded) result.add(canonical)
        return result
    }
}
