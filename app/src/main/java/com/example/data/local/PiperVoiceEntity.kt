package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "piper_voices")
data class PiperVoiceEntity(
    @PrimaryKey val voiceKey: String,
    val name: String,
    val languageCode: String,
    val languageFamily: String,
    val languageEnglish: String,
    val languageNative: String,
    val countryEnglish: String,
    val quality: String, // x_low, low, medium, high
    val numSpeakers: Int,
    val speakerMapJson: String, // JSON map of speakerName -> speakerId
    val onnxRelativePath: String,
    val configRelativePath: String,
    val onnxSizeBytes: Long,
    val onnxMd5: String,
    val configSizeBytes: Long,
    val isInstalled: Boolean = false,
    val isCustomImport: Boolean = false,
    val localOnnxPath: String? = null,
    val localConfigPath: String? = null,
    val installedAt: Long = 0L
) {
    val displayName: String
        get() = name.replaceFirstChar { it.uppercase() }

    val qualitySampleRateLabel: String
        get() = when (quality.lowercase()) {
            "x_low" -> "X-LOW · 16 kHz"
            "low" -> "LOW · 16 kHz"
            "medium" -> "MEDIUM · 22.05 kHz"
            "high" -> "HIGH · 22.05 kHz"
            else -> quality.uppercase()
        }

    val totalSizeMb: Double
        get() = (onnxSizeBytes + configSizeBytes) / (1024.0 * 1024.0)
}
