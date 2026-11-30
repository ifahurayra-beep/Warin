package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface VideoDao {
    @Query("SELECT * FROM video_downloads ORDER BY createdAt DESC")
    fun getAllVideos(): Flow<List<DownloadedVideoEntity>>

    @Query("SELECT * FROM video_downloads WHERE id = :id")
    fun observeVideoById(id: Long): Flow<DownloadedVideoEntity?>

    @Query("SELECT * FROM video_downloads WHERE id = :id")
    suspend fun getVideoById(id: Long): DownloadedVideoEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVideo(video: DownloadedVideoEntity): Long

    @Query("UPDATE video_downloads SET galleryUri = :galleryUri WHERE id = :id")
    suspend fun updateGalleryUri(id: Long, galleryUri: String?)

    @Query("DELETE FROM video_downloads WHERE id = :id")
    suspend fun deleteVideoById(id: Long)
}
