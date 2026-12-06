package com.autowork.voice.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.autowork.voice.data.model.RecordingEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): RecordingEntity?

    @Query("SELECT * FROM recordings WHERE status IN (:statuses) ORDER BY createdAtMillis ASC")
    suspend fun getByStatuses(statuses: List<String>): List<RecordingEntity>

    @Query(
        """
        SELECT * FROM recordings
        WHERE status = 'COMPLETED'
          AND localCleanedUp = 0
          AND localFilePath IS NOT NULL
          AND completedAtMillis IS NOT NULL
          AND completedAtMillis <= :cutoffMillis
        """
    )
    suspend fun getEligibleForCleanup(cutoffMillis: Long): List<RecordingEntity>

    @Query("SELECT * FROM recordings WHERE metadataDirty = 1 AND remoteRecordingId IS NOT NULL")
    suspend fun getMetadataDirty(): List<RecordingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RecordingEntity)

    @Update
    suspend fun update(entity: RecordingEntity)

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query(
        """
        UPDATE recordings
        SET uploadProgress = :progress,
            status = :status,
            updatedAtMillis = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateUploadProgress(
        id: String,
        status: String,
        progress: Int,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE recordings
        SET status = :status,
            errorStage = :errorStage,
            errorMessage = :errorMessage,
            updatedAtMillis = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateStatusAndError(
        id: String,
        status: String,
        errorStage: String?,
        errorMessage: String?,
        updatedAt: Long,
    )
}
