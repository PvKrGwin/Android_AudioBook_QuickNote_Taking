package com.praveen.ridernotes.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

internal sealed interface VoiceCommand {
    data object Record : VoiceCommand
    data object RecordStandalone : VoiceCommand
    data object Pause : VoiceCommand
    data object Play : VoiceCommand
    data object VolumeUp : VoiceCommand
    data object VolumeDown : VoiceCommand
    data object Stop : VoiceCommand
    data object ExitHandsFree : VoiceCommand
    data object RequestRewindDuration : VoiceCommand
    data class Rewind(val seconds: Int) : VoiceCommand

    companion object {
        const val DEFAULT_REWIND_SECONDS = 10

        private val separators = Regex("[\\p{P}\\s]+")
        private val signedNumber = Regex("(?:^|\\s)[+\\-−]\\s*\\d")
        private val backVerbs = listOf("back", "bag", "pack")
        private val recordNoteCommands by lazy {
            // These are commands inside a wake window or after a full address,
            // never extra ambient wake phrases or standalone recording verbs.
            listOf("take", "talk", "cake", "bake", "make", "wake", "lake", "rate")
                .flatMap { verb -> VoiceWakeAddress.noteVariants.map { "$verb $it" } }.toSet()
        }
        private val spokenSeconds = mapOf(
            "ten" to 10,
            "twenty" to 20, "twenny" to 20, "twentie" to 20, "twen tee" to 20, "twen tea" to 20,
            "plenty" to 20, "twin tea" to 20, "twin tee" to 20,
            "thirty" to 30, "thirtee" to 30, "thurty" to 30, "thir tee" to 30, "thir tea" to 30,
            "thirsty" to 30, "dirty" to 30,
            "forty" to 40, "fourty" to 40, "fortie" to 40, "four tea" to 40, "four tee" to 40,
            "for tea" to 40, "for tee" to 40, "forest" to 40, "forrest" to 40,
            "fifty" to 50, "fitty" to 50, "fiftie" to 50, "fiftee" to 50, "fif tea" to 50, "fif tee" to 50,
            "sixty" to 60, "sixtie" to 60, "sixtee" to 60, "six tea" to 60, "six tee" to 60
        )
        // Literal whole-amount aliases are used only after Back/Rewind or in an
        // armed amount window. Teen numbers and extra words must never be guessed.
        private val duration = Regex(
            "(10|20|30|40|50|60|${spokenSeconds.keys.joinToString("|") { Regex.escape(it) }})(?: ?(?:s|secs?|seconds?))?"
        )

        fun parse(phrase: String?): VoiceCommand? {
            val words = addressedWords(phrase) ?: return parseShortBack(phrase)
            return parseCommandWords(words)
        }

        private fun parseCommandWords(words: String): VoiceCommand? =
            when (words) {
                "pause", "pause playback", "bus", "bose", "boss", "browse", "puss",
                "wait", "weight", "way", "eight", "ate", "8" -> Pause
                "play", "clay", "pray", "prey", "resume", "resume playback",
                "start", "star", "presume", "continue" -> Play
                // Accept complete phrases, including joined/plural words and
                // the observed Sound-to-Song transcription; never infer direction.
                "sound up", "volume up", "soundup", "volumeup", "sounds up", "volumes up",
                "song up", "songs up" -> VolumeUp
                // These Down spellings were observed in command diagnostics.
                // Keep them scoped to a complete sound/volume phrase.
                "sound down", "sounddown", "sounds down",
                "sound don", "sound done", "sound den", "sounds don", "sounds done", "sounds den",
                "song down", "songs down", "song don", "song done", "song den",
                "songs don", "songs done", "songs den",
                "volume down", "volumedown", "volumes down",
                "volume don", "volume done", "volume den", "volumes don", "volumes done", "volumes den" -> VolumeDown
                "record", "record a note", "record note" -> Record
                in recordNoteCommands -> Record
                "record a standalone note", "record a stand alone note" -> RecordStandalone
                "stop", "stop recording", "top", "top recording", "end", "end recording" -> Stop
                "exit", "ex it", "eggs it", "egg sit", "eggsit", "exsit", "exist" -> ExitHandsFree
                else -> parseRewindWords(words, "rewind") ?: parseBackWords(words)
            }

        /** The shorter address is a dedicated Back shortcut, never a general command prefix. */
        fun parseShortBack(phrase: String?): VoiceCommand? {
            val normalized = normalizedWords(phrase) ?: return null
            val prefix = VoiceWakeAddress.shortBackPrefixes.firstOrNull { normalized.startsWith(it) } ?: return null
            return parseBackWords(normalized.removePrefix(prefix))
        }

        /** Inside a confirmed wake window, accept either the bare command or a full addressed phrase. */
        fun parseAfterWake(phrase: String?): VoiceCommand? {
            return parse(phrase) ?: normalizedWords(phrase)?.let(::parseCommandWords)
        }

        /** A pending Back amount accepts a supported duration or the explicit Exit command. */
        fun parseRewindDuration(phrase: String?): VoiceCommand? {
            val words = normalizedWords(phrase) ?: return null
            parseSeconds(words)?.let { return Rewind(it) }
            // Repeating "Back twenty" or its address is also safe. Exit can end
            // the session here; other command aliases (especially Eight/Wait)
            // never escape this duration stage.
            return parseAfterWake(phrase)?.takeIf { it is Rewind || it == ExitHandsFree }
        }

        private fun addressedWords(phrase: String?): String? {
            val normalized = normalizedWords(phrase) ?: return null
            val prefix = VoiceWakeAddress.addressedPrefixes.firstOrNull { normalized.startsWith(it) } ?: return null
            return normalized.removePrefix(prefix)
        }

        private fun normalizedWords(phrase: String?): String? {
            val text = phrase.orEmpty()
            // Punctuation normalization must not turn a signed amount into a valid positive one.
            if (signedNumber.containsMatchIn(text)) return null
            return text.lowercase(Locale.ROOT).replace(separators, " ").trim()
        }

        private fun parseBackWords(words: String): VoiceCommand? =
            backVerbs.firstNotNullOfOrNull { parseRewindWords(words, it) }

        private fun parseRewindWords(words: String, verb: String): VoiceCommand? = when {
            words == verb -> RequestRewindDuration
            words.startsWith("$verb ") -> words.removePrefix("$verb ")
                .let(::parseSeconds)?.let(::Rewind)
            else -> null
        }

        private fun parseSeconds(words: String): Int? =
            duration.matchEntire(words)?.groupValues?.get(1)?.let { it.toIntOrNull() ?: spokenSeconds[it] }
    }
}

/** One utterance per foreground session. Always uses the on-device recognizer. */
internal class VoiceCommandListener(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var timeout: Runnable? = null
    private var silentRetry: Runnable? = null

    fun listen(
        onResult: (VoiceCommand?) -> Unit,
        onTimeout: (heardResponse: Boolean) -> Unit,
        onFailure: (String) -> Unit,
        durationOnly: Boolean = false
    ) {
        cancel()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !isAvailable(context)) {
            onFailure("On-device voice commands are unavailable on this phone.")
            return
        }
        val active = try {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } catch (_: RuntimeException) {
            onFailure("On-device voice commands could not start.")
            return
        }
        recognizer = active
        val deadline = SystemClock.elapsedRealtime() + if (durationOnly) 15_000L else LISTEN_MS
        var heardSpeech = false
        // Keep answer activity across Android's silent recognizer restarts.
        // A late or unrecognized spoken amount must not become a default seek.
        var heardResponse = false
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            .apply {
                // Supported Android recognizers may use these optional phrase
                // hints. A pending rewind amount must keep its numeric context.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !durationOnly) {
                    putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS,
                        arrayListOf("sound up", "sound down", "volume up", "volume down",
                            "play", "resume", "start", "continue", "stop", "record", "take notes"))
                }
            }

        fun finish() {
            if (recognizer === active) cancel()
        }

        fun retrySilentDurationWindow(): Boolean {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (!durationOnly || remaining <= 0L || recognizer !== active) return false
            silentRetry?.let(handler::removeCallbacks)
            silentRetry = Runnable {
                silentRetry = null
                if (recognizer !== active) return@Runnable
                if (SystemClock.elapsedRealtime() >= deadline) {
                    finish()
                    onTimeout(heardResponse)
                    return@Runnable
                }
                heardSpeech = false
                try {
                    active.startListening(request)
                } catch (_: RuntimeException) {
                    finish()
                    onFailure("On-device voice commands could not restart.")
                }
            }.also { handler.postDelayed(it, minOf(100L, remaining)) }
            return true
        }

        try {
            active.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    if (recognizer !== active) return
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!phrase.isNullOrBlank()) heardResponse = true
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        finish()
                        onTimeout(heardResponse)
                        return
                    }
                    if (durationOnly && phrase.isNullOrBlank() && !heardResponse && retrySilentDurationWindow()) return
                    finish()
                    onResult(if (durationOnly) VoiceCommand.parseRewindDuration(phrase) else VoiceCommand.parse(phrase))
                }

                override fun onError(error: Int) {
                    if (recognizer !== active) return
                    if (SystemClock.elapsedRealtime() >= deadline &&
                        (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH)) {
                        finish()
                        onTimeout(heardResponse)
                        return
                    }
                    if ((error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                            (error == SpeechRecognizer.ERROR_NO_MATCH && !heardSpeech)) &&
                        retrySilentDurationWindow()) return
                    finish()
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> onResult(null)
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onTimeout(heardResponse)
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            onFailure("On-device English recognition is unavailable. Check your Android speech settings.")
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            onFailure("Allow microphone access to use voice commands.")
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_AUDIO ->
                            onFailure("Microphone is busy. Wait for the assistant to finish, then try again.")
                        else -> onFailure("On-device voice commands could not start.")
                    }
                }

                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() {
                    if (recognizer === active) {
                        heardSpeech = true
                        heardResponse = true
                    }
                }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            active.startListening(request)
            if (recognizer === active) {
                timeout = Runnable {
                    if (recognizer === active) {
                        finish()
                        onTimeout(heardResponse)
                    }
                }.also { handler.postDelayed(it, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)) }
            }
        } catch (_: RuntimeException) {
            finish()
            onFailure("On-device voice commands could not start.")
        }
    }

    fun cancel() {
        silentRetry?.let(handler::removeCallbacks)
        silentRetry = null
        timeout?.let(handler::removeCallbacks)
        timeout = null
        val active = recognizer ?: return
        recognizer = null
        runCatching { active.cancel() }
        runCatching { active.destroy() }
    }

    companion object {
        private const val LISTEN_MS = 9_000L

        fun isAvailable(context: Context): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
    }
}

