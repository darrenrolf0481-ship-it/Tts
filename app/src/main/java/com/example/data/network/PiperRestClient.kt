package com.example.data.network

import com.example.engine.SynthesisParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

data class RestSynthesisResponse(
    val statusCode: Int,
    val contentType: String,
    val wavFile: File,
    val bytesReceived: Int,
    val roundTripMs: Long,
    val serverVoiceHeader: String?,
    val serverSynthesisMsHeader: String?
)

data class RestHealthResponse(
    val statusCode: Int,
    val roundTripMs: Long,
    val rawJson: String
)

class PiperRestClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun checkHealth(baseUrl: String): RestHealthResponse = withContext(Dispatchers.IO) {
        val normalized = baseUrl.trim().trimEnd('/')
        val start = System.nanoTime()
        val request = Request.Builder()
            .url("$normalized/health")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val elapsed = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Health check failed (HTTP ${response.code}): $body")
            }
            RestHealthResponse(
                statusCode = response.code,
                roundTripMs = elapsed,
                rawJson = body
            )
        }
    }

    suspend fun postSynthesize(
        baseUrl: String,
        text: String,
        voiceKey: String?,
        params: SynthesisParams,
        outputFile: File
    ): RestSynthesisResponse = withContext(Dispatchers.IO) {
        val normalized = baseUrl.trim().trimEnd('/')
        val endpoint = if (normalized.endsWith("/api/tts") || normalized.endsWith("/synthesize")) {
            normalized
        } else {
            "$normalized/api/tts"
        }

        val payload = JSONObject().apply {
            put("text", text.trim())
            if (!voiceKey.isNullOrBlank()) {
                put("voice", voiceKey)
            }
            put("speaker_id", params.speakerId)
            put("length_scale", params.lengthScale.toDouble())
            put("noise_scale", params.noiseScale.toDouble())
            put("noise_w", params.noiseW.toDouble())
            put("sentence_silence", params.sentenceSilence.toDouble())
        }.toString()

        val start = System.nanoTime()
        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody(jsonMediaType))
            .header("Accept", "audio/wav")
            .build()

        client.newCall(request).execute().use { response ->
            val elapsed = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            val contentType = response.header("Content-Type") ?: "application/octet-stream"
            val bytes = response.body?.bytes() ?: ByteArray(0)

            if (!response.isSuccessful) {
                val errBody = bytes.toString(Charsets.UTF_8).take(220)
                throw IOException("HTTP ${response.code}: $errBody")
            }

            if (bytes.size < 44) {
                throw IOException("Server returned HTTP ${response.code} with invalid WAV body (${bytes.size} bytes).")
            }

            outputFile.parentFile?.mkdirs()
            outputFile.writeBytes(bytes)

            RestSynthesisResponse(
                statusCode = response.code,
                contentType = contentType,
                wavFile = outputFile,
                bytesReceived = bytes.size,
                roundTripMs = elapsed,
                serverVoiceHeader = response.header("X-Piper-Voice"),
                serverSynthesisMsHeader = response.header("X-Synthesis-Ms")
            )
        }
    }
}
