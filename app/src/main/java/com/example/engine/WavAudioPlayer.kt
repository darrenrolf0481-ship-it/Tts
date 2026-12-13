package com.example.engine

import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class PlaybackState(
    val activeFilePath: String? = null,
    val isPlaying: Boolean = false,
    val isLooping: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
) {
    val progress: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

class WavAudioPlayer(private val scope: CoroutineScope) {

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var tickerJob: Job? = null

    fun playFile(filePath: String, startFromBeginning: Boolean = false) {
        val file = File(filePath)
        if (!file.exists()) return

        val current = _state.value
        if (current.activeFilePath == filePath && mediaPlayer != null && !startFromBeginning) {
            if (current.isPlaying) {
                pause()
            } else {
                resume()
            }
            return
        }

        stopInternal(keepLoop = current.isLooping)

        runCatching {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(filePath)
                isLooping = _state.value.isLooping
                prepare()
                setOnCompletionListener {
                    if (!isLooping) {
                        tickerJob?.cancel()
                        _state.update {
                            it.copy(isPlaying = false, positionMs = it.durationMs)
                        }
                    }
                }
                start()
            }
            mediaPlayer = player
            _state.update {
                it.copy(
                    activeFilePath = filePath,
                    isPlaying = true,
                    positionMs = 0L,
                    durationMs = player.duration.toLong().coerceAtLeast(1L)
                )
            }
            startTicker()
        }
    }

    fun pause() {
        val player = mediaPlayer ?: return
        if (player.isPlaying) {
            player.pause()
        }
        tickerJob?.cancel()
        _state.update { it.copy(isPlaying = false, positionMs = player.currentPosition.toLong()) }
    }

    fun resume() {
        val player = mediaPlayer ?: return
        if (_state.value.positionMs >= _state.value.durationMs - 50L) {
            player.seekTo(0)
        }
        player.start()
        _state.update { it.copy(isPlaying = true) }
        startTicker()
    }

    fun seekToFraction(fraction: Float) {
        val player = mediaPlayer ?: return
        val duration = player.duration.coerceAtLeast(1)
        val targetMs = (fraction.coerceIn(0f, 1f) * duration).toInt()
        player.seekTo(targetMs)
        _state.update { it.copy(positionMs = targetMs.toLong()) }
    }

    fun toggleLoop() {
        val next = !_state.value.isLooping
        mediaPlayer?.isLooping = next
        _state.update { it.copy(isLooping = next) }
    }

    fun stop() {
        stopInternal(keepLoop = _state.value.isLooping)
    }

    private fun stopInternal(keepLoop: Boolean) {
        tickerJob?.cancel()
        tickerJob = null
        mediaPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        }
        mediaPlayer = null
        _state.value = PlaybackState(isLooping = keepLoop)
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val player = mediaPlayer ?: break
                if (!player.isPlaying) break
                _state.update {
                    it.copy(
                        positionMs = player.currentPosition.toLong(),
                        durationMs = player.duration.toLong().coerceAtLeast(it.durationMs)
                    )
                }
                delay(40L)
            }
        }
    }

    fun release() {
        stopInternal(keepLoop = false)
    }
}
