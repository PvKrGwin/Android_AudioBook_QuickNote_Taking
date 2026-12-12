package com.praveen.ridernotes.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

internal enum class VoiceCommand {
    RECORD, RECORD_STANDALONE, PAUSE, RESUME, REWIND;

    companion object {
        private val separators = Regex("[\\p{Punct}\\s]+")

        fun parse(phrase: String?): VoiceCommand? = when (
            phrase.orEmpty().lowercase(Locale.ROOT).replace(separators, " ").trim()
        ) {
            "record a note", "record note" -> RECORD
            "record a standalone note", "record a stand alone note" -> RECORD_STANDALONE
            "pause", "pause playback" -> PAUSE
            "resume", "resume playback" -> RESUME
            "rewind ten seconds", "rewind 10 seconds" -> REWIND
            else -> null
        }
    }
}

/** One command per foreground session. Never falls back to a network recognizer. */
internal class VoiceCommandListener(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var timeout: Runnable? = null

    fun listen(onResult: (VoiceCommand) -> Unit, onFailure: (String) -> Unit) {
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

        fun finish() {
            if (recognizer === active) cancel()
        }

        try {
            active.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    if (recognizer !== active) return
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    val command = VoiceCommand.parse(phrase)
                    finish()
                    if (command == null) {
                        onFailure("Command not recognized. Try saying “Record a note.”")
                    } else {
                        onResult(command)
                    }
                }

                override fun onError(error: Int) {
                    if (recognizer !== active) return
                    finish()
                    onFailure(when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            "No voice command heard. Try again."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            "On-device English recognition is unavailable. Check your Android speech settings."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow microphone access to use voice commands."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_AUDIO ->
                            "Microphone is busy. Wait for the assistant to finish, then try again."
                        else -> "On-device voice commands could not start."
                    })
                }

                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            active.startListening(request)
            if (recognizer === active) {
                timeout = Runnable {
                    if (recognizer === active) {
                        finish()
                        onFailure("No voice command heard. Try again.")
                    }
                }.also { handler.postDelayed(it, LISTEN_MS) }
            }
        } catch (_: RuntimeException) {
            finish()
            onFailure("On-device voice commands could not start.")
        }
    }

    fun cancel() {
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
