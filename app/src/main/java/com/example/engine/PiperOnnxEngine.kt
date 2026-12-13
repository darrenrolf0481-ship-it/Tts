package com.example.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Real on-device Rhasspy Piper VITS neural TTS engine powered by Microsoft ONNX Runtime.
 */
class PiperOnnxEngine {

    private val mutex = Mutex()
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    private var cachedModelPath: String? = null
    private var cachedModelMtime: Long = -1L
    private var cachedSession: OrtSession? = null
    private var cachedConfig: PiperModelConfig? = null

    suspend fun synthesizeToWav(
        text: String,
        onnxFile: File,
        configFile: File,
        languageFamily: String,
        params: SynthesisParams,
        outputFile: File
    ): SynthesisOutput = withContext(Dispatchers.Default) {
        require(onnxFile.exists()) { "ONNX model file not found: ${onnxFile.name}" }
        require(configFile.exists()) { "Piper config (.onnx.json) not found: ${configFile.name}" }

        mutex.withLock {
            val startNanos = System.nanoTime()

            val (session, config) = getOrCreateSession(onnxFile, configFile)
            val sentences = PiperPhonemizer.splitSentences(text)
            if (sentences.isEmpty()) {
                throw IllegalArgumentException("Input text is empty.")
            }

            val sampleRate = config.sampleRate
            val silenceSamplesCount = (params.sentenceSilence * sampleRate).roundToInt().coerceAtLeast(0)
            val audioChunks = mutableListOf<FloatArray>()
            val phonemePreviewParts = mutableListOf<String>()
            var totalSamples = 0

            val inputNames = session.inputNames

            for ((idx, sentence) in sentences.withIndex()) {
                val phonemes = PiperPhonemizer.textToPhonemes(
                    text = sentence,
                    phonemeType = config.phonemeType,
                    languageFamily = languageFamily.ifBlank { config.espeakVoice.take(2) }
                )
                if (phonemes.isBlank()) continue
                phonemePreviewParts.add(phonemes)

                val phonemeIds = PiperPhonemizer.phonemesToIds(phonemes, config.phonemeIdMap)
                if (phonemeIds.size <= 2) continue

                val chunk = runVitsInference(
                    session = session,
                    inputNames = inputNames,
                    phonemeIds = phonemeIds,
                    params = params,
                    numSpeakers = config.numSpeakers
                )
                audioChunks.add(chunk)
                totalSamples += chunk.size

                if (idx < sentences.lastIndex && silenceSamplesCount > 0) {
                    val silence = FloatArray(silenceSamplesCount)
                    audioChunks.add(silence)
                    totalSamples += silence.size
                }
            }

            if (totalSamples == 0) {
                throw IllegalStateException("No phonemes could be mapped for this Piper voice model.")
            }

            val mergedAudio = FloatArray(totalSamples)
            var offset = 0
            for (chunk in audioChunks) {
                System.arraycopy(chunk, 0, mergedAudio, offset, chunk.size)
                offset += chunk.size
            }

            WavAudioWriter.writeMono16BitWav(
                samples = mergedAudio,
                sampleRate = sampleRate,
                outputFile = outputFile
            )

            val elapsedMs = max(1L, (System.nanoTime() - startNanos) / 1_000_000L)
            val durationMs = (mergedAudio.size.toLong() * 1000L) / sampleRate
            val rtf = if (durationMs > 0L) elapsedMs.toFloat() / durationMs.toFloat() else 0f
            val peaks = WavAudioWriter.computeWaveformPeaks(mergedAudio, bucketCount = 64)

            SynthesisOutput(
                filePath = outputFile.absolutePath,
                durationMs = durationMs,
                synthesisMs = elapsedMs,
                rtf = rtf,
                sampleRate = sampleRate,
                waveformPeaks = peaks,
                phonemePreview = phonemePreviewParts.joinToString("  ·  "),
                engineLabel = "PIPER ONNX"
            )
        }
    }

    private fun getOrCreateSession(
        onnxFile: File,
        configFile: File
    ): Pair<OrtSession, PiperModelConfig> {
        val path = onnxFile.absolutePath
        val mtime = onnxFile.lastModified()
        val existingSession = cachedSession
        val existingConfig = cachedConfig
        if (existingSession != null && existingConfig != null && cachedModelPath == path && cachedModelMtime == mtime) {
            return existingSession to existingConfig
        }

        cachedSession?.close()
        cachedSession = null
        cachedConfig = null

        val config = PiperModelConfig.parse(configFile)
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            val cores = Runtime.getRuntime().availableProcessors()
            setIntraOpNumThreads(cores.coerceIn(1, 4))
            setInterOpNumThreads(1)
        }

        val session = env.createSession(path, options)
        cachedModelPath = path
        cachedModelMtime = mtime
        cachedSession = session
        cachedConfig = config
        return session to config
    }

    private fun runVitsInference(
        session: OrtSession,
        inputNames: Set<String>,
        phonemeIds: LongArray,
        params: SynthesisParams,
        numSpeakers: Int
    ): FloatArray {
        val inputTensor = OnnxTensor.createTensor(
            env,
            LongBuffer.wrap(phonemeIds),
            longArrayOf(1L, phonemeIds.size.toLong())
        )
        val inputLengthsTensor = OnnxTensor.createTensor(
            env,
            LongBuffer.wrap(longArrayOf(phonemeIds.size.toLong())),
            longArrayOf(1L)
        )
        val scalesTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(floatArrayOf(params.noiseScale, params.lengthScale, params.noiseW)),
            longArrayOf(3L)
        )
        var sidTensor: OnnxTensor? = null

        val inputs = mutableMapOf<String, OnnxTensor>(
            "input" to inputTensor,
            "input_lengths" to inputLengthsTensor,
            "scales" to scalesTensor
        )

        if (inputNames.contains("sid")) {
            val safeSpeaker = params.speakerId.coerceIn(0, (numSpeakers - 1).coerceAtLeast(0)).toLong()
            sidTensor = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(longArrayOf(safeSpeaker)),
                longArrayOf(1L)
            )
            inputs["sid"] = sidTensor
        }

        try {
            session.run(inputs).use { results ->
                val outputTensor = results[0] as OnnxTensor
                val floatBuf = outputTensor.floatBuffer
                val audio = FloatArray(floatBuf.remaining())
                floatBuf.get(audio)
                return audio
            }
        } finally {
            inputTensor.close()
            inputLengthsTensor.close()
            scalesTensor.close()
            sidTensor?.close()
        }
    }

    fun release() {
        cachedSession?.close()
        cachedSession = null
        cachedModelPath = null
        cachedConfig = null
    }
}
