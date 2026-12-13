package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "piper_studio_prefs"
)

data class StudioSettings(
    val activeVoiceKey: String = "",
    val speakerId: Int = 0,
    val lengthScale: Float = 1.0f,
    val noiseScale: Float = 0.667f,
    val noiseW: Float = 0.8f,
    val sentenceSilence: Float = 0.2f,
    val useDeviceTtsFallback: Boolean = true
)

class StudioPreferences(private val context: Context) {

    private object Keys {
        val ACTIVE_VOICE_KEY = stringPreferencesKey("active_voice_key")
        val SPEAKER_ID = intPreferencesKey("speaker_id")
        val LENGTH_SCALE = floatPreferencesKey("length_scale")
        val NOISE_SCALE = floatPreferencesKey("noise_scale")
        val NOISE_W = floatPreferencesKey("noise_w")
        val SENTENCE_SILENCE = floatPreferencesKey("sentence_silence")
        val USE_DEVICE_TTS_FALLBACK = booleanPreferencesKey("use_device_tts_fallback")
    }

    val settingsFlow: Flow<StudioSettings> = context.studioDataStore.data.map { prefs ->
        StudioSettings(
            activeVoiceKey = prefs[Keys.ACTIVE_VOICE_KEY] ?: "",
            speakerId = prefs[Keys.SPEAKER_ID] ?: 0,
            lengthScale = prefs[Keys.LENGTH_SCALE] ?: 1.0f,
            noiseScale = prefs[Keys.NOISE_SCALE] ?: 0.667f,
            noiseW = prefs[Keys.NOISE_W] ?: 0.8f,
            sentenceSilence = prefs[Keys.SENTENCE_SILENCE] ?: 0.2f,
            useDeviceTtsFallback = prefs[Keys.USE_DEVICE_TTS_FALLBACK] ?: true
        )
    }

    suspend fun setActiveVoiceKey(voiceKey: String, resetSpeaker: Boolean = true) {
        context.studioDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_VOICE_KEY] = voiceKey
            if (resetSpeaker) {
                prefs[Keys.SPEAKER_ID] = 0
            }
        }
    }

    suspend fun setSpeakerId(speakerId: Int) {
        context.studioDataStore.edit { prefs ->
            prefs[Keys.SPEAKER_ID] = speakerId
        }
    }

    suspend fun updateParameters(
        lengthScale: Float,
        noiseScale: Float,
        noiseW: Float,
        sentenceSilence: Float
    ) {
        context.studioDataStore.edit { prefs ->
            prefs[Keys.LENGTH_SCALE] = lengthScale
            prefs[Keys.NOISE_SCALE] = noiseScale
            prefs[Keys.NOISE_W] = noiseW
            prefs[Keys.SENTENCE_SILENCE] = sentenceSilence
        }
    }

    suspend fun setUseDeviceTtsFallback(enabled: Boolean) {
        context.studioDataStore.edit { prefs ->
            prefs[Keys.USE_DEVICE_TTS_FALLBACK] = enabled
        }
    }
}
