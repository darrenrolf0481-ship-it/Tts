package com.example.data.repository

import android.content.Context
import android.net.Uri
import com.example.data.local.PiperDatabase
import com.example.data.local.PiperVoiceEntity
import com.example.data.local.RenderedClipEntity
import com.example.data.local.StudioPreferences
import com.example.data.local.StudioSettings
import com.example.data.network.DownloadProgress
import com.example.data.network.PiperCatalogService
import com.example.engine.DeviceTtsEngine
import com.example.engine.PiperModelConfig
import com.example.engine.PiperOnnxEngine
import com.example.engine.PiperPhonemizer
import com.example.engine.SynthesisParams
import com.example.engine.WavAudioWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ApiWavResult(
    val wavBytes: ByteArray,
    val filename: String,
    val voiceKey: String,
    val voiceDisplayName: String,
    val engineLabel: String,
    val durationMs: Long,
    val synthesisMs: Long,
    val sampleRate: Int
)

class PiperRepository(private val context: Context) {

    private val database = PiperDatabase.getInstance(context)
    private val voiceDao = database.voiceDao()
    private val clipDao = database.clipDao()
    val preferences = StudioPreferences(context)

    private val catalogService = PiperCatalogService()
    private val onnxEngine = PiperOnnxEngine()
    private val deviceTtsEngine = DeviceTtsEngine(context)

    private val voicesRootDir: File
        get() = File(context.filesDir, "piper_voices").apply { mkdirs() }

    private val outputsRootDir: File
        get() = File(context.filesDir, "piper_outputs").apply { mkdirs() }

    private val previewCacheDir: File
        get() = File(context.cacheDir, "voice_previews").apply { mkdirs() }

    private val apiTempCacheDir: File
        get() = File(context.cacheDir, "api_tts_tmp").apply { mkdirs() }

    val allVoices: Flow<List<PiperVoiceEntity>> = voiceDao.observeAllVoices()
    val installedVoices: Flow<List<PiperVoiceEntity>> = voiceDao.observeInstalledVoices()
    val allClips: Flow<List<RenderedClipEntity>> = clipDao.observeAllClips()
    val settings: Flow<StudioSettings> = preferences.settingsFlow

    suspend fun ensureSeeded() = withContext(Dispatchers.IO) {
        if (voiceDao.countVoices() == 0) {
            voiceDao.insertAllIgnore(catalogService.curatedSeedVoices())
        }
        // Reconcile installed voices against files on disk
        val installed = voiceDao.observeInstalledVoices().first()
        for (v in installed) {
            val onnxExists = v.localOnnxPath?.let { File(it).exists() } == true
            val cfgExists = v.localConfigPath?.let { File(it).exists() } == true
            if (!onnxExists || !cfgExists) {
                if (v.isCustomImport) {
                    voiceDao.deleteVoiceByKey(v.voiceKey)
                } else {
                    voiceDao.updateInstallStatus(
                        voiceKey = v.voiceKey,
                        isInstalled = false,
                        localOnnxPath = null,
                        localConfigPath = null,
                        installedAt = 0L
                    )
                }
            }
        }
    }

    suspend fun syncCatalogFromHuggingFace(): Int = withContext(Dispatchers.IO) {
        val remoteVoices = catalogService.fetchOfficialCatalog()
        voiceDao.insertAllIgnore(remoteVoices)
        for (voice in remoteVoices) {
            voiceDao.updateCatalogMetadata(
                voiceKey = voice.voiceKey,
                name = voice.name,
                languageCode = voice.languageCode,
                languageFamily = voice.languageFamily,
                languageEnglish = voice.languageEnglish,
                languageNative = voice.languageNative,
                countryEnglish = voice.countryEnglish,
                quality = voice.quality,
                numSpeakers = voice.numSpeakers,
                speakerMapJson = voice.speakerMapJson,
                onnxRelativePath = voice.onnxRelativePath,
                configRelativePath = voice.configRelativePath,
                onnxSizeBytes = voice.onnxSizeBytes,
                onnxMd5 = voice.onnxMd5,
                configSizeBytes = voice.configSizeBytes
            )
        }
        remoteVoices.size
    }

    suspend fun downloadVoice(
        voice: PiperVoiceEntity,
        onProgress: (DownloadProgress) -> Unit
    ): PiperVoiceEntity = withContext(Dispatchers.IO) {
        val targetDir = File(voicesRootDir, voice.voiceKey)
        val (onnxFile, configFile) = catalogService.downloadVoiceFiles(
            voice = voice,
            targetDir = targetDir,
            onProgress = onProgress
        )

        // Parse local .onnx.json so we have accurate speaker_id_map & num_speakers even for seeded voices
        val parsedCfg = runCatching { PiperModelConfig.parse(configFile) }.getOrNull()
        val now = System.currentTimeMillis()
        if (parsedCfg != null) {
            val speakerJson = JSONObject().apply {
                parsedCfg.speakerIdMap.forEach { (k, v) -> put(k, v) }
            }.toString()
            val updated = voice.copy(
                numSpeakers = parsedCfg.numSpeakers,
                speakerMapJson = speakerJson,
                onnxSizeBytes = onnxFile.length(),
                configSizeBytes = configFile.length(),
                isInstalled = true,
                localOnnxPath = onnxFile.absolutePath,
                localConfigPath = configFile.absolutePath,
                installedAt = now
            )
            voiceDao.upsertVoice(updated)
            preferences.setActiveVoiceKey(updated.voiceKey, resetSpeaker = true)
            updated
        } else {
            voiceDao.updateInstallStatus(
                voiceKey = voice.voiceKey,
                isInstalled = true,
                localOnnxPath = onnxFile.absolutePath,
                localConfigPath = configFile.absolutePath,
                installedAt = now
            )
            preferences.setActiveVoiceKey(voice.voiceKey, resetSpeaker = true)
            voice.copy(
                isInstalled = true,
                localOnnxPath = onnxFile.absolutePath,
                localConfigPath = configFile.absolutePath,
                installedAt = now
            )
        }
    }

    suspend fun importCustomModel(
        onnxUri: Uri,
        configUri: Uri,
        customName: String
    ): PiperVoiceEntity = withContext(Dispatchers.IO) {
        val safeSlug = customName.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { "custom_voice" }
        val voiceKey = "custom_${safeSlug}_${System.currentTimeMillis() % 10000}"
        val targetDir = File(voicesRootDir, voiceKey).apply { mkdirs() }
        val onnxFile = File(targetDir, "$voiceKey.onnx")
        val configFile = File(targetDir, "$voiceKey.onnx.json")

        copyUriToFile(onnxUri, onnxFile)
        copyUriToFile(configUri, configFile)

        val parsed = PiperModelConfig.parse(configFile)
        val speakerJson = JSONObject().apply {
            parsed.speakerIdMap.forEach { (k, v) -> put(k, v) }
        }.toString()
        val langFamily = parsed.espeakVoice.substringBefore('-').substringBefore('_').ifBlank { "en" }

        val entity = PiperVoiceEntity(
            voiceKey = voiceKey,
            name = customName.ifBlank { "Custom Piper Model" },
            languageCode = parsed.espeakVoice.replace('-', '_'),
            languageFamily = langFamily,
            languageEnglish = "Custom (${parsed.espeakVoice})",
            languageNative = parsed.phonemeType.uppercase(Locale.ROOT),
            countryEnglish = "Imported",
            quality = if (parsed.sampleRate >= 22050) "medium" else "low",
            numSpeakers = parsed.numSpeakers,
            speakerMapJson = speakerJson,
            onnxRelativePath = "",
            configRelativePath = "",
            onnxSizeBytes = onnxFile.length(),
            onnxMd5 = "",
            configSizeBytes = configFile.length(),
            isInstalled = true,
            isCustomImport = true,
            localOnnxPath = onnxFile.absolutePath,
            localConfigPath = configFile.absolutePath,
            installedAt = System.currentTimeMillis()
        )
        voiceDao.upsertVoice(entity)
        preferences.setActiveVoiceKey(entity.voiceKey, resetSpeaker = true)
        entity
    }

    suspend fun deleteInstalledVoice(voice: PiperVoiceEntity) = withContext(Dispatchers.IO) {
        val dir = File(voicesRootDir, voice.voiceKey)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
        if (voice.isCustomImport) {
            voiceDao.deleteVoiceByKey(voice.voiceKey)
        } else {
            voiceDao.updateInstallStatus(
                voiceKey = voice.voiceKey,
                isInstalled = false,
                localOnnxPath = null,
                localConfigPath = null,
                installedAt = 0L
            )
        }
        val currentActive = preferences.settingsFlow.first().activeVoiceKey
        if (currentActive == voice.voiceKey) {
            val nextInstalled = voiceDao.observeInstalledVoices().first().firstOrNull()
            preferences.setActiveVoiceKey(nextInstalled?.voiceKey ?: "", resetSpeaker = true)
        }
    }

    suspend fun synthesizeSpeech(
        text: String,
        activeVoice: PiperVoiceEntity?,
        params: SynthesisParams,
        allowDeviceTtsFallback: Boolean
    ): RenderedClipEntity = withContext(Dispatchers.IO) {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val prefix = activeVoice?.name?.lowercase(Locale.ROOT)?.replace(Regex("[^a-z0-9]"), "")
            ?.take(14)?.ifBlank { "piper" } ?: "device_tts"
        val outFile = File(outputsRootDir, "piper_${prefix}_${timestamp}.wav")

        val output = if (
            activeVoice != null &&
            activeVoice.isInstalled &&
            !activeVoice.localOnnxPath.isNullOrBlank() &&
            !activeVoice.localConfigPath.isNullOrBlank()
        ) {
            onnxEngine.synthesizeToWav(
                text = text,
                onnxFile = File(activeVoice.localOnnxPath),
                configFile = File(activeVoice.localConfigPath),
                languageFamily = activeVoice.languageFamily,
                params = params,
                outputFile = outFile
            )
        } else if (allowDeviceTtsFallback) {
            deviceTtsEngine.synthesizeToWav(
                text = text,
                languageCode = activeVoice?.languageCode ?: "en_US",
                params = params,
                outputFile = outFile
            )
        } else {
            throw IllegalStateException("No Piper ONNX model installed. Download a voice from the Voices tab first.")
        }

        val speakerLabel = resolveSpeakerLabel(activeVoice, params.speakerId)
        val clip = RenderedClipEntity(
            text = text.trim(),
            voiceKey = activeVoice?.voiceKey ?: "android_device_tts",
            voiceDisplayName = if (output.engineLabel == "PIPER ONNX" && activeVoice != null) {
                "${activeVoice.displayName} (${activeVoice.languageCode})"
            } else {
                "Device TTS Preview"
            },
            engineLabel = output.engineLabel,
            speakerName = speakerLabel,
            filePath = output.filePath,
            durationMs = output.durationMs,
            synthesisMs = output.synthesisMs,
            rtf = output.rtf,
            sampleRate = output.sampleRate,
            lengthScale = params.lengthScale,
            noiseScale = params.noiseScale,
            noiseW = params.noiseW,
            sentenceSilence = params.sentenceSilence,
            waveformPeaksCsv = output.waveformPeaks.joinToString(",") { "%.3f".format(Locale.US, it) },
            phonemePreview = output.phonemePreview
        )
        val id = clipDao.insertClip(clip)
        clip.copy(id = id)
    }

    /**
     * Ephemeral synthesis path for local HTTP API callers (e.g., Seven & Mamma).
     * Renders to a unique temp file in cacheDir, reads bytes, and deletes the file immediately
     * so background API calls never collide on filename or bloat the Library database.
     */
    suspend fun synthesizeApiWav(
        text: String,
        activeVoice: PiperVoiceEntity?,
        params: SynthesisParams,
        allowDeviceTtsFallback: Boolean
    ): ApiWavResult = withContext(Dispatchers.IO) {
        val safeKey = (activeVoice?.voiceKey ?: "android_device_tts")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val tempFile = File(apiTempCacheDir, "api_${safeKey}_${UUID.randomUUID()}.wav")
        try {
            val output = if (
                activeVoice != null &&
                activeVoice.isInstalled &&
                !activeVoice.localOnnxPath.isNullOrBlank() &&
                !activeVoice.localConfigPath.isNullOrBlank()
            ) {
                onnxEngine.synthesizeToWav(
                    text = text,
                    onnxFile = File(activeVoice.localOnnxPath),
                    configFile = File(activeVoice.localConfigPath),
                    languageFamily = activeVoice.languageFamily,
                    params = params,
                    outputFile = tempFile
                )
            } else if (allowDeviceTtsFallback) {
                deviceTtsEngine.synthesizeToWav(
                    text = text,
                    languageCode = activeVoice?.languageCode ?: "en_US",
                    params = params,
                    outputFile = tempFile
                )
            } else {
                throw IllegalStateException("No Piper ONNX model installed. Download a voice from the Voices tab first.")
            }

            val wavBytes = tempFile.readBytes()
            val voiceKey = if (output.engineLabel == "PIPER ONNX" && activeVoice != null) {
                activeVoice.voiceKey
            } else {
                "android_device_tts"
            }
            val displayName = if (output.engineLabel == "PIPER ONNX" && activeVoice != null) {
                "${activeVoice.displayName} (${activeVoice.languageCode})"
            } else {
                "Device TTS Preview"
            }

            ApiWavResult(
                wavBytes = wavBytes,
                filename = "$safeKey.wav",
                voiceKey = voiceKey,
                voiceDisplayName = displayName,
                engineLabel = output.engineLabel,
                durationMs = output.durationMs,
                synthesisMs = output.synthesisMs,
                sampleRate = output.sampleRate
            )
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    suspend fun synthesizeVoicePreview(
        activeVoice: PiperVoiceEntity?,
        params: SynthesisParams,
        allowDeviceTtsFallback: Boolean
    ): File = withContext(Dispatchers.IO) {
        val sampleText = previewSampleForLanguage(activeVoice?.languageFamily ?: "en", activeVoice?.displayName)
        val safeKey = (activeVoice?.voiceKey ?: "device_tts").replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val outFile = File(previewCacheDir, "preview_${safeKey}_${System.currentTimeMillis()}.wav")

        // Keep cache tidy by removing older preview wavs
        previewCacheDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach {
            runCatching { it.delete() }
        }

        if (
            activeVoice != null &&
            activeVoice.isInstalled &&
            !activeVoice.localOnnxPath.isNullOrBlank() &&
            !activeVoice.localConfigPath.isNullOrBlank()
        ) {
            onnxEngine.synthesizeToWav(
                text = sampleText,
                onnxFile = File(activeVoice.localOnnxPath),
                configFile = File(activeVoice.localConfigPath),
                languageFamily = activeVoice.languageFamily,
                params = params,
                outputFile = outFile
            )
        } else if (allowDeviceTtsFallback) {
            deviceTtsEngine.synthesizeToWav(
                text = sampleText,
                languageCode = activeVoice?.languageCode ?: "en_US",
                params = params,
                outputFile = outFile
            )
        } else {
            throw IllegalStateException("Select an installed Piper voice or Device TTS to play a preview.")
        }
        outFile
    }

    private fun previewSampleForLanguage(languageFamily: String, voiceName: String?): String {
        val label = voiceName?.takeIf { it.isNotBlank() } ?: "Piper"
        return when (languageFamily.lowercase(Locale.ROOT)) {
            "de" -> "Hallo, ich bin $label. Schnelle lokale Sprachausgabe mit Piper."
            "es" -> "Hola, soy $label. Esta es una muestra de voz local con Piper."
            "fr" -> "Bonjour, je suis $label. Voici un court extrait vocal avec Piper."
            "it" -> "Ciao, sono $label. Questo è un breve esempio vocale con Piper."
            "pt" -> "Olá, eu sou $label. Esta é uma pequena amostra de voz com Piper."
            "nl" -> "Hallo, ik ben $label. Dit is een kort spraakvoorbeeld met Piper."
            else -> "Hello, I'm $label. This is a quick voice sample synthesized locally."
        }
    }

    suspend fun deleteClip(clip: RenderedClipEntity) = withContext(Dispatchers.IO) {
        runCatching { File(clip.filePath).delete() }
        clipDao.deleteClipById(clip.id)
    }

    suspend fun getInstalledVoicesSnapshot(): List<PiperVoiceEntity> = withContext(Dispatchers.IO) {
        voiceDao.observeInstalledVoices().first()
    }

    suspend fun getVoiceByKey(voiceKey: String): PiperVoiceEntity? = withContext(Dispatchers.IO) {
        voiceDao.getVoiceByKey(voiceKey)
    }

    fun createApiOutputWavFile(): File {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return File(outputsRootDir, "piper_api_$timestamp.wav")
    }

    suspend fun saveRestResponseClip(
        text: String,
        voiceLabel: String,
        wavFile: File,
        roundTripMs: Long,
        params: SynthesisParams
    ): RenderedClipEntity = withContext(Dispatchers.IO) {
        val wavInfo = WavAudioWriter.inspectWavFile(wavFile, bucketCount = 64)
        val rtf = if (wavInfo.durationMs > 0L) {
            roundTripMs.toFloat() / wavInfo.durationMs.toFloat()
        } else 0f
        val clip = RenderedClipEntity(
            text = text.trim(),
            voiceKey = voiceLabel,
            voiceDisplayName = voiceLabel,
            engineLabel = "REST API",
            speakerName = if (params.speakerId > 0) "Speaker #${params.speakerId}" else null,
            filePath = wavFile.absolutePath,
            durationMs = wavInfo.durationMs,
            synthesisMs = roundTripMs,
            rtf = rtf,
            sampleRate = wavInfo.sampleRate,
            lengthScale = params.lengthScale,
            noiseScale = params.noiseScale,
            noiseW = params.noiseW,
            sentenceSilence = params.sentenceSilence,
            waveformPeaksCsv = wavInfo.peaks.joinToString(",") { "%.3f".format(Locale.US, it) },
            phonemePreview = PiperPhonemizer.textToPhonemes(text, "espeak", "en")
        )
        val id = clipDao.insertClip(clip)
        clip.copy(id = id)
    }

    suspend fun exportClipToUri(clip: RenderedClipEntity, destUri: Uri) = withContext(Dispatchers.IO) {
        val src = File(clip.filePath)
        require(src.exists()) { "Synthesized WAV file no longer exists on disk." }
        context.contentResolver.openOutputStream(destUri)?.use { out ->
            FileInputStream(src).use { input ->
                input.copyTo(out)
            }
            out.flush()
        } ?: throw IllegalStateException("Unable to open destination file for export.")
    }

    private fun copyUriToFile(uri: Uri, dest: File) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output)
                output.flush()
            }
        } ?: throw IllegalStateException("Unable to read selected file.")
    }

    private fun resolveSpeakerLabel(voice: PiperVoiceEntity?, speakerId: Int): String? {
        if (voice == null || voice.numSpeakers <= 1) return null
        return runCatching {
            val map = JSONObject(voice.speakerMapJson)
            val keys = map.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (map.optInt(key, -1) == speakerId) {
                    return key
                }
            }
            "Speaker #$speakerId"
        }.getOrElse { "Speaker #$speakerId" }
    }

    fun release() {
        onnxEngine.release()
        deviceTtsEngine.release()
    }
}
