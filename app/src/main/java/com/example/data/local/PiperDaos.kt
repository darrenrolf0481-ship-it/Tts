package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PiperVoiceDao {
    @Query("SELECT * FROM piper_voices ORDER BY isInstalled DESC, languageEnglish ASC, name ASC, quality ASC")
    fun observeAllVoices(): Flow<List<PiperVoiceEntity>>

    @Query("SELECT * FROM piper_voices WHERE isInstalled = 1 ORDER BY installedAt DESC")
    fun observeInstalledVoices(): Flow<List<PiperVoiceEntity>>

    @Query("SELECT * FROM piper_voices WHERE voiceKey = :voiceKey LIMIT 1")
    suspend fun getVoiceByKey(voiceKey: String): PiperVoiceEntity?

    @Query("SELECT COUNT(*) FROM piper_voices")
    suspend fun countVoices(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVoice(voice: PiperVoiceEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(voices: List<PiperVoiceEntity>)

    @Query(
        """
        UPDATE piper_voices
        SET isInstalled = :isInstalled,
            localOnnxPath = :localOnnxPath,
            localConfigPath = :localConfigPath,
            installedAt = :installedAt
        WHERE voiceKey = :voiceKey
        """
    )
    suspend fun updateInstallStatus(
        voiceKey: String,
        isInstalled: Boolean,
        localOnnxPath: String?,
        localConfigPath: String?,
        installedAt: Long
    )

    @Query(
        """
        UPDATE piper_voices
        SET name = :name,
            languageCode = :languageCode,
            languageFamily = :languageFamily,
            languageEnglish = :languageEnglish,
            languageNative = :languageNative,
            countryEnglish = :countryEnglish,
            quality = :quality,
            numSpeakers = :numSpeakers,
            speakerMapJson = :speakerMapJson,
            onnxRelativePath = :onnxRelativePath,
            configRelativePath = :configRelativePath,
            onnxSizeBytes = :onnxSizeBytes,
            onnxMd5 = :onnxMd5,
            configSizeBytes = :configSizeBytes
        WHERE voiceKey = :voiceKey AND isCustomImport = 0
        """
    )
    suspend fun updateCatalogMetadata(
        voiceKey: String,
        name: String,
        languageCode: String,
        languageFamily: String,
        languageEnglish: String,
        languageNative: String,
        countryEnglish: String,
        quality: String,
        numSpeakers: Int,
        speakerMapJson: String,
        onnxRelativePath: String,
        configRelativePath: String,
        onnxSizeBytes: Long,
        onnxMd5: String,
        configSizeBytes: Long
    )

    @Query("DELETE FROM piper_voices WHERE voiceKey = :voiceKey")
    suspend fun deleteVoiceByKey(voiceKey: String)
}

@Dao
interface RenderedClipDao {
    @Query("SELECT * FROM rendered_clips ORDER BY createdAt DESC")
    fun observeAllClips(): Flow<List<RenderedClipEntity>>

    @Query("SELECT * FROM rendered_clips WHERE id = :id LIMIT 1")
    suspend fun getClipById(id: Long): RenderedClipEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertClip(clip: RenderedClipEntity): Long

    @Query("DELETE FROM rendered_clips WHERE id = :id")
    suspend fun deleteClipById(id: Long)

    @Query("DELETE FROM rendered_clips")
    suspend fun clearAllClips()
}
