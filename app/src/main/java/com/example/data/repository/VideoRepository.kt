package com.example.data.repository

import android.net.Uri
import com.example.data.local.DownloadedVideoEntity
import com.example.data.local.VideoDao
import com.example.data.media.GalleryExporter
import com.example.data.model.ExtractedVideoInfo
import com.example.data.model.VideoQuality
import com.example.data.network.DownloadControlHandle
import com.example.data.network.DownloadExecutionResult
import com.example.data.network.ExtractionResult
import com.example.data.network.FacebookVideoExtractor
import com.example.data.network.VideoDownloadManager
import kotlinx.coroutines.flow.Flow
import java.io.File

sealed interface DownloadSaveResult {
    data class Completed(val video: DownloadedVideoEntity) : DownloadSaveResult
    data class Paused(
        val partFilePath: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : DownloadSaveResult
    data object Cancelled : DownloadSaveResult
    data class Failed(val error: Throwable) : DownloadSaveResult
}

class VideoRepository(
    private val videoDao: VideoDao,
    private val extractor: FacebookVideoExtractor,
    private val downloadManager: VideoDownloadManager,
    private val galleryExporter: GalleryExporter,
) {
    val allVideos: Flow<List<DownloadedVideoEntity>> = videoDao.getAllVideos()

    fun observeVideoById(id: Long): Flow<DownloadedVideoEntity?> = videoDao.observeVideoById(id)

    suspend fun getVideoById(id: Long): DownloadedVideoEntity? = videoDao.getVideoById(id)

    suspend fun extractVideo(rawInput: String): ExtractionResult {
        return extractor.extractVideoInfo(rawInput)
    }

    fun createPartFile(title: String): File = downloadManager.createPartFile(title)

    fun discardPartFile(partFilePath: String) {
        runCatching { File(partFilePath).delete() }
    }

    suspend fun downloadAndSave(
        info: ExtractedVideoInfo,
        selectedQuality: VideoQuality,
        saveToGallery: Boolean,
        partFile: File,
        controlHandle: DownloadControlHandle,
        onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit,
        onSavingGallery: () -> Unit,
    ): DownloadSaveResult {
        val effectiveQuality = info.effectiveQuality(selectedQuality)
        val streamUrl = info.streamUrlFor(effectiveQuality)
            ?: return DownloadSaveResult.Failed(IllegalStateException("No downloadable stream URL found"))

        return when (
            val result = downloadManager.downloadVideo(
                streamUrl = streamUrl,
                title = info.title,
                partFile = partFile,
                controlHandle = controlHandle,
                onProgress = onProgress,
            )
        ) {
            is DownloadExecutionResult.Paused -> DownloadSaveResult.Paused(
                partFilePath = result.partFile.absolutePath,
                downloadedBytes = result.downloadedBytes,
                totalBytes = result.totalBytes,
            )
            DownloadExecutionResult.Cancelled -> DownloadSaveResult.Cancelled
            is DownloadExecutionResult.Failed -> DownloadSaveResult.Failed(result.error)
            is DownloadExecutionResult.Completed -> {
                val outcome = result.outcome
                var galleryUriString: String? = null
                if (saveToGallery) {
                    onSavingGallery()
                    galleryExporter.saveVideoToGallery(outcome.file, info.title)
                        .onSuccess { uri -> galleryUriString = uri.toString() }
                }

                val qualityLabel = when (effectiveQuality) {
                    VideoQuality.HD -> "HD"
                    VideoQuality.SD -> "SD"
                }

                val entity = DownloadedVideoEntity(
                    title = info.title,
                    author = info.author,
                    sourceUrl = info.resolvedUrl,
                    thumbnailUrl = info.thumbnailUrl,
                    localFilePath = outcome.file.absolutePath,
                    galleryUri = galleryUriString,
                    qualityLabel = qualityLabel,
                    fileSizeBytes = outcome.totalBytes,
                    durationMs = info.durationMs,
                )
                val insertedId = videoDao.insertVideo(entity)
                DownloadSaveResult.Completed(entity.copy(id = insertedId))
            }
        }
    }

    suspend fun exportExistingToGallery(video: DownloadedVideoEntity): Result<Uri> {
        val file = File(video.localFilePath)
        val result = galleryExporter.saveVideoToGallery(file, video.title)
        result.onSuccess { uri ->
            videoDao.updateGalleryUri(video.id, uri.toString())
        }
        return result
    }

    suspend fun deleteVideo(video: DownloadedVideoEntity) {
        runCatching { File(video.localFilePath).delete() }
        videoDao.deleteVideoById(video.id)
    }
}
