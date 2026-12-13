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
    data object Stop : VoiceCommand
    data object ExitHandsFree : VoiceCommand
    data object RequestRewindDuration : VoiceCommand
    data class Rewind(val seconds: Int) : VoiceCommand

    companion object {
        private val separators = Regex("[\\p{P}\\s]+")
        private val signedNumber = Regex("(?:^|\\s)[+\\-−]\\s*\\d")
        private val duration = Regex("(10|20|30|40|50|60|ten|twenty|thirty|forty|fifty|sixty)(?: ?(?:s|secs?|seconds?))?")
        private val spokenSeconds = mapOf(
            "ten" to 10, "twenty" to 20, "thirty" to 30,
            "forty" to 40, "fifty" to 50, "sixty" to 60
        )

        fun parse(phrase: String?): VoiceCommand? {
            val words = addressedWords(phrase) ?: return parseShortBack(phrase)
            return parseCommandWords(words)
        }

        private fun parseCommandWords(words: String): VoiceCommand? =
            when (words) {
                "pause", "pause playback", "bus", "bose", "boss", "browse", "puss",
                "wait", "weight", "way", "eight", "ate", "8" -> Pause
                "play", "clay", "pray", "prey", "resume", "resume playback" -> Play
                "record", "record a note", "record note" -> Record
                "record a standalone note", "record a stand alone note" -> RecordStandalone
                "stop", "stop recording", "end", "end recording" -> Stop
                "exit" -> ExitHandsFree
                else -> parseRewindWords(words, "rewind") ?: parseRewindWords(words, "back")
            }

        /** The shorter address is a dedicated Back shortcut, never a general command prefix. */
        fun parseShortBack(phrase: String?): VoiceCommand? {
            val normalized = normalizedWords(phrase) ?: return null
            val prefix = VoiceWakeAddress.shortBackPrefixes.firstOrNull { normalized.startsWith(it) } ?: return null
            return parseRewindWords(normalized.removePrefix(prefix), "back")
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
        onTimeout: () -> Unit,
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
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)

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
                    onTimeout()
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
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        finish()
                        onTimeout()
                        return
                    }
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    finish()
                    onResult(if (durationOnly) VoiceCommand.parseRewindDuration(phrase) else VoiceCommand.parse(phrase))
                }

                override fun onError(error: Int) {
                    if (recognizer !== active) return
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        finish()
                        onTimeout()
                        return
                    }
                    if ((error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                            (error == SpeechRecognizer.ERROR_NO_MATCH && !heardSpeech)) &&
                        retrySilentDurationWindow()) return
                    finish()
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> onResult(null)
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> onTimeout()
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
                override fun onBeginningOfSpeech() { heardSpeech = true }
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
                        onTimeout()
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

