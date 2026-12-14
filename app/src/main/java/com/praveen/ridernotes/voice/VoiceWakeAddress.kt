package com.praveen.ridernotes.voice

import java.util.Locale

/** Spoken addresses and native keyword labels shared by command parsing and diagnostics. */
internal enum class VoiceWakeAddress(
    private val keywordStem: String,
    private val spokenTitle: String,
    internal val spokenNames: List<String>
) {
    CHIT_CHAT("chit_chat", "Chit-Chat", listOf("chit chat", "chitchat")),
    TIK_TIK("tik_tik", "Tik-Tik", listOf("tik", "tick", "tic").flatMap { first ->
        listOf("tik", "tick", "tic").flatMap { second -> listOf("$first $second", "$first$second") }
    }),
    PANDA("panda", "Panda", listOf("panda", "ponda", "pound", "pan")),
    HEY("hey", "Hey", listOf("hey")),
    RIDER("rider", "Rider", listOf("rider", "writer", "write at", "right at", "right or", "write or",
        "raider", "ridar", "radar", "wider"));

    val wakeKeyword: String get() = "${keywordStem}_wake"
    val backKeyword: String get() = "${keywordStem}_back"
    val stopKeyword: String get() = "${keywordStem}_notes_stop"
    val exitKeyword: String get() = "${keywordStem}_notes_exit"
    val displayName: String get() = "$spokenTitle Notes"

    companion object {
        /** Only the recording wake gate may authorize this native command-window label. */
        const val RECORDING_STOP_COMMAND_KEYWORD = "recording_stop_command"
        const val RECORDING_EXIT_COMMAND_KEYWORD = "recording_exit_command"
        val noteVariants = listOf("notes", "nodes", "nuts", "nots", "note", "nudes")
        internal val addressedPrefixes by lazy {
            values().flatMap { address ->
                address.spokenNames.flatMap { name -> noteVariants.map { "$name $it " } }
            }
        }
        internal val shortBackPrefixes by lazy {
            values().flatMap { address -> address.spokenNames.map { "$it " } }
        }

        private fun normalizedKeyword(keyword: String?): String = keyword.orEmpty().trim().lowercase(Locale.ROOT)

        fun fromKeyword(keyword: String?): VoiceWakeAddress? {
            val label = normalizedKeyword(keyword)
            return values().firstOrNull {
                label == it.wakeKeyword || label == it.backKeyword || label == it.stopKeyword || label == it.exitKeyword
            }
        }

        fun isWakeKeyword(keyword: String?): Boolean =
            fromKeyword(keyword)?.wakeKeyword == normalizedKeyword(keyword)

        fun isBackKeyword(keyword: String?): Boolean =
            fromKeyword(keyword)?.backKeyword == normalizedKeyword(keyword)

        fun isStopKeyword(keyword: String?): Boolean =
            fromKeyword(keyword)?.stopKeyword == normalizedKeyword(keyword)

        fun isExitKeyword(keyword: String?): Boolean =
            fromKeyword(keyword)?.exitKeyword == normalizedKeyword(keyword)

        fun displayForKeyword(keyword: String?): String? {
            val address = fromKeyword(keyword) ?: return null
            return when (normalizedKeyword(keyword)) {
                address.backKeyword -> "${address.spokenTitle} Back"
                address.stopKeyword -> "${address.displayName} Stop"
                address.exitKeyword -> "${address.displayName} Exit"
                else -> address.displayName
            }
        }
    }
}
