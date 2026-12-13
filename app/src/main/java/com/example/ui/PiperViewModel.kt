package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.PiperVoiceEntity
import com.example.data.local.RenderedClipEntity
import com.example.data.local.StudioSettings
import com.example.data.network.DownloadProgress
import com.example.data.network.LocalServerState
import com.example.data.network.PiperHttpServer
import com.example.data.network.PiperRestClient
import com.example.data.repository.PiperRepository
import com.example.engine.PiperPhonemizer
import com.example.engine.PlaybackState
import com.example.engine.SynthesisParams
import com.example.engine.WavAudioPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale

data class SpeakerOption(
    val id: Int,
    val label: String
)

data class ApiConsoleState(
    val server: LocalServerState = LocalServerState(),
    val targetBaseUrl: String = "http://127.0.0.1:5000",
    val testPromptText: String = "Hello from the Piper REST API! This audio file was returned from POST /api/tts.",
    val isCallingApi: Boolean = false,
    val lastStatusSummary: String? = null,
    val lastError: String? = null,
    val lastReceivedClip: RenderedClipEntity? = null
)

data class PiperUiState(
    val inputText: String = "Welcome to Piper Studio. Fast, private neural speech synthesis running directly on your Android device.",
    val phonemePreview: String = "",
    val settings: StudioSettings = StudioSettings(),
    val allVoices: List<PiperVoiceEntity> = emptyList(),
    val installedVoices: List<PiperVoiceEntity> = emptyList(),
    val activeVoice: PiperVoiceEntity? = null,
    val availableSpeakers: List<SpeakerOption> = emptyList(),
    val clips: List<RenderedClipEntity> = emptyList(),
    val latestClip: RenderedClipEntity? = null,
    val playback: PlaybackState = PlaybackState(),
    val apiConsole: ApiConsoleState = ApiConsoleState(),
    val isSynthesizing: Boolean = false,
    val isPreviewingVoice: Boolean = false,
    val activePreviewFilePath: String? = null,
    val isSyncingCatalog: Boolean = false,
    val activeDownloads: Map<String, DownloadProgress> = emptyMap(),
    val searchQuery: String = "",
    val selectedLanguageFilter: String = "All",
    val selectedQualityFilter: String = "All",
    val showInstalledOnly: Boolean = false,
    val errorMessage: String? = null
) {
    val availableLanguages: List<String>
        get() = listOf("All") + allVoices.map { it.languageEnglish }.distinct().sorted()

    val filteredVoices: List<PiperVoiceEntity>
        get() {
            val q = searchQuery.trim().lowercase()
            return allVoices.filter { voice ->
                val matchesInstalled = !showInstalledOnly || voice.isInstalled
                val matchesLang = selectedLanguageFilter == "All" || voice.languageEnglish == selectedLanguageFilter
                val matchesQuality = selectedQualityFilter == "All" || voice.quality.equals(selectedQualityFilter, ignoreCase = true)
                val matchesQuery = q.isEmpty() ||
                    voice.name.lowercase().contains(q) ||
                    voice.voiceKey.lowercase().contains(q) ||
                    voice.languageEnglish.lowercase().contains(q) ||
                    voice.languageNative.lowercase().contains(q) ||
                    voice.countryEnglish.lowercase().contains(q)
                matchesInstalled && matchesLang && matchesQuality && matchesQuery
            }
        }

    val installedStorageMb: Double
        get() = installedVoices.sumOf { it.totalSizeMb }
}

private data class LocalTransientState(
    val inputText: String = "Welcome to Piper Studio. Fast, private neural speech synthesis running directly on your Android device.",
    val isSynthesizing: Boolean = false,
    val isPreviewingVoice: Boolean = false,
    val activePreviewFilePath: String? = null,
    val isSyncingCatalog: Boolean = false,
    val activeDownloads: Map<String, DownloadProgress> = emptyMap(),
    val searchQuery: String = "",
    val selectedLanguageFilter: String = "All",
    val selectedQualityFilter: String = "All",
    val showInstalledOnly: Boolean = false,
    val pinnedClipId: Long? = null,
    val errorMessage: String? = null
)

private data class ApiTransientState(
    val targetBaseUrl: String = "http://127.0.0.1:5000",
    val testPromptText: String = "Hello from the Piper REST API! This audio file was returned from POST /api/tts.",
    val isCallingApi: Boolean = false,
    val lastStatusSummary: String? = null,
    val lastError: String? = null,
    val lastReceivedClipId: Long? = null
)

class PiperViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val DEVICE_TTS_VOICE_KEY = "android_device_tts"
    }

    private val repository = PiperRepository(application.applicationContext)
    private val audioPlayer = WavAudioPlayer(viewModelScope)
    private val restClient = PiperRestClient()

    private val httpServer = PiperHttpServer(
        scope = viewModelScope,
        getInstalledVoices = { repository.getInstalledVoicesSnapshot() },
        getActiveVoice = {
            val installed = repository.getInstalledVoicesSnapshot()
            val activeKey = repository.settings.first().activeVoiceKey
            installed.firstOrNull { it.voiceKey == activeKey } ?: installed.firstOrNull()
        },
        synthesizeHandler = { text, requestedVoiceKey, params ->
            val currentSettings = repository.settings.first()
            val installed = repository.getInstalledVoicesSnapshot()
            val targetVoice = if (!requestedVoiceKey.isNullOrBlank()) {
                installed.firstOrNull { it.voiceKey == requestedVoiceKey }
                    ?: installed.firstOrNull { it.name.equals(requestedVoiceKey, ignoreCase = true) }
            } else {
                installed.firstOrNull { it.voiceKey == currentSettings.activeVoiceKey }
                    ?: installed.firstOrNull()
            }
            repository.synthesizeSpeech(
                text = text,
                activeVoice = targetVoice,
                params = params,
                allowDeviceTtsFallback = currentSettings.useDeviceTtsFallback
            )
        }
    )

    private val transientState = MutableStateFlow(LocalTransientState())
    private val apiTransientState = MutableStateFlow(ApiTransientState())
    private val downloadJobs = mutableMapOf<String, Job>()

    private val _toastMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastMessages: SharedFlow<String> = _toastMessages.asSharedFlow()

    private val apiConsoleFlow = combine(
        httpServer.state,
        apiTransientState,
        repository.allClips
    ) { serverState, apiTransient, clips ->
        ApiConsoleState(
            server = serverState,
            targetBaseUrl = apiTransient.targetBaseUrl,
            testPromptText = apiTransient.testPromptText,
            isCallingApi = apiTransient.isCallingApi,
            lastStatusSummary = apiTransient.lastStatusSummary,
            lastError = apiTransient.lastError,
            lastReceivedClip = apiTransient.lastReceivedClipId?.let { id ->
                clips.firstOrNull { it.id == id }
            }
        )
    }

    private val baseDataFlow = combine(
        repository.allVoices,
        repository.allClips,
        repository.settings,
        audioPlayer.state
    ) { voices, clips, settings, playback ->
        BaseDataSnapshot(voices, clips, settings, playback)
    }

    val uiState: StateFlow<PiperUiState> = combine(
        baseDataFlow,
        transientState,
        apiConsoleFlow
    ) { base, transient, apiConsole ->
        val installed = base.voices.filter { it.isInstalled }
        val activeVoice = if (base.settings.activeVoiceKey == DEVICE_TTS_VOICE_KEY) {
            null
        } else {
            installed.firstOrNull { it.voiceKey == base.settings.activeVoiceKey }
                ?: installed.firstOrNull()
        }
        val speakers = parseSpeakers(activeVoice)
        val latestClip = transient.pinnedClipId?.let { id -> base.clips.firstOrNull { it.id == id } }
            ?: base.clips.firstOrNull()
        val preview = PiperPhonemizer.textToPhonemes(
            text = transient.inputText,
            phonemeType = "espeak",
            languageFamily = activeVoice?.languageFamily ?: "en"
        )

        PiperUiState(
            inputText = transient.inputText,
            phonemePreview = preview,
            settings = base.settings,
            allVoices = base.voices,
            installedVoices = installed,
            activeVoice = activeVoice,
            availableSpeakers = speakers,
            clips = base.clips,
            latestClip = latestClip,
            playback = base.playback,
            apiConsole = apiConsole,
            isSynthesizing = transient.isSynthesizing,
            isPreviewingVoice = transient.isPreviewingVoice,
            activePreviewFilePath = transient.activePreviewFilePath,
            isSyncingCatalog = transient.isSyncingCatalog,
            activeDownloads = transient.activeDownloads,
            searchQuery = transient.searchQuery,
            selectedLanguageFilter = transient.selectedLanguageFilter,
            selectedQualityFilter = transient.selectedQualityFilter,
            showInstalledOnly = transient.showInstalledOnly,
            errorMessage = transient.errorMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PiperUiState()
    )

    init {
        viewModelScope.launch {
            repository.ensureSeeded()
            syncCatalog(silent = true)
        }
    }

    fun updateInputText(newText: String) {
        transientState.update { it.copy(inputText = newText, errorMessage = null) }
    }

    fun updateSearchQuery(query: String) {
        transientState.update { it.copy(searchQuery = query) }
    }

    fun selectLanguageFilter(language: String) {
        transientState.update { it.copy(selectedLanguageFilter = language) }
    }

    fun selectQualityFilter(quality: String) {
        transientState.update { it.copy(selectedQualityFilter = quality) }
    }

    fun toggleInstalledOnly() {
        transientState.update { it.copy(showInstalledOnly = !it.showInstalledOnly) }
    }

    fun clearError() {
        transientState.update { it.copy(errorMessage = null) }
    }

    fun selectActiveVoice(voice: PiperVoiceEntity) {
        if (!voice.isInstalled) {
            downloadVoice(voice)
            return
        }
        viewModelScope.launch {
            repository.preferences.setActiveVoiceKey(voice.voiceKey, resetSpeaker = true)
            _toastMessages.tryEmit("Active voice: ${voice.displayName} (${voice.languageCode})")
        }
    }

    fun selectDeviceTtsVoice() {
        viewModelScope.launch {
            repository.preferences.setUseDeviceTtsFallback(true)
            repository.preferences.setActiveVoiceKey(DEVICE_TTS_VOICE_KEY, resetSpeaker = true)
            _toastMessages.tryEmit("Selected Device TTS (Instant Local)")
        }
    }

    fun selectSpeakerId(speakerId: Int) {
        viewModelScope.launch {
            repository.preferences.setSpeakerId(speakerId)
        }
    }

    fun updateSynthesisParameters(
        lengthScale: Float = uiState.value.settings.lengthScale,
        noiseScale: Float = uiState.value.settings.noiseScale,
        noiseW: Float = uiState.value.settings.noiseW,
        sentenceSilence: Float = uiState.value.settings.sentenceSilence
    ) {
        viewModelScope.launch {
            repository.preferences.updateParameters(
                lengthScale = lengthScale.coerceIn(0.5f, 2.0f),
                noiseScale = noiseScale.coerceIn(0.0f, 1.0f),
                noiseW = noiseW.coerceIn(0.0f, 1.0f),
                sentenceSilence = sentenceSilence.coerceIn(0.0f, 1.5f)
            )
        }
    }

    fun resetParametersToDefault() {
        updateSynthesisParameters(
            lengthScale = 1.0f,
            noiseScale = 0.667f,
            noiseW = 0.8f,
            sentenceSilence = 0.2f
        )
    }

    fun setDeviceTtsFallback(enabled: Boolean) {
        viewModelScope.launch {
            repository.preferences.setUseDeviceTtsFallback(enabled)
        }
    }

    fun synthesizeCurrentText() {
        val snapshot = uiState.value
        val text = snapshot.inputText.trim()
        if (text.isEmpty()) {
            transientState.update { it.copy(errorMessage = "Enter text to synthesize.") }
            return
        }
        if (snapshot.isSynthesizing) return

        viewModelScope.launch {
            transientState.update { it.copy(isSynthesizing = true, errorMessage = null) }
            try {
                val params = SynthesisParams(
                    lengthScale = snapshot.settings.lengthScale,
                    noiseScale = snapshot.settings.noiseScale,
                    noiseW = snapshot.settings.noiseW,
                    sentenceSilence = snapshot.settings.sentenceSilence,
                    speakerId = snapshot.settings.speakerId
                )
                val clip = repository.synthesizeSpeech(
                    text = text,
                    activeVoice = snapshot.activeVoice,
                    params = params,
                    allowDeviceTtsFallback = snapshot.settings.useDeviceTtsFallback
                )
                transientState.update { it.copy(isSynthesizing = false, pinnedClipId = clip.id) }
                audioPlayer.playFile(clip.filePath, startFromBeginning = true)
            } catch (t: Throwable) {
                transientState.update {
                    it.copy(
                        isSynthesizing = false,
                        errorMessage = t.message ?: "Synthesis failed."
                    )
                }
            }
        }
    }

    fun previewSelectedVoice() {
        val snapshot = uiState.value
        val previewPath = snapshot.activePreviewFilePath
        if (previewPath != null && snapshot.playback.activeFilePath == previewPath && snapshot.playback.isPlaying) {
            audioPlayer.stop()
            return
        }
        if (snapshot.isPreviewingVoice || snapshot.isSynthesizing) return

        viewModelScope.launch {
            transientState.update { it.copy(isPreviewingVoice = true, errorMessage = null) }
            try {
                val params = SynthesisParams(
                    lengthScale = snapshot.settings.lengthScale,
                    noiseScale = snapshot.settings.noiseScale,
                    noiseW = snapshot.settings.noiseW,
                    sentenceSilence = snapshot.settings.sentenceSilence,
                    speakerId = snapshot.settings.speakerId
                )
                val previewFile = repository.synthesizeVoicePreview(
                    activeVoice = snapshot.activeVoice,
                    params = params,
                    allowDeviceTtsFallback = true
                )
                transientState.update {
                    it.copy(
                        isPreviewingVoice = false,
                        activePreviewFilePath = previewFile.absolutePath
                    )
                }
                audioPlayer.playFile(previewFile.absolutePath, startFromBeginning = true)
            } catch (t: Throwable) {
                transientState.update {
                    it.copy(
                        isPreviewingVoice = false,
                        errorMessage = t.message ?: "Could not play voice preview."
                    )
                }
            }
        }
    }

    // --- REST API Server & Client Controls ---

    fun toggleLocalServer(enabled: Boolean) {
        if (enabled) {
            httpServer.start()
            _toastMessages.tryEmit("Piper REST server listening on ${httpServer.state.value.baseUrl}")
        } else {
            httpServer.stop()
            _toastMessages.tryEmit("Piper REST server stopped")
        }
    }

    fun updateServerConfig(port: Int, bindAllInterfaces: Boolean) {
        httpServer.updateConfig(port, bindAllInterfaces)
        apiTransientState.update { it.copy(targetBaseUrl = "http://127.0.0.1:${port.coerceIn(1024, 65535)}") }
    }

    fun clearServerLogs() {
        httpServer.clearLogs()
    }

    fun updateApiTargetUrl(url: String) {
        apiTransientState.update { it.copy(targetBaseUrl = url, lastError = null) }
    }

    fun updateApiTestText(text: String) {
        apiTransientState.update { it.copy(testPromptText = text, lastError = null) }
    }

    fun pingApiHealth() {
        val target = apiTransientState.value.targetBaseUrl.trim()
        if (target.isEmpty()) return
        viewModelScope.launch {
            apiTransientState.update { it.copy(isCallingApi = true, lastError = null) }
            try {
                val res = restClient.checkHealth(target)
                apiTransientState.update {
                    it.copy(
                        isCallingApi = false,
                        lastStatusSummary = "GET /health -> HTTP ${res.statusCode} (${res.roundTripMs}ms) · ${res.rawJson}"
                    )
                }
            } catch (t: Throwable) {
                apiTransientState.update {
                    it.copy(
                        isCallingApi = false,
                        lastError = t.message ?: "Health check failed"
                    )
                }
            }
        }
    }

    fun sendApiPostSynthesis() {
        val apiSnap = apiTransientState.value
        val text = apiSnap.testPromptText.trim()
        val targetUrl = apiSnap.targetBaseUrl.trim()
        if (text.isEmpty() || targetUrl.isEmpty() || apiSnap.isCallingApi) return

        viewModelScope.launch {
            apiTransientState.update { it.copy(isCallingApi = true, lastError = null) }
            try {
                // Auto-start local server if user is testing localhost and forgot to toggle it on
                val isTargetingLocal = targetUrl.contains("127.0.0.1") || targetUrl.contains("localhost")
                if (isTargetingLocal && !httpServer.state.value.isRunning) {
                    val port = targetUrl.substringAfterLast(':').substringBefore('/').toIntOrNull()
                        ?: httpServer.state.value.port
                    httpServer.start(port = port)
                    delay(200L)
                }

                val snapshot = uiState.value
                val params = SynthesisParams(
                    lengthScale = snapshot.settings.lengthScale,
                    noiseScale = snapshot.settings.noiseScale,
                    noiseW = snapshot.settings.noiseW,
                    sentenceSilence = snapshot.settings.sentenceSilence,
                    speakerId = snapshot.settings.speakerId
                )
                val outFile = repository.createApiOutputWavFile()
                val res = restClient.postSynthesize(
                    baseUrl = targetUrl,
                    text = text,
                    voiceKey = snapshot.activeVoice?.voiceKey,
                    params = params,
                    outputFile = outFile
                )

                val voiceLabel = res.serverVoiceHeader?.ifBlank { null }
                    ?: snapshot.activeVoice?.displayName
                    ?: "REST API Voice"
                val clip = repository.saveRestResponseClip(
                    text = text,
                    voiceLabel = voiceLabel,
                    wavFile = res.wavFile,
                    roundTripMs = res.roundTripMs,
                    params = params
                )
                val kb = res.bytesReceived / 1024.0
                apiTransientState.update {
                    it.copy(
                        isCallingApi = false,
                        lastReceivedClipId = clip.id,
                        lastStatusSummary = String.format(
                            Locale.US,
                            "POST /api/tts -> HTTP %d · %s · %.1f KB · %dms",
                            res.statusCode,
                            res.contentType,
                            kb,
                            res.roundTripMs
                        )
                    )
                }
                audioPlayer.playFile(clip.filePath, startFromBeginning = true)
            } catch (t: Throwable) {
                apiTransientState.update {
                    it.copy(
                        isCallingApi = false,
                        lastError = t.message ?: "POST /api/tts request failed"
                    )
                }
            }
        }
    }

    // --- Catalog & Voice Management ---

    fun syncCatalog(silent: Boolean = false) {
        if (transientState.value.isSyncingCatalog) return
        viewModelScope.launch {
            transientState.update { it.copy(isSyncingCatalog = true) }
            try {
                val count = repository.syncCatalogFromHuggingFace()
                if (!silent) {
                    _toastMessages.tryEmit("Synced $count official Piper voices from Hugging Face")
                }
            } catch (t: Throwable) {
                if (!silent) {
                    _toastMessages.tryEmit("Catalog sync unavailable offline: ${t.message ?: "check network"}")
                }
            } finally {
                transientState.update { it.copy(isSyncingCatalog = false) }
            }
        }
    }

    fun downloadVoice(voice: PiperVoiceEntity) {
        if (downloadJobs.containsKey(voice.voiceKey)) return
        val job = viewModelScope.launch {
            transientState.update { state ->
                state.copy(
                    activeDownloads = state.activeDownloads + (
                        voice.voiceKey to DownloadProgress(
                            voiceKey = voice.voiceKey,
                            bytesDownloaded = 0L,
                            totalBytes = voice.onnxSizeBytes,
                            phase = "Connecting to Hugging Face…"
                        )
                    )
                )
            }
            try {
                val installed = repository.downloadVoice(voice) { progress ->
                    transientState.update { state ->
                        state.copy(activeDownloads = state.activeDownloads + (voice.voiceKey to progress))
                    }
                }
                _toastMessages.tryEmit("Installed ${installed.displayName} (${installed.quality.uppercase()})")
            } catch (ce: CancellationException) {
                _toastMessages.tryEmit("Download canceled: ${voice.displayName}")
            } catch (t: Throwable) {
                _toastMessages.tryEmit("Download failed: ${t.message ?: "Network error"}")
            } finally {
                downloadJobs.remove(voice.voiceKey)
                transientState.update { state ->
                    state.copy(activeDownloads = state.activeDownloads - voice.voiceKey)
                }
            }
        }
        downloadJobs[voice.voiceKey] = job
    }

    fun cancelDownload(voiceKey: String) {
        downloadJobs[voiceKey]?.cancel()
        downloadJobs.remove(voiceKey)
        transientState.update { it.copy(activeDownloads = it.activeDownloads - voiceKey) }
    }

    fun deleteInstalledVoice(voice: PiperVoiceEntity) {
        viewModelScope.launch {
            repository.deleteInstalledVoice(voice)
            _toastMessages.tryEmit("Removed ${voice.displayName} weights from device")
        }
    }

    fun importCustomModel(onnxUri: Uri, configUri: Uri, name: String) {
        viewModelScope.launch {
            try {
                val imported = repository.importCustomModel(onnxUri, configUri, name)
                _toastMessages.tryEmit("Imported local Piper model: ${imported.displayName}")
            } catch (t: Throwable) {
                _toastMessages.tryEmit("Import failed: ${t.message ?: "Invalid ONNX/JSON pair"}")
            }
        }
    }

    fun togglePlayClip(clip: RenderedClipEntity) {
        transientState.update { it.copy(pinnedClipId = clip.id) }
        audioPlayer.playFile(clip.filePath)
    }

    fun seekPlayback(fraction: Float) {
        audioPlayer.seekToFraction(fraction)
    }

    fun toggleLoop() {
        audioPlayer.toggleLoop()
    }

    fun loadClipIntoStudio(clip: RenderedClipEntity) {
        transientState.update { it.copy(inputText = clip.text, pinnedClipId = clip.id) }
        updateSynthesisParameters(
            lengthScale = clip.lengthScale,
            noiseScale = clip.noiseScale,
            noiseW = clip.noiseW,
            sentenceSilence = clip.sentenceSilence
        )
        _toastMessages.tryEmit("Loaded script and synthesis parameters into Studio")
    }

    fun deleteClip(clip: RenderedClipEntity) {
        if (uiState.value.playback.activeFilePath == clip.filePath) {
            audioPlayer.stop()
        }
        viewModelScope.launch {
            repository.deleteClip(clip)
            _toastMessages.tryEmit("Deleted clip")
        }
    }

    fun exportClip(clip: RenderedClipEntity, destinationUri: Uri) {
        viewModelScope.launch {
            try {
                repository.exportClipToUri(clip, destinationUri)
                _toastMessages.tryEmit("Exported 16-bit WAV audio successfully")
            } catch (t: Throwable) {
                _toastMessages.tryEmit("Export failed: ${t.message ?: "Could not write file"}")
            }
        }
    }

    private fun parseSpeakers(voice: PiperVoiceEntity?): List<SpeakerOption> {
        if (voice == null || voice.numSpeakers <= 1) return emptyList()
        val parsed = runCatching {
            val obj = JSONObject(voice.speakerMapJson)
            val list = mutableListOf<SpeakerOption>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                list.add(SpeakerOption(id = obj.optInt(key, 0), label = key))
            }
            list.sortedBy { it.id }
        }.getOrDefault(emptyList())

        if (parsed.isNotEmpty()) return parsed.take(64)
        return (0 until voice.numSpeakers.coerceAtMost(64)).map { idx ->
            SpeakerOption(id = idx, label = "Speaker #$idx")
        }
    }

    override fun onCleared() {
        super.onCleared()
        httpServer.stop()
        audioPlayer.release()
        repository.release()
    }
}

private data class BaseDataSnapshot(
    val voices: List<PiperVoiceEntity>,
    val clips: List<RenderedClipEntity>,
    val settings: StudioSettings,
    val playback: PlaybackState
)
