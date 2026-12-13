package com.example.data.network

import com.example.data.local.PiperVoiceEntity
import com.example.data.repository.ApiWavResult
import com.example.engine.SynthesisParams
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale

data class ApiRequestLog(
    val id: Long,
    val method: String,
    val path: String,
    val statusCode: Int,
    val durationMs: Long,
    val responseBytes: Int,
    val detail: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class LocalServerState(
    val isRunning: Boolean = false,
    val port: Int = 5000,
    val bindAllInterfaces: Boolean = false,
    val localIpAddress: String = "127.0.0.1",
    val logs: List<ApiRequestLog> = emptyList(),
    val error: String? = null
) {
    val baseUrl: String
        get() = "http://${if (bindAllInterfaces) localIpAddress else "127.0.0.1"}:$port"
}

/**
 * Lightweight on-device HTTP/1.1 REST API server matching the FastAPI Piper wrapper contract:
 * - GET  /health
 * - GET  /api/voices
 * - POST /api/tts  (and /synthesize) -> returns audio/wav binary stream
 */
class PiperHttpServer(
    private val scope: CoroutineScope,
    private val getInstalledVoices: suspend () -> List<PiperVoiceEntity>,
    private val getActiveVoice: suspend () -> PiperVoiceEntity?,
    private val synthesizeHandler: suspend (
        text: String,
        requestedVoiceKey: String?,
        params: SynthesisParams
    ) -> ApiWavResult
) {
    companion object {
        private const val MAX_BODY_BYTES = 64 * 1024
    }

    private val _state = MutableStateFlow(LocalServerState(localIpAddress = resolveLocalIpv4()))
    val state: StateFlow<LocalServerState> = _state.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var logSequence = 0L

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

    fun start(port: Int = _state.value.port, bindAllInterfaces: Boolean = _state.value.bindAllInterfaces) {
        if (_state.value.isRunning) return
        val safePort = port.coerceIn(1024, 65535)
        val lanIp = resolveLocalIpv4()

        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val bindAddr = if (bindAllInterfaces) {
                    InetAddress.getByName("0.0.0.0")
                } else {
                    InetAddress.getByName("127.0.0.1")
                }
                val socket = ServerSocket(safePort, 16, bindAddr)
                serverSocket = socket
                _state.update {
                    it.copy(
                        isRunning = true,
                        port = safePort,
                        bindAllInterfaces = bindAllInterfaces,
                        localIpAddress = lanIp,
                        error = null
                    )
                }

                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch(Dispatchers.IO) {
                        handleClient(client)
                    }
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        error = "Could not bind port $safePort: ${t.message ?: "port unavailable"}"
                    )
                }
            } finally {
                runCatching { serverSocket?.close() }
                serverSocket = null
                _state.update { it.copy(isRunning = false) }
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.update { it.copy(isRunning = false, error = null) }
    }

    fun updateConfig(port: Int, bindAllInterfaces: Boolean) {
        val wasRunning = _state.value.isRunning
        if (wasRunning) stop()
        _state.update {
            it.copy(
                port = port.coerceIn(1024, 65535),
                bindAllInterfaces = bindAllInterfaces,
                localIpAddress = resolveLocalIpv4(),
                error = null
            )
        }
        if (wasRunning) {
            start(_state.value.port, _state.value.bindAllInterfaces)
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    private suspend fun handleClient(socket: Socket) {
        val startNanos = System.nanoTime()
        socket.soTimeout = 15_000
        var method = "UNKNOWN"
        var path = "/"
        var statusCode = 500
        var responseSize = 0
        var detail = ""

        try {
            socket.use { client ->
                val input = BufferedInputStream(client.getInputStream())
                val output = client.getOutputStream()

                val requestLine = readLineCrlf(input) ?: return
                val parts = requestLine.trim().split(" ")
                if (parts.size < 2) {
                    statusCode = 400
                    detail = "Malformed request line"
                    responseSize = writeJson(output, 400, "Bad Request", """{"detail":"Malformed HTTP request"}""")
                    return
                }

                method = parts[0].uppercase(Locale.ROOT)
                path = parts[1].substringBefore('?')

                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLineCrlf(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                            line.substring(colon + 1).trim()
                    }
                }

                val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                if (contentLength > MAX_BODY_BYTES) {
                    statusCode = 413
                    detail = "Payload exceeds 64 KB limit"
                    responseSize = writeJson(output, 413, "Payload Too Large", """{"detail":"Request body exceeds 64 KB"}""")
                    return
                }

                val bodyBytes = if (contentLength > 0) {
                    val buf = ByteArray(contentLength)
                    var readTotal = 0
                    while (readTotal < contentLength) {
                        val n = input.read(buf, readTotal, contentLength - readTotal)
                        if (n == -1) break
                        readTotal += n
                    }
                    buf.copyOf(readTotal)
                } else {
                    ByteArray(0)
                }

                when {
                    method == "OPTIONS" -> {
                        statusCode = 204
                        detail = "CORS preflight"
                        responseSize = writeEmpty(output, 204, "No Content")
                    }

                    method == "GET" && path == "/health" -> {
                        val voices = getInstalledVoices()
                        val active = getActiveVoice()
                        val json = mapAdapter.toJson(
                            linkedMapOf(
                                "status" to "ok",
                                "engine" to "piper-android",
                                "active_voice" to (active?.voiceKey ?: "device_tts_preview"),
                                "installed_voices" to voices.size
                            )
                        )
                        statusCode = 200
                        detail = "Health OK (${voices.size} voices)"
                        responseSize = writeJson(output, 200, "OK", json)
                    }

                    method == "GET" && path == "/api/voices" -> {
                        val voices = getInstalledVoices()
                        val list = voices.map { v ->
                            linkedMapOf<String, Any?>(
                                "voice_key" to v.voiceKey,
                                "name" to v.displayName,
                                "language" to v.languageCode,
                                "quality" to v.quality,
                                "num_speakers" to v.numSpeakers,
                                "size_bytes" to v.onnxSizeBytes
                            )
                        }
                        statusCode = 200
                        detail = "Returned ${voices.size} installed voices"
                        responseSize = writeJson(output, 200, "OK", listAdapter.toJson(list))
                    }

                    method == "POST" && (path == "/api/tts" || path == "/synthesize") -> {
                        val bodyStr = bodyBytes.toString(Charsets.UTF_8)
                        val json = runCatching { mapAdapter.fromJson(bodyStr) }.getOrNull()
                        val text = (json?.get("text") as? String)?.trim().orEmpty()
                        if (text.isEmpty() || text.length > 5000) {
                            statusCode = 400
                            detail = "Invalid or empty 'text' field"
                            responseSize = writeJson(
                                output,
                                400,
                                "Bad Request",
                                """{"detail":"JSON body must include non-empty 'text' (max 5000 chars)."}"""
                            )
                            return
                        }

                        val requestedVoice = (json?.get("voice") as? String)?.takeIf { it.isNotBlank() }
                        val params = SynthesisParams(
                            lengthScale = ((json?.get("length_scale") as? Number)?.toDouble() ?: 1.0).toFloat().coerceIn(0.5f, 2.0f),
                            noiseScale = ((json?.get("noise_scale") as? Number)?.toDouble() ?: 0.667).toFloat().coerceIn(0f, 1f),
                            noiseW = ((json?.get("noise_w") as? Number)?.toDouble() ?: 0.8).toFloat().coerceIn(0f, 1f),
                            sentenceSilence = ((json?.get("sentence_silence") as? Number)?.toDouble() ?: 0.2).toFloat().coerceIn(0f, 1.5f),
                            speakerId = ((json?.get("speaker_id") as? Number)?.toInt() ?: 0).coerceAtLeast(0)
                        )

                        val wavResult = synthesizeHandler(text, requestedVoice, params)

                        statusCode = 200
                        detail = "${wavResult.engineLabel} · ${wavResult.voiceDisplayName} (${wavResult.durationMs}ms)"
                        responseSize = writeWav(
                            output = output,
                            wavBytes = wavResult.wavBytes,
                            filename = wavResult.filename,
                            voiceKey = wavResult.voiceKey,
                            synthesisMs = wavResult.synthesisMs,
                            durationMs = wavResult.durationMs,
                            sampleRate = wavResult.sampleRate
                        )
                    }

                    else -> {
                        statusCode = 404
                        detail = "Route not found"
                        responseSize = writeJson(output, 404, "Not Found", """{"detail":"Endpoint not found. Try POST /api/tts or GET /health"}""")
                    }
                }
            }
        } catch (t: Throwable) {
            detail = t.message ?: "Internal server error"
            runCatching {
                writeJson(
                    socket.getOutputStream(),
                    500,
                    "Internal Server Error",
                    mapAdapter.toJson(mapOf("detail" to detail))
                )
            }
        } finally {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
            appendLog(
                ApiRequestLog(
                    id = ++logSequence,
                    method = method,
                    path = path,
                    statusCode = statusCode,
                    durationMs = elapsedMs,
                    responseBytes = responseSize,
                    detail = detail
                )
            )
        }
    }

    private fun appendLog(entry: ApiRequestLog) {
        _state.update { current ->
            current.copy(logs = (listOf(entry) + current.logs).take(30))
        }
    }

    private fun readLineCrlf(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(Charsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun writeEmpty(output: OutputStream, status: Int, reason: String): Int {
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        output.write(headers)
        output.flush()
        return 0
    }

    private fun writeJson(output: OutputStream, status: Int, reason: String, json: String): Int {
        val body = json.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        output.write(headers)
        output.write(body)
        output.flush()
        return body.size
    }

    private fun writeWav(
        output: OutputStream,
        wavBytes: ByteArray,
        filename: String,
        voiceKey: String,
        synthesisMs: Long,
        durationMs: Long,
        sampleRate: Int
    ): Int {
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: audio/wav\r\n")
            append("Content-Length: ${wavBytes.size}\r\n")
            append("Content-Disposition: attachment; filename=\"$filename\"\r\n")
            append("X-Piper-Voice: $voiceKey\r\n")
            append("X-Synthesis-Ms: $synthesisMs\r\n")
            append("X-Audio-Duration-Ms: $durationMs\r\n")
            append("X-Sample-Rate: $sampleRate\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        output.write(headers)
        output.write(wavBytes)
        output.flush()
        return wavBytes.size
    }

    private fun resolveLocalIpv4(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: "127.0.0.1"
                    }
                }
            }
            "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }
}
