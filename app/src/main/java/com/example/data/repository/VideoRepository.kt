package com.example.data.repository

import android.net.Uri
import com.example.data.local.DownloadedVideoEntity
import com.example.data.local.VideoDao
import com.example.data.media.AudioExtractor
import com.example.data.media.GalleryExporter
import com.example.data.model.ExtractedVideoInfo
import com.example.data.model.VideoQuality
import com.example.data.network.DownloadControlHandle
import com.example.data.network.DownloadExecutionResult
import com.example.data.network.ExtractionResult
import com.example.data.network.SocialMediaExtractor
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
    private val extractor: SocialMediaExtractor,
    private val downloadManager: VideoDownloadManager,
    private val galleryExporter: GalleryExporter,
    private val audioExtractor: AudioExtractor = AudioExtractor(),
) {
    val allVideos: Flow<List<DownloadedVideoEntity>> = videoDao.getAllVideos()

    fun observeVideoById(id: Long): Flow<DownloadedVideoEntity?> = videoDao.observeVideoById(id)

    suspend fun getVideoById(id: Long): DownloadedVideoEntity? = videoDao.getVideoById(id)

    suspend fun extractVideo(
        rawInput: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ExtractionResult {
        return extractor.extractVideoInfo(rawInput, extraHeaders)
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
        onExtractingAudio: () -> Unit,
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
                extraHeaders = info.requestHeaders,
                skipEmbeddedAds = info.skipEmbeddedAds,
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
                val downloadedFile = result.outcome.file
                val isAudioOnly = effectiveQuality == VideoQuality.AUDIO

                val finalFile: File = if (isAudioOnly) {
                    onExtractingAudio()
                    val m4aFile = File(
                        downloadedFile.parentFile,
                        downloadedFile.nameWithoutExtension + ".m4a",
                    )
                    val extraction = audioExtractor.extractAudioToM4a(downloadedFile, m4aFile)
                    runCatching { downloadedFile.delete() }
                    extraction.getOrElse { err ->
                        return DownloadSaveResult.Failed(err)
                    }
                } else {
                    downloadedFile
                }

                var galleryUriString: String? = null
                if (saveToGallery) {
                    onSavingGallery()
                    val exportResult = if (isAudioOnly) {
                        galleryExporter.saveAudioToMusic(finalFile, info.title)
                    } else {
                        galleryExporter.saveVideoToGallery(finalFile, info.title)
                    }
                    exportResult.onSuccess { uri -> galleryUriString = uri.toString() }
                }

                val qualityLabel = when (effectiveQuality) {
                    VideoQuality.HD -> "HD"
                    VideoQuality.SD -> "SD"
                    VideoQuality.AUDIO -> "AUDIO"
                }

                val entity = DownloadedVideoEntity(
                    title = info.title,
                    author = info.author,
                    sourceUrl = info.resolvedUrl,
                    thumbnailUrl = info.thumbnailUrl,
                    localFilePath = finalFile.absolutePath,
                    galleryUri = galleryUriString,
                    qualityLabel = qualityLabel,
                    fileSizeBytes = finalFile.length(),
                    durationMs = info.durationMs,
                )
                val insertedId = videoDao.insertVideo(entity)
                DownloadSaveResult.Completed(entity.copy(id = insertedId))
            }
        }
    }

    suspend fun exportExistingToGallery(video: DownloadedVideoEntity): Result<Uri> {
        val file = File(video.localFilePath)
        val result = if (video.isAudioOnly) {
            galleryExporter.saveAudioToMusic(file, video.title)
        } else {
            galleryExporter.saveVideoToGallery(file, video.title)
        }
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
