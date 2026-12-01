package com.example.ui.viewmodel

import android.app.Application
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.data.local.ClipVaultDatabase
import com.example.data.local.DownloadedVideoEntity
import com.example.data.local.PreferencesRepository
import com.example.data.media.GalleryExporter
import com.example.data.model.AppLanguage
import com.example.data.model.BrowserDetectedStream
import com.example.data.model.BrowserScanUiState
import com.example.data.model.DownloadTaskState
import com.example.data.model.ExtractedVideoInfo
import com.example.data.model.ExtractionErrorType
import com.example.data.model.LibraryFilter
import com.example.data.model.MediaPlatform
import com.example.data.model.ThemeMode
import com.example.data.model.UserPreferences
import com.example.data.model.VideoQuality
import com.example.data.network.BrowserPageScanner
import com.example.data.network.DownloadControlHandle
import com.example.data.network.ExtractionResult
import com.example.data.network.SocialMediaExtractor
import com.example.data.network.VideoDownloadManager
import java.net.URI
import com.example.data.repository.DownloadSaveResult
import com.example.data.repository.VideoRepository
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface UiEvent {
    data object SavedToGallery : UiEvent
    data object SavedToMusic : UiEvent
    data object GallerySaveFailed : UiEvent
    data object RequestLegacyWritePermission : UiEvent
    data class BrowserError(val errorType: ExtractionErrorType) : UiEvent
}

class MainViewModel(
    private val repository: VideoRepository,
    private val preferencesRepository: PreferencesRepository,
    private val browserScanner: BrowserPageScanner = BrowserPageScanner(),
) : ViewModel() {

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _taskState = MutableStateFlow<DownloadTaskState>(DownloadTaskState.Idle)
    val taskState: StateFlow<DownloadTaskState> = _taskState.asStateFlow()

    private val _selectedQuality = MutableStateFlow(VideoQuality.HD)
    val selectedQuality: StateFlow<VideoQuality> = _selectedQuality.asStateFlow()

    private val _saveDirectlyToGallery = MutableStateFlow(true)
    val saveDirectlyToGallery: StateFlow<Boolean> = _saveDirectlyToGallery.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _libraryFilter = MutableStateFlow(LibraryFilter.ALL)
    val libraryFilter: StateFlow<LibraryFilter> = _libraryFilter.asStateFlow()

    private val _browserCurrentUrl = MutableStateFlow<String?>(null)
    val browserCurrentUrl: StateFlow<String?> = _browserCurrentUrl.asStateFlow()

    private val _browserScanState = MutableStateFlow(BrowserScanUiState())
    val browserScanState: StateFlow<BrowserScanUiState> = _browserScanState.asStateFlow()

    private val _events = MutableSharedFlow<UiEvent>()
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = UserPreferences(),
        )

    private val allVideos: StateFlow<List<DownloadedVideoEntity>> = repository.allVideos
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    val recentVideos: StateFlow<List<DownloadedVideoEntity>> = allVideos
        .map { it.take(4) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    val filteredVideos: StateFlow<List<DownloadedVideoEntity>> = combine(
        allVideos,
        _searchQuery,
        _libraryFilter,
    ) { list, query, filter ->
        val trimmed = query.trim()
        list.filter { video ->
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.GALLERY_SAVED -> video.isSavedInGallery
                LibraryFilter.HD_ONLY -> video.isHd
                LibraryFilter.AUDIO_ONLY -> video.isAudioOnly
            }
            val matchesQuery = trimmed.isEmpty() ||
                video.title.contains(trimmed, ignoreCase = true) ||
                video.author.contains(trimmed, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    private var activeJob: Job? = null
    private var scanJob: Job? = null
    private var activeDownloadControl: DownloadControlHandle? = null
    private var pendingGalleryExportVideo: DownloadedVideoEntity? = null

    init {
        viewModelScope.launch {
            val initialPrefs = preferencesRepository.preferencesFlow.first()
            _selectedQuality.value = initialPrefs.defaultQuality
            _saveDirectlyToGallery.value = initialPrefs.autoSaveToGallery
        }
    }

    fun onUrlChanged(value: String) {
        _urlInput.value = value
        if (_taskState.value is DownloadTaskState.Error || _taskState.value is DownloadTaskState.Completed) {
            _taskState.value = DownloadTaskState.Idle
        }
    }

    fun clearUrl() {
        _urlInput.value = ""
        val state = _taskState.value
        if (state !is DownloadTaskState.Downloading &&
            state !is DownloadTaskState.Paused &&
            state !is DownloadTaskState.ExtractingAudio &&
            state !is DownloadTaskState.SavingToGallery
        ) {
            _taskState.value = DownloadTaskState.Idle
        }
    }

    fun onIncomingSharedText(sharedText: String) {
        _urlInput.value = sharedText.trim()
        fetchVideoInfo()
    }

    fun fetchVideoInfo() {
        val currentUrl = _urlInput.value.trim()
        if (currentUrl.isEmpty()) {
            _taskState.value = DownloadTaskState.Error(ExtractionErrorType.EMPTY_URL)
            return
        }
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _taskState.value = DownloadTaskState.Extracting
            when (val result = repository.extractVideo(currentUrl)) {
                is ExtractionResult.Success -> {
                    val info = result.info
                    _selectedQuality.value = info.effectiveQuality(preferences.value.defaultQuality)
                    _saveDirectlyToGallery.value = preferences.value.autoSaveToGallery
                    _taskState.value = DownloadTaskState.Ready(info)
                }
                is ExtractionResult.Failure -> {
                    _taskState.value = DownloadTaskState.Error(result.errorType, result.detail)
                }
            }
        }
    }

    fun updateBrowserCurrentUrl(url: String?) {
        _browserCurrentUrl.value = url
    }

    fun clearBrowserScan() {
        scanJob?.cancel()
        _browserScanState.value = BrowserScanUiState()
    }

    fun scanBrowserPage(
        pageUrl: String,
        pageTitle: String,
        jsCandidatesJson: String?,
        networkUrls: List<String>,
        headers: Map<String, String>,
    ) {
        if (pageUrl.isBlank()) return
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _browserScanState.value = _browserScanState.value.copy(
                isScanning = true,
                scannedPageUrl = pageUrl,
            )
            val results = browserScanner.scanPage(
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                jsCandidatesJson = jsCandidatesJson,
                networkUrls = networkUrls,
                headers = headers,
            )
            _browserScanState.value = BrowserScanUiState(
                isScanning = false,
                streams = results,
                scannedPageUrl = pageUrl,
                hasScannedOnce = true,
            )
        }
    }

    fun extractFromBrowserPage(pageUrl: String, headers: Map<String, String>) {
        if (pageUrl.isBlank()) return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _taskState.value = DownloadTaskState.Extracting
            when (val result = repository.extractVideo(pageUrl, headers)) {
                is ExtractionResult.Success -> {
                    val info = result.info
                    _selectedQuality.value = info.effectiveQuality(preferences.value.defaultQuality)
                    _saveDirectlyToGallery.value = preferences.value.autoSaveToGallery
                    _taskState.value = DownloadTaskState.Ready(info)
                }
                is ExtractionResult.Failure -> {
                    _taskState.value = DownloadTaskState.Idle
                    _events.emit(UiEvent.BrowserError(result.errorType))
                }
            }
        }
    }

    fun startDirectBrowserDownload(
        stream: BrowserDetectedStream,
        headers: Map<String, String>,
        quality: VideoQuality,
        saveToGallery: Boolean,
        hasLegacyWritePermission: Boolean,
        skipEmbeddedAds: Boolean = stream.skipEmbeddedAds,
    ) {
        val host = runCatching { URI(stream.pageUrl).host?.removePrefix("www.") }.getOrNull() ?: "Browser"
        val info = ExtractedVideoInfo(
            sourceUrl = stream.pageUrl,
            resolvedUrl = stream.pageUrl,
            title = stream.title.ifBlank { "Web Video" },
            author = host,
            thumbnailUrl = stream.thumbnailUrl,
            durationMs = (stream.durationSec ?: 0) * 1000L,
            hdUrl = stream.url,
            sdUrl = stream.url,
            hdSizeBytes = stream.sizeBytes,
            sdSizeBytes = stream.sizeBytes,
            platform = stream.platform ?: MediaPlatform.WEB,
            requestHeaders = headers,
            skipEmbeddedAds = skipEmbeddedAds,
        )

        if (saveToGallery && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !hasLegacyWritePermission) {
            _selectedQuality.value = quality
            _saveDirectlyToGallery.value = true
            _taskState.value = DownloadTaskState.Ready(info)
            viewModelScope.launch {
                _events.emit(UiEvent.RequestLegacyWritePermission)
            }
            return
        }

        val partFile = repository.createPartFile(info.title)
        launchDownloadJob(
            info = info,
            effectiveQuality = quality,
            wantsGallery = saveToGallery,
            partFile = partFile,
            initialDownloaded = 0L,
            initialTotal = 0L,
        )
    }

    fun selectQuality(quality: VideoQuality) {
        _selectedQuality.value = quality
    }

    fun setSaveDirectlyToGallery(enabled: Boolean) {
        _saveDirectlyToGallery.value = enabled
    }

    fun startDownload(hasLegacyWritePermission: Boolean) {
        val readyState = _taskState.value as? DownloadTaskState.Ready ?: return
        val info = readyState.info
        val wantsGallery = _saveDirectlyToGallery.value

        if (wantsGallery && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !hasLegacyWritePermission) {
            viewModelScope.launch {
                _events.emit(UiEvent.RequestLegacyWritePermission)
            }
            return
        }

        val effectiveQuality = info.effectiveQuality(_selectedQuality.value)
        val partFile = repository.createPartFile(info.title)
        launchDownloadJob(
            info = info,
            effectiveQuality = effectiveQuality,
            wantsGallery = wantsGallery,
            partFile = partFile,
            initialDownloaded = 0L,
            initialTotal = 0L,
        )
    }

    fun pauseDownload() {
        if (_taskState.value is DownloadTaskState.Downloading) {
            activeDownloadControl?.requestPause()
        }
    }

    fun resumeDownload(hasLegacyWritePermission: Boolean) {
        val pausedState = _taskState.value as? DownloadTaskState.Paused ?: return
        if (pausedState.saveToGallery && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !hasLegacyWritePermission) {
            viewModelScope.launch {
                _events.emit(UiEvent.RequestLegacyWritePermission)
            }
            return
        }
        launchDownloadJob(
            info = pausedState.info,
            effectiveQuality = pausedState.quality,
            wantsGallery = pausedState.saveToGallery,
            partFile = File(pausedState.partFilePath),
            initialDownloaded = pausedState.downloadedBytes,
            initialTotal = pausedState.totalBytes,
        )
    }

    fun cancelDownload() {
        val state = _taskState.value
        when (state) {
            is DownloadTaskState.Downloading -> {
                activeDownloadControl?.requestCancel()
            }
            is DownloadTaskState.Paused -> {
                repository.discardPartFile(state.partFilePath)
                _taskState.value = DownloadTaskState.Ready(state.info)
            }
            else -> Unit
        }
    }

    private fun launchDownloadJob(
        info: ExtractedVideoInfo,
        effectiveQuality: VideoQuality,
        wantsGallery: Boolean,
        partFile: File,
        initialDownloaded: Long,
        initialTotal: Long,
    ) {
        val controlHandle = DownloadControlHandle()
        activeDownloadControl = controlHandle
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val initialProgress = if (initialTotal > 0L) {
                (initialDownloaded.toFloat() / initialTotal.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            _taskState.value = DownloadTaskState.Downloading(
                title = info.title,
                quality = effectiveQuality,
                progress = initialProgress,
                downloadedBytes = initialDownloaded,
                totalBytes = initialTotal,
            )

            when (
                val outcome = repository.downloadAndSave(
                    info = info,
                    selectedQuality = effectiveQuality,
                    saveToGallery = wantsGallery,
                    partFile = partFile,
                    controlHandle = controlHandle,
                    onProgress = { progress, downloaded, total ->
                        _taskState.value = DownloadTaskState.Downloading(
                            title = info.title,
                            quality = effectiveQuality,
                            progress = progress,
                            downloadedBytes = downloaded,
                            totalBytes = total,
                        )
                    },
                    onExtractingAudio = {
                        _taskState.value = DownloadTaskState.ExtractingAudio(info.title)
                    },
                    onSavingGallery = {
                        _taskState.value = DownloadTaskState.SavingToGallery(info.title)
                    },
                )
            ) {
                is DownloadSaveResult.Completed -> {
                    val savedEntity = outcome.video
                    _taskState.value = DownloadTaskState.Completed(
                        videoId = savedEntity.id,
                        title = savedEntity.title,
                        savedToGallery = savedEntity.isSavedInGallery,
                        isAudioOnly = savedEntity.isAudioOnly,
                    )
                }
                is DownloadSaveResult.Paused -> {
                    val progress = if (outcome.totalBytes > 0L) {
                        (outcome.downloadedBytes.toFloat() / outcome.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else {
                        -1f
                    }
                    _taskState.value = DownloadTaskState.Paused(
                        info = info,
                        quality = effectiveQuality,
                        saveToGallery = wantsGallery,
                        partFilePath = outcome.partFilePath,
                        progress = progress,
                        downloadedBytes = outcome.downloadedBytes,
                        totalBytes = outcome.totalBytes,
                    )
                }
                DownloadSaveResult.Cancelled -> {
                    _taskState.value = DownloadTaskState.Ready(info)
                }
                is DownloadSaveResult.Failed -> {
                    _taskState.value = DownloadTaskState.Error(
                        ExtractionErrorType.DOWNLOAD_FAILED,
                        outcome.error.localizedMessage,
                    )
                }
            }
        }
    }

    fun exportToGallery(video: DownloadedVideoEntity, hasLegacyWritePermission: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !hasLegacyWritePermission) {
            pendingGalleryExportVideo = video
            viewModelScope.launch {
                _events.emit(UiEvent.RequestLegacyWritePermission)
            }
            return
        }
        viewModelScope.launch {
            val result = repository.exportExistingToGallery(video)
            _events.emit(
                if (result.isSuccess) {
                    if (video.isAudioOnly) UiEvent.SavedToMusic else UiEvent.SavedToGallery
                } else {
                    UiEvent.GallerySaveFailed
                }
            )
        }
    }

    fun onLegacyWritePermissionResult(granted: Boolean) {
        val pending = pendingGalleryExportVideo
        pendingGalleryExportVideo = null
        if (granted) {
            if (pending != null) {
                exportToGallery(pending, hasLegacyWritePermission = true)
            } else if (_taskState.value is DownloadTaskState.Ready) {
                startDownload(hasLegacyWritePermission = true)
            } else if (_taskState.value is DownloadTaskState.Paused) {
                resumeDownload(hasLegacyWritePermission = true)
            }
        } else {
            viewModelScope.launch {
                _events.emit(UiEvent.GallerySaveFailed)
            }
        }
    }

    fun deleteVideo(video: DownloadedVideoEntity) {
        viewModelScope.launch {
            repository.deleteVideo(video)
        }
    }

    fun observeVideo(id: Long): Flow<DownloadedVideoEntity?> = repository.observeVideoById(id)

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun onLibraryFilterChanged(filter: LibraryFilter) {
        _libraryFilter.value = filter
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            preferencesRepository.setLanguage(language)
        }
    }

    fun toggleLanguage() {
        val next = if (preferences.value.language == AppLanguage.BENGALI) {
            AppLanguage.ENGLISH
        } else {
            AppLanguage.BENGALI
        }
        setLanguage(next)
    }

    fun setDefaultQuality(quality: VideoQuality) {
        viewModelScope.launch {
            preferencesRepository.setDefaultQuality(quality)
        }
    }

    fun setAutoSaveToGallery(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutoSaveToGallery(enabled)
            _saveDirectlyToGallery.value = enabled
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            preferencesRepository.setThemeMode(mode)
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                val app = checkNotNull(extras[APPLICATION_KEY]) as Application
                val db = ClipVaultDatabase.getInstance(app)
                val repo = VideoRepository(
                    videoDao = db.videoDao(),
                    extractor = SocialMediaExtractor(),
                    downloadManager = VideoDownloadManager(app),
                    galleryExporter = GalleryExporter(app),
                )
                val prefs = PreferencesRepository(app)
                return MainViewModel(repo, prefs) as T
            }
        }
    }
}
