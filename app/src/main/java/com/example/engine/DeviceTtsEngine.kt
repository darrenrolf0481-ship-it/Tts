package com.example.engine

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

/**
 * Local Android TextToSpeech WAV renderer used only when no Piper ONNX voice is installed yet
 * and the user enables instant device preview.
 */
class DeviceTtsEngine(private val context: Context) {

    private val mutex = Mutex()
    private var tts: TextToSpeech? = null
    private var initialized = false

    private suspend fun ensureInitialized(): TextToSpeech {
        val current = tts
        if (current != null && initialized) return current

        val ready = CompletableDeferred<TextToSpeech>()
        var instance: TextToSpeech? = null
        instance = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                initialized = true
                instance?.let { ready.complete(it) }
            } else {
                ready.completeExceptionally(
                    IllegalStateException("Android TextToSpeech engine unavailable (code $status). Download a Piper ONNX voice to synthesize locally.")
                )
            }
        }
        tts = instance
        return withTimeout(8_000L) { ready.await() }
    }

    suspend fun synthesizeToWav(
        text: String,
        languageCode: String,
        params: SynthesisParams,
        outputFile: File
    ): SynthesisOutput = mutex.withLock {
        val engine = withContext(Dispatchers.Main) { ensureInitialized() }
        outputFile.parentFile?.mkdirs()

        val startNanos = System.nanoTime()
        val locale = parseLocale(languageCode)
        engine.language = locale

        // Piper's length_scale > 1.0 means slower speech; Android TTS speechRate < 1.0 means slower.
        val speechRate = (1.0f / params.lengthScale.coerceIn(0.4f, 2.2f)).coerceIn(0.45f, 2.2f)
        engine.setSpeechRate(speechRate)
        engine.setPitch(1.0f)

        val utteranceId = "piper_preview_${UUID.randomUUID()}"

        withTimeout(25_000L) {
            suspendCancellableCoroutine { cont ->
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }

                    @Deprecated("Deprecated in Android API")
                    override fun onError(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resumeWithException(IllegalStateException("Device TTS failed to render WAV."))
                        }
                    }

                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resumeWithException(IllegalStateException("Device TTS failed (code $errorCode)."))
                        }
                    }
                })

                val result = engine.synthesizeToFile(text, Bundle(), outputFile, utteranceId)
                if (result != TextToSpeech.SUCCESS && cont.isActive) {
                    cont.resumeWithException(IllegalStateException("Device TTS could not start WAV synthesis."))
                }
            }
        }

        val elapsedMs = max(1L, (System.nanoTime() - startNanos) / 1_000_000L)
        val wavInfo = withContext(Dispatchers.IO) {
            WavAudioWriter.inspectWavFile(outputFile, bucketCount = 64)
        }
        val rtf = if (wavInfo.durationMs > 0L) elapsedMs.toFloat() / wavInfo.durationMs.toFloat() else 0f
        val phonemePreview = PiperPhonemizer.textToPhonemes(text, "espeak", locale.language)

        SynthesisOutput(
            filePath = outputFile.absolutePath,
            durationMs = wavInfo.durationMs,
            synthesisMs = elapsedMs,
            rtf = rtf,
            sampleRate = wavInfo.sampleRate,
            waveformPeaks = wavInfo.peaks,
            phonemePreview = phonemePreview,
            engineLabel = "DEVICE TTS"
        )
    }

    private fun parseLocale(code: String): Locale {
        if (code.isBlank()) return Locale.US
        val parts = code.replace('-', '_').split('_')
        return if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(parts[0])
    }

    fun release() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        initialized = false
    }
}
