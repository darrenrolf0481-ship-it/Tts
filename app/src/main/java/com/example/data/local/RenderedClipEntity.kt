package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "rendered_clips")
data class RenderedClipEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val text: String,
    val voiceKey: String,
    val voiceDisplayName: String,
    val engineLabel: String, // "PIPER ONNX" or "DEVICE TTS"
    val speakerName: String?,
    val filePath: String,
    val durationMs: Long,
    val synthesisMs: Long,
    val rtf: Float,
    val sampleRate: Int,
    val lengthScale: Float,
    val noiseScale: Float,
    val noiseW: Float,
    val sentenceSilence: Float,
    val waveformPeaksCsv: String,
    val phonemePreview: String,
    val createdAt: Long = System.currentTimeMillis()
) {
    fun parsedPeaks(): List<Float> {
        if (waveformPeaksCsv.isBlank()) return emptyList()
        return waveformPeaksCsv.split(',').mapNotNull { it.toFloatOrNull() }
    }
}
