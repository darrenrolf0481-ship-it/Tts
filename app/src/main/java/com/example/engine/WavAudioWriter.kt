package com.example.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object WavAudioWriter {

    private const val BITS_PER_SAMPLE = 16
    private const val CHANNELS = 1

    fun writeMono16BitWav(
        samples: FloatArray,
        sampleRate: Int,
        outputFile: File
    ) {
        outputFile.parentFile?.mkdirs()

        // Soft-limit only if peak exceeds 0.99 to preserve natural dynamics without harsh clipping
        var maxAbs = 0f
        for (s in samples) {
            val a = abs(s)
            if (a > maxAbs) maxAbs = a
        }
        val gain = if (maxAbs > 0.99f) 0.98f / maxAbs else 1.0f

        val pcmDataSize = samples.size * 2
        val byteRate = sampleRate * CHANNELS * BITS_PER_SAMPLE / 8
        val blockAlign = (CHANNELS * BITS_PER_SAMPLE / 8).toShort()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcmDataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk size
            putShort(1) // PCM format
            putShort(CHANNELS.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(BITS_PER_SAMPLE.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmDataSize)
        }

        val pcmBuffer = ByteBuffer.allocate(pcmDataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) {
            val clamped = (sample * gain).coerceIn(-1.0f, 1.0f)
            val pcm16 = (clamped * 32767f).toInt().toShort()
            pcmBuffer.putShort(pcm16)
        }

        BufferedOutputStream(FileOutputStream(outputFile)).use { out ->
            out.write(header.array())
            out.write(pcmBuffer.array())
            out.flush()
        }
    }

    fun computeWaveformPeaks(samples: FloatArray, bucketCount: Int = 64): List<Float> {
        if (samples.isEmpty()) return List(bucketCount) { 0.08f }
        val step = max(1, samples.size / bucketCount)
        val rawPeaks = FloatArray(bucketCount)
        var maxPeak = 0.001f

        for (b in 0 until bucketCount) {
            val start = b * step
            if (start >= samples.size) break
            val end = min(samples.size, start + step)
            var sumSq = 0.0
            for (i in start until end) {
                val v = samples[i].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / max(1, end - start)).toFloat()
            rawPeaks[b] = rms
            if (rms > maxPeak) maxPeak = rms
        }

        return rawPeaks.map { peak ->
            (peak / maxPeak).coerceIn(0.08f, 1.0f)
        }
    }

    data class WavInfo(
        val sampleRate: Int,
        val durationMs: Long,
        val peaks: List<Float>
    )

    fun inspectWavFile(file: File, bucketCount: Int = 64): WavInfo {
        if (!file.exists() || file.length() < 44) {
            return WavInfo(22050, 0L, List(bucketCount) { 0.1f })
        }

        FileInputStream(file).use { input ->
            val headerBytes = ByteArray(44)
            val read = input.read(headerBytes)
            if (read < 44) {
                return WavInfo(22050, 0L, List(bucketCount) { 0.1f })
            }
            val bb = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
            val channels = bb.getShort(22).toInt().coerceAtLeast(1)
            val sampleRate = bb.getInt(24).coerceAtLeast(8000)
            val bitsPerSample = bb.getShort(34).toInt().coerceAtLeast(8)
            val bytesPerSample = (bitsPerSample / 8) * channels

            val remainingBytes = (file.length() - 44L).coerceAtLeast(0L)
            val totalFrames = remainingBytes / bytesPerSample.coerceAtLeast(1)
            val durationMs = (totalFrames * 1000L) / sampleRate

            val dataBytes = input.readBytes()
            val sampleCount = dataBytes.size / 2
            val floats = FloatArray(sampleCount)
            val dataBuf = ByteBuffer.wrap(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until sampleCount) {
                floats[i] = dataBuf.short / 32768f
            }
            val peaks = computeWaveformPeaks(floats, bucketCount)
            return WavInfo(sampleRate = sampleRate, durationMs = durationMs, peaks = peaks)
        }
    }
}
