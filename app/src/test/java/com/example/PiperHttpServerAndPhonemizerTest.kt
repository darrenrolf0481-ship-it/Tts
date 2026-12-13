package com.example

import com.example.data.local.PiperVoiceEntity
import com.example.data.network.PiperHttpServer
import com.example.data.repository.ApiWavResult
import com.example.engine.PiperPhonemizer
import com.example.engine.WavAudioWriter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

class PiperHttpServerAndPhonemizerTest {

    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )
    private val listAdapter = moshi.adapter<List<Map<String, Any?>>>(
        Types.newParameterizedType(
            List::class.java,
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        )
    )

    @Test
    fun fallbackMapCharPreservesMultiPhonemeSequence() {
        val phonemeIdMap = mapOf(
            "_" to listOf(0L),
            "^" to listOf(1L),
            "$" to listOf(2L),
            "ə" to listOf(10L),
            "ɹ" to listOf(11L),
            "ɜ" to listOf(12L),
            "ː" to listOf(13L)
        )
        val ids = PiperPhonemizer.phonemesToIds("ɚ", phonemeIdMap).toList()
        // BOS(1), PAD(0), ə(10), ɹ(11), PAD(0), EOS(2)
        assertEquals(listOf(1L, 0L, 10L, 11L, 0L, 2L), ids)

        val ids2 = PiperPhonemizer.phonemesToIds("ɝ", phonemeIdMap).toList()
        assertEquals(listOf(1L, 0L, 12L, 13L, 0L, 2L), ids2)
    }

    @Test
    fun companionNamesAreInEnglishLexicon() {
        val sevenIpa = PiperPhonemizer.textToPhonemes("Seven and Mamma in the roost", "espeak", "en")
        assertTrue("Expected Seven IPA in '$sevenIpa'", sevenIpa.contains("ˈsɛvən"))
        assertTrue("Expected Mamma IPA in '$sevenIpa'", sevenIpa.contains("ˈmɑːmə"))
        assertTrue("Expected roost IPA in '$sevenIpa'", sevenIpa.contains("ɹuːst"))
    }

    @Test
    fun httpServerServesHealthVoicesAndTtsWav() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val freePort = ServerSocket(0).use { it.localPort }

        val sampleVoice = PiperVoiceEntity(
            voiceKey = "en_US-lessac-medium",
            name = "lessac",
            languageCode = "en_US",
            languageFamily = "en",
            languageEnglish = "English",
            languageNative = "English",
            countryEnglish = "United States",
            quality = "medium",
            numSpeakers = 1,
            speakerMapJson = "{}",
            onnxRelativePath = "",
            configRelativePath = "",
            onnxSizeBytes = 63_000_000L,
            onnxMd5 = "",
            configSizeBytes = 4096L,
            isInstalled = true
        )

        val tmpWav = File.createTempFile("piper_test_", ".wav")
        try {
            WavAudioWriter.writeMono16BitWav(FloatArray(2205) { 0.1f }, 22050, tmpWav)
            val expectedWav = tmpWav.readBytes()

            var capturedVoice: String? = null
            var capturedText: String? = null

            val server = PiperHttpServer(
                scope = scope,
                getInstalledVoices = { listOf(sampleVoice) },
                getActiveVoice = { sampleVoice },
                synthesizeHandler = { text, requestedVoiceKey, _ ->
                    capturedText = text
                    capturedVoice = requestedVoiceKey
                    ApiWavResult(
                        wavBytes = expectedWav,
                        filename = "en_US-lessac-medium.wav",
                        voiceKey = requestedVoiceKey ?: sampleVoice.voiceKey,
                        voiceDisplayName = sampleVoice.displayName,
                        engineLabel = "PIPER ONNX",
                        durationMs = 100L,
                        synthesisMs = 15L,
                        sampleRate = 22050
                    )
                }
            )

            server.start(port = freePort, bindAllInterfaces = false)
            var attempts = 0
            while (!server.state.value.isRunning && attempts < 20) {
                delay(50)
                attempts++
            }
            assertTrue("Server should be running", server.state.value.isRunning)

            // 1. GET /health
            val healthConn = URL("http://127.0.0.1:$freePort/health").openConnection() as HttpURLConnection
            assertEquals(200, healthConn.responseCode)
            val healthMap = mapAdapter.fromJson(healthConn.inputStream.bufferedReader().readText()).orEmpty()
            assertEquals("ok", healthMap["status"])
            assertEquals(1, (healthMap["installed_voices"] as Number).toInt())

            // 2. GET /api/voices
            val voicesConn = URL("http://127.0.0.1:$freePort/api/voices").openConnection() as HttpURLConnection
            assertEquals(200, voicesConn.responseCode)
            val voicesList = listAdapter.fromJson(voicesConn.inputStream.bufferedReader().readText()).orEmpty()
            assertEquals(1, voicesList.size)
            assertEquals("en_US-lessac-medium", voicesList.first()["voice_key"])

            // 3. POST /api/tts
            val ttsConn = (URL("http://127.0.0.1:$freePort/api/tts").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            ttsConn.outputStream.use { out ->
                out.write("""{"text":"Hello from Seven","voice":"en_US-lessac-medium","length_scale":0.95}""".toByteArray())
            }
            assertEquals(200, ttsConn.responseCode)
            assertEquals("audio/wav", ttsConn.contentType)
            assertEquals("en_US-lessac-medium", ttsConn.getHeaderField("X-Piper-Voice"))
            val wavResponse = ttsConn.inputStream.readBytes()
            assertEquals(expectedWav.size, wavResponse.size)
            assertEquals("RIFF", String(wavResponse, 0, 4))
            assertEquals("WAVE", String(wavResponse, 8, 4))
            assertEquals("Hello from Seven", capturedText)
            assertEquals("en_US-lessac-medium", capturedVoice)

            server.stop()
        } finally {
            tmpWav.delete()
            scope.cancel()
        }
    }
}
