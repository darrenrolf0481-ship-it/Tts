package com.example.engine

import org.json.JSONObject
import java.io.File

data class PiperModelConfig(
    val sampleRate: Int = 22050,
    val phonemeType: String = "espeak",
    val espeakVoice: String = "en-us",
    val defaultNoiseScale: Float = 0.667f,
    val defaultLengthScale: Float = 1.0f,
    val defaultNoiseW: Float = 0.8f,
    val numSpeakers: Int = 1,
    val speakerIdMap: Map<String, Int> = emptyMap(),
    val phonemeIdMap: Map<String, List<Long>> = emptyMap()
) {
    companion object {
        fun parse(jsonFile: File): PiperModelConfig {
            val raw = jsonFile.readText(Charsets.UTF_8)
            return parseString(raw)
        }

        fun parseString(rawJson: String): PiperModelConfig {
            val root = JSONObject(rawJson)

            val audioObj = root.optJSONObject("audio")
            val sampleRate = audioObj?.optInt("sample_rate", 22050) ?: 22050

            val espeakObj = root.optJSONObject("espeak")
            val espeakVoice = espeakObj?.optString("voice", "en-us") ?: "en-us"

            val inferenceObj = root.optJSONObject("inference")
            val noiseScale = inferenceObj?.optDouble("noise_scale", 0.667)?.toFloat() ?: 0.667f
            val lengthScale = inferenceObj?.optDouble("length_scale", 1.0)?.toFloat() ?: 1.0f
            val noiseW = inferenceObj?.optDouble("noise_w", 0.8)?.toFloat() ?: 0.8f

            val phonemeType = root.optString("phoneme_type", "espeak").ifBlank { "espeak" }
            val numSpeakers = root.optInt("num_speakers", 1).coerceAtLeast(1)

            val speakerMap = mutableMapOf<String, Int>()
            root.optJSONObject("speaker_id_map")?.let { spObj ->
                val keys = spObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    speakerMap[key] = spObj.optInt(key, 0)
                }
            }

            val phonemeMap = mutableMapOf<String, List<Long>>()
            root.optJSONObject("phoneme_id_map")?.let { pObj ->
                val keys = pObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val arr = pObj.optJSONArray(key)
                    if (arr != null) {
                        val ids = mutableListOf<Long>()
                        for (i in 0 until arr.length()) {
                            ids.add(arr.getLong(i))
                        }
                        phonemeMap[key] = ids
                    }
                }
            }

            return PiperModelConfig(
                sampleRate = sampleRate,
                phonemeType = phonemeType,
                espeakVoice = espeakVoice,
                defaultNoiseScale = noiseScale,
                defaultLengthScale = lengthScale,
                defaultNoiseW = noiseW,
                numSpeakers = numSpeakers,
                speakerIdMap = speakerMap,
                phonemeIdMap = phonemeMap
            )
        }
    }
}

data class SynthesisParams(
    val lengthScale: Float = 1.0f,
    val noiseScale: Float = 0.667f,
    val noiseW: Float = 0.8f,
    val sentenceSilence: Float = 0.2f,
    val speakerId: Int = 0
)

data class SynthesisOutput(
    val filePath: String,
    val durationMs: Long,
    val synthesisMs: Long,
    val rtf: Float,
    val sampleRate: Int,
    val waveformPeaks: List<Float>,
    val phonemePreview: String,
    val engineLabel: String
)
