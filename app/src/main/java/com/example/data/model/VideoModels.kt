package com.example.data.model

enum class VideoQuality {
    HD,
    SD,
    AUDIO,
}

enum class AppLanguage {
    BENGALI,
    ENGLISH,
}

enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT,
}

enum class LibraryFilter {
    ALL,
    GALLERY_SAVED,
    HD_ONLY,
    AUDIO_ONLY,
}

enum class MediaPlatform(val displayName: String) {
    FACEBOOK("Facebook"),
    INSTAGRAM("Instagram"),
    PINTEREST("Pinterest"),
    TIKTOK("TikTok"),
    WEB("Browser"),
}

enum class StreamCategory {
    MAIN_VIDEO,
    AD_VIDEO,
    PREVIEW_OR_CLIP,
}

enum class StreamFormat {
    MP4,
    HLS_M3U8,
}

enum class BrowserScanFilter {
    ALL,
    MAIN_ONLY,
    ADS_ONLY,
}

data class BrowserDetectedStream(
    val url: String,
    val title: String,
    val pageUrl: String,
    val label: String,
    val platform: MediaPlatform? = null,
    val category: StreamCategory = StreamCategory.MAIN_VIDEO,
    val format: StreamFormat = StreamFormat.MP4,
    val qualityTag: String? = null,
    val sizeBytes: Long? = null,
    val durationSec: Int? = null,
    val resolution: String? = null,
    val thumbnailUrl: String? = null,
    val adReason: String? = null,
    val hasEmbeddedAds: Boolean = false,
    val skipEmbeddedAds: Boolean = true,
)

data class BrowserScanUiState(
    val isScanning: Boolean = false,
    val streams: List<BrowserDetectedStream> = emptyList(),
    val scannedPageUrl: String? = null,
    val hasScannedOnce: Boolean = false,
)

data class ExtractedVideoInfo(
    val sourceUrl: String,
    val resolvedUrl: String,
    val title: String,
    val author: String,
    val thumbnailUrl: String?,
    val durationMs: Long,
    val hdUrl: String?,
    val sdUrl: String?,
    val hdSizeBytes: Long?,
    val sdSizeBytes: Long?,
    val platform: MediaPlatform = MediaPlatform.FACEBOOK,
    val requestHeaders: Map<String, String> = emptyMap(),
    val skipEmbeddedAds: Boolean = true,
) {
    val hasHd: Boolean get() = !hdUrl.isNullOrBlank()
    val hasSd: Boolean get() = !sdUrl.isNullOrBlank()

    fun streamUrlFor(quality: VideoQuality): String? = when (quality) {
        VideoQuality.HD -> hdUrl ?: sdUrl
        VideoQuality.SD -> sdUrl ?: hdUrl
        VideoQuality.AUDIO -> sdUrl ?: hdUrl
    }

    fun effectiveQuality(preferred: VideoQuality): VideoQuality = when (preferred) {
        VideoQuality.HD -> if (hasHd) VideoQuality.HD else VideoQuality.SD
        VideoQuality.SD -> if (hasSd) VideoQuality.SD else VideoQuality.HD
        VideoQuality.AUDIO -> VideoQuality.AUDIO
    }
}

sealed interface DownloadTaskState {
    data object Idle : DownloadTaskState
    data object Extracting : DownloadTaskState
    data class Ready(val info: ExtractedVideoInfo) : DownloadTaskState
    data class Downloading(
        val title: String,
        val quality: VideoQuality,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : DownloadTaskState
    data class Paused(
        val info: ExtractedVideoInfo,
        val quality: VideoQuality,
        val saveToGallery: Boolean,
        val partFilePath: String,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : DownloadTaskState
    data class ExtractingAudio(val title: String) : DownloadTaskState
    data class SavingToGallery(val title: String) : DownloadTaskState
    data class Completed(
        val videoId: Long,
        val title: String,
        val savedToGallery: Boolean,
        val isAudioOnly: Boolean = false,
    ) : DownloadTaskState
    data class Error(val errorType: ExtractionErrorType, val detail: String? = null) : DownloadTaskState
}

enum class ExtractionErrorType {
    EMPTY_URL,
    INVALID_URL,
    YOUTUBE_NOT_SUPPORTED,
    NETWORK_ERROR,
    NO_VIDEO_FOUND,
    PRIVATE_OR_LOGIN_REQUIRED,
    DOWNLOAD_FAILED,
    GALLERY_PERMISSION_REQUIRED,
}

data class UserPreferences(
    val language: AppLanguage = AppLanguage.BENGALI,
    val defaultQuality: VideoQuality = VideoQuality.HD,
    val autoSaveToGallery: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
)
