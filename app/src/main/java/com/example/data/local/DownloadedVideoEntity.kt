package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "video_downloads")
data class DownloadedVideoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val author: String,
    val sourceUrl: String,
    val thumbnailUrl: String?,
    val localFilePath: String,
    val galleryUri: String?,
    val qualityLabel: String,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val isSavedInGallery: Boolean get() = !galleryUri.isNullOrBlank()
    val isHd: Boolean get() = qualityLabel.equals("HD", ignoreCase = true)
    val isAudioOnly: Boolean get() = qualityLabel.equals("AUDIO", ignoreCase = true)
}
