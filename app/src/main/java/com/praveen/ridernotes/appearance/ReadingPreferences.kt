package com.praveen.ridernotes.appearance

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

enum class ReadingMode(val label: String, val padding: Int, val gap: Int) {
    COMPACT("Compact list", 5, 3),
    COMFORT("Comfort list", 9, 5),
    DETAILED("Detailed cards", 12, 8)
}

enum class ReadingZoom(val label: String, val factor: Float) {
    SMALL("Small", .88f), MEDIUM("Medium", 1f), LARGE("Large", 1.18f), EXTRA_LARGE("Extra large", 1.38f)
}

enum class NoteOrder(val label: String) {
    NEWEST("Newest first"), OLDEST("Oldest first"), TITLE("Title A–Z")
}

data class ReadingSettings(
    val notesMode: ReadingMode = ReadingMode.COMFORT,
    val topicsMode: ReadingMode = ReadingMode.COMFORT,
    val notesZoom: ReadingZoom = ReadingZoom.MEDIUM,
    val topicsZoom: ReadingZoom = ReadingZoom.MEDIUM,
    val notesGrouped: Boolean = false,
    val noteOrder: NoteOrder = NoteOrder.NEWEST,
    val showPreview: Boolean = true,
    val showSource: Boolean = true,
    val showTimestamp: Boolean = true,
    val themeId: String = "soft-dark",
    val artworkStrength: Float = .60f,
    val startTab: Int = 1,
    val tapSound: Boolean = true,
    val tapVibration: Boolean = true,
    val startupMusic: Boolean = true
) {
    fun sanitized(): ReadingSettings = copy(
        artworkStrength = artworkStrength.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: .60f,
        startTab = startTab.takeIf { it in setOf(0, 1, 2, 3) } ?: 1,
        themeId = MobileThemeCatalog.find(themeId).id
    )
}

/** Local display choices only. Never marks notes dirty or changes the cloud journal. */
class ReadingPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rider_notes_appearance_m17", Context.MODE_PRIVATE)
    private inline fun <reified T : Enum<T>> value(key: String, fallback: T): T =
        runCatching { enumValueOf<T>(prefs.getString(key, fallback.name).orEmpty()) }.getOrDefault(fallback)

    var settings by mutableStateOf(ReadingSettings(
        notesMode = value("notes_mode", ReadingMode.COMFORT),
        topicsMode = value("topics_mode", ReadingMode.COMFORT),
        notesZoom = value("notes_zoom", ReadingZoom.MEDIUM),
        topicsZoom = value("topics_zoom", ReadingZoom.MEDIUM),
        notesGrouped = prefs.getBoolean("notes_grouped", false),
        noteOrder = value("note_order", NoteOrder.NEWEST),
        showPreview = prefs.getBoolean("preview", true),
        showSource = prefs.getBoolean("source", true),
        showTimestamp = prefs.getBoolean("timestamp", true),
        themeId = prefs.getString("theme", "soft-dark") ?: "soft-dark",
        artworkStrength = prefs.getFloat("artwork", .60f),
        startTab = prefs.getInt("start_tab", 1),
        tapSound = prefs.getBoolean("tap_sound", true),
        tapVibration = prefs.getBoolean("tap_vibration", true),
        startupMusic = prefs.getBoolean("startup_music", true)
    ).sanitized())
        private set

    fun update(transform: (ReadingSettings) -> ReadingSettings) {
        val next = transform(settings).sanitized()
        settings = next
        prefs.edit()
            .putString("notes_mode", next.notesMode.name).putString("topics_mode", next.topicsMode.name)
            .putString("notes_zoom", next.notesZoom.name).putString("topics_zoom", next.topicsZoom.name)
            .putBoolean("notes_grouped", next.notesGrouped).putString("note_order", next.noteOrder.name)
            .putBoolean("preview", next.showPreview).putBoolean("source", next.showSource)
            .putBoolean("timestamp", next.showTimestamp).putString("theme", next.themeId)
            .putFloat("artwork", next.artworkStrength).putInt("start_tab", next.startTab)
            .putBoolean("tap_sound", next.tapSound)
            .putBoolean("tap_vibration", next.tapVibration)
            .putBoolean("startup_music", next.startupMusic).apply()
    }

    fun expandedTopicIds(): Set<String> = prefs.getStringSet("expanded_topics", emptySet()).orEmpty().toSet()
    fun saveExpandedTopics(ids: Set<String>) {
        prefs.edit().putStringSet("expanded_topics", ids).apply()
    }
    fun collapsedDetailedTopics(): Set<String> = prefs.getStringSet("collapsed_detailed_topics", emptySet()).orEmpty().toSet()
    fun saveCollapsedDetailedTopics(ids: Set<String>) {
        prefs.edit().putStringSet("collapsed_detailed_topics", ids).apply()
    }

    fun expandedNoteSources(): Set<String> = prefs.getStringSet("expanded_sources", emptySet()).orEmpty().toSet()
    fun expandedNoteTitles(): Set<String> = prefs.getStringSet("expanded_titles", emptySet()).orEmpty().toSet()
    fun saveNoteGroups(sources: Set<String>, titles: Set<String>) {
        prefs.edit().putStringSet("expanded_sources", sources).putStringSet("expanded_titles", titles).apply()
    }
}

val LocalReadingPreferences = staticCompositionLocalOf<ReadingPreferences> {
    error("ReadingPreferences must be provided by the mobile appearance theme")
}
