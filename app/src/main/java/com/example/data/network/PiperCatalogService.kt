package com.example.data.network

import com.example.data.local.PiperVoiceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class DownloadProgress(
    val voiceKey: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val phase: String
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

class PiperCatalogService {

    companion object {
        const val HF_BASE_URL = "https://huggingface.co/rhasspy/piper-voices/resolve/v1.0.0/"
        const val VOICES_JSON_URL = "${HF_BASE_URL}voices.json"
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun fetchOfficialCatalog(): List<PiperVoiceEntity> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(VOICES_JSON_URL)
            .header("User-Agent", "PiperTTS-Android/1.0")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Hugging Face returned HTTP ${response.code}")
            }
            val bodyStr = response.body?.string()
                ?: throw IOException("Empty catalog response from Hugging Face")
            parseVoicesJson(bodyStr)
        }
    }

    fun parseVoicesJson(rawJson: String): List<PiperVoiceEntity> {
        val root = JSONObject(rawJson)
        val voices = mutableListOf<PiperVoiceEntity>()
        val keys = root.keys()

        while (keys.hasNext()) {
            val voiceKey = keys.next()
            val entry = root.optJSONObject(voiceKey) ?: continue
            val filesObj = entry.optJSONObject("files") ?: continue

            var onnxPath = ""
            var onnxSize = 0L
            var onnxMd5 = ""
            var configPath = ""
            var configSize = 0L

            val fileKeys = filesObj.keys()
            while (fileKeys.hasNext()) {
                val relPath = fileKeys.next()
                val meta = filesObj.optJSONObject(relPath) ?: continue
                when {
                    relPath.endsWith(".onnx") -> {
                        onnxPath = relPath
                        onnxSize = meta.optLong("size_bytes", 0L)
                        onnxMd5 = meta.optString("md5_digest", "")
                    }
                    relPath.endsWith(".onnx.json") -> {
                        configPath = relPath
                        configSize = meta.optLong("size_bytes", 0L)
                    }
                }
            }

            if (onnxPath.isBlank() || configPath.isBlank()) continue

            val langObj = entry.optJSONObject("language")
            val speakerMapObj = entry.optJSONObject("speaker_id_map")

            voices.add(
                PiperVoiceEntity(
                    voiceKey = entry.optString("key", voiceKey),
                    name = entry.optString("name", voiceKey),
                    languageCode = langObj?.optString("code", "en_US") ?: "en_US",
                    languageFamily = langObj?.optString("family", "en") ?: "en",
                    languageEnglish = langObj?.optString("name_english", "English") ?: "English",
                    languageNative = langObj?.optString("name_native", "English") ?: "English",
                    countryEnglish = langObj?.optString("country_english", "United States") ?: "United States",
                    quality = entry.optString("quality", "medium"),
                    numSpeakers = entry.optInt("num_speakers", 1).coerceAtLeast(1),
                    speakerMapJson = speakerMapObj?.toString() ?: "{}",
                    onnxRelativePath = onnxPath,
                    configRelativePath = configPath,
                    onnxSizeBytes = onnxSize,
                    onnxMd5 = onnxMd5,
                    configSizeBytes = configSize
                )
            )
        }
        return voices
    }

    suspend fun downloadVoiceFiles(
        voice: PiperVoiceEntity,
        targetDir: File,
        onProgress: (DownloadProgress) -> Unit
    ): Pair<File, File> = withContext(Dispatchers.IO) {
        targetDir.mkdirs()

        val configFile = File(targetDir, "${voice.voiceKey}.onnx.json")
        val onnxFile = File(targetDir, "${voice.voiceKey}.onnx")

        val configUrl = buildHuggingFaceUrl(voice.configRelativePath)
        val onnxUrl = buildHuggingFaceUrl(voice.onnxRelativePath)

        onProgress(
            DownloadProgress(
                voiceKey = voice.voiceKey,
                bytesDownloaded = 0L,
                totalBytes = voice.onnxSizeBytes + voice.configSizeBytes,
                phase = "Downloading config…"
            )
        )

        downloadFileStreaming(
            url = configUrl,
            destination = configFile,
            expectedMd5 = null,
            onBytes = { _, _ -> }
        )

        val expectedTotal = voice.onnxSizeBytes
        downloadFileStreaming(
            url = onnxUrl,
            destination = onnxFile,
            expectedMd5 = voice.onnxMd5.takeIf { it.isNotBlank() },
            onBytes = { read, total ->
                val effectiveTotal = if (total > 0L) total else expectedTotal
                onProgress(
                    DownloadProgress(
                        voiceKey = voice.voiceKey,
                        bytesDownloaded = read,
                        totalBytes = effectiveTotal,
                        phase = "Downloading neural weights…"
                    )
                )
            }
        )

        onnxFile to configFile
    }

    private fun buildHuggingFaceUrl(relativePath: String): String {
        val trimmed = relativePath.trimStart('/')
        return "$HF_BASE_URL$trimmed?download=true"
    }

    private suspend fun downloadFileStreaming(
        url: String,
        destination: File,
        expectedMd5: String?,
        onBytes: (Long, Long) -> Unit
    ) {
        val partFile = File(destination.parentFile, "${destination.name}.part")
        if (partFile.exists()) partFile.delete()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "PiperTTS-Android/1.0")
            .build()

        val md5 = if (expectedMd5 != null) MessageDigest.getInstance("MD5") else null

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Download failed with HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("Empty download stream")
                val total = body.contentLength()
                var downloaded = 0L
                val buffer = ByteArray(16 * 1024)
                var lastEmitTime = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count == -1) break
                            output.write(buffer, 0, count)
                            md5?.update(buffer, 0, count)
                            downloaded += count

                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= 80L || (total > 0 && downloaded >= total)) {
                                lastEmitTime = now
                                onBytes(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
            }

            if (md5 != null && expectedMd5 != null) {
                val actualHex = md5.digest().joinToString("") { "%02x".format(it) }
                if (!actualHex.equals(expectedMd5, ignoreCase = true)) {
                    partFile.delete()
                    throw IOException("Checksum verification failed for ${destination.name}")
                }
            }

            if (destination.exists()) destination.delete()
            if (!partFile.renameTo(destination)) {
                partFile.copyTo(destination, overwrite = true)
                partFile.delete()
            }
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }

    /**
     * Curated starter subset of real Rhasspy Piper v1.0.0 voices (exact HF paths) so the hub
     * is immediately usable before the full 100+ voice live catalog sync completes.
     */
    fun curatedSeedVoices(): List<PiperVoiceEntity> = listOf(
        seedVoice("en_US-lessac-low", "lessac", "en_US", "en", "English", "English", "United States", "low", 1, "en/en_US/lessac/low/en_US-lessac-low", 63_201_294L),
        seedVoice("en_US-lessac-medium", "lessac", "en_US", "en", "English", "English", "United States", "medium", 1, "en/en_US/lessac/medium/en_US-lessac-medium", 63_201_294L),
        seedVoice("en_US-lessac-high", "lessac", "en_US", "en", "English", "English", "United States", "high", 1, "en/en_US/lessac/high/en_US-lessac-high", 113_999_760L),
        seedVoice("en_US-amy-low", "amy", "en_US", "en", "English", "English", "United States", "low", 1, "en/en_US/amy/low/en_US-amy-low", 63_201_294L),
        seedVoice("en_US-amy-medium", "amy", "en_US", "en", "English", "English", "United States", "medium", 1, "en/en_US/amy/medium/en_US-amy-medium", 63_201_294L),
        seedVoice("en_US-ryan-low", "ryan", "en_US", "en", "English", "English", "United States", "low", 1, "en/en_US/ryan/low/en_US-ryan-low", 63_201_294L),
        seedVoice("en_US-ryan-medium", "ryan", "en_US", "en", "English", "English", "United States", "medium", 1, "en/en_US/ryan/medium/en_US-ryan-medium", 63_201_294L),
        seedVoice("en_US-ryan-high", "ryan", "en_US", "en", "English", "English", "United States", "high", 1, "en/en_US/ryan/high/en_US-ryan-high", 121_000_000L),
        seedVoice("en_US-kathleen-low", "kathleen", "en_US", "en", "English", "English", "United States", "low", 1, "en/en_US/kathleen/low/en_US-kathleen-low", 63_201_294L),
        seedVoice("en_US-libritts-high", "libritts", "en_US", "en", "English", "English", "United States", "high", 904, "en/en_US/libritts/high/en_US-libritts-high", 78_200_000L),
        seedVoice("en_GB-alan-low", "alan", "en_GB", "en", "English", "English", "Great Britain", "low", 1, "en/en_GB/alan/low/en_GB-alan-low", 63_201_294L),
        seedVoice("en_GB-alba-medium", "alba", "en_GB", "en", "English", "English", "Great Britain", "medium", 1, "en/en_GB/alba/medium/en_GB-alba-medium", 63_201_294L),
        seedVoice("en_GB-cori-high", "cori", "en_GB", "en", "English", "English", "Great Britain", "high", 1, "en/en_GB/cori/high/en_GB-cori-high", 114_000_000L),
        seedVoice("de_DE-thorsten-low", "thorsten", "de_DE", "de", "German", "Deutsch", "Germany", "low", 1, "de/de_DE/thorsten/low/de_DE-thorsten-low", 63_201_294L),
        seedVoice("de_DE-thorsten-medium", "thorsten", "de_DE", "de", "German", "Deutsch", "Germany", "medium", 1, "de/de_DE/thorsten/medium/de_DE-thorsten-medium", 63_201_294L),
        seedVoice("es_ES-davefx-medium", "davefx", "es_ES", "es", "Spanish", "Español", "Spain", "medium", 1, "es/es_ES/davefx/medium/es_ES-davefx-medium", 63_201_294L),
        seedVoice("fr_FR-siwis-low", "siwis", "fr_FR", "fr", "French", "Français", "France", "low", 1, "fr/fr_FR/siwis/low/fr_FR-siwis-low", 63_201_294L),
        seedVoice("fr_FR-siwis-medium", "siwis", "fr_FR", "fr", "French", "Français", "France", "medium", 1, "fr/fr_FR/siwis/medium/fr_FR-siwis-medium", 63_201_294L),
        seedVoice("it_IT-riccardo-x_low", "riccardo", "it_IT", "it", "Italian", "Italiano", "Italy", "x_low", 1, "it/it_IT/riccardo/x_low/it_IT-riccardo-x_low", 28_600_000L),
        seedVoice("pt_BR-faber-medium", "faber", "pt_BR", "pt", "Portuguese", "Português", "Brazil", "medium", 1, "pt/pt_BR/faber/medium/pt_BR-faber-medium", 63_201_294L),
        seedVoice("nl_NL-mls-medium", "mls", "nl_NL", "nl", "Dutch", "Nederlands", "Netherlands", "medium", 52, "nl/nl_NL/mls/medium/nl_NL-mls-medium", 77_000_000L),
        seedVoice("zh_CN-huayan-x_low", "huayan", "zh_CN", "zh", "Chinese", "简体中文", "China", "x_low", 1, "zh/zh_CN/huayan/x_low/zh_CN-huayan-x_low", 28_600_000L)
    )

    private fun seedVoice(
        key: String,
        name: String,
        langCode: String,
        langFamily: String,
        langEn: String,
        langNative: String,
        country: String,
        quality: String,
        numSpeakers: Int,
        baseRelPath: String,
        sizeBytes: Long
    ) = PiperVoiceEntity(
        voiceKey = key,
        name = name,
        languageCode = langCode,
        languageFamily = langFamily,
        languageEnglish = langEn,
        languageNative = langNative,
        countryEnglish = country,
        quality = quality,
        numSpeakers = numSpeakers,
        speakerMapJson = "{}",
        onnxRelativePath = "$baseRelPath.onnx",
        configRelativePath = "$baseRelPath.onnx.json",
        onnxSizeBytes = sizeBytes,
        onnxMd5 = "",
        configSizeBytes = 5_000L
    )
}
