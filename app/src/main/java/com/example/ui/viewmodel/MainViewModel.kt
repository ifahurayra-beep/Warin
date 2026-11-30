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
import com.example.data.model.DownloadTaskState
import com.example.data.model.ExtractionErrorType
import com.example.data.model.LibraryFilter
import com.example.data.model.ThemeMode
import com.example.data.model.UserPreferences
import com.example.data.model.VideoQuality
import com.example.data.network.ExtractionResult
import com.example.data.network.FacebookVideoExtractor
import com.example.data.network.VideoDownloadManager
import com.example.data.repository.VideoRepository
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
    data object GallerySaveFailed : UiEvent
    data object RequestLegacyWritePermission : UiEvent
}

class MainViewModel(
    private val repository: VideoRepository,
    private val preferencesRepository: PreferencesRepository,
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
        if (_taskState.value !is DownloadTaskState.Downloading) {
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
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _taskState.value = DownloadTaskState.Downloading(
                title = info.title,
                quality = effectiveQuality,
                progress = 0f,
                downloadedBytes = 0L,
                totalBytes = 0L,
            )

            val outcome = repository.downloadAndSave(
                info = info,
                selectedQuality = effectiveQuality,
                saveToGallery = wantsGallery,
                onProgress = { progress, downloaded, total ->
                    _taskState.value = DownloadTaskState.Downloading(
                        title = info.title,
                        quality = effectiveQuality,
                        progress = progress,
                        downloadedBytes = downloaded,
                        totalBytes = total,
                    )
                },
                onSavingGallery = {
                    _taskState.value = DownloadTaskState.SavingToGallery(info.title)
                },
            )

            outcome.onSuccess { savedEntity ->
                _taskState.value = DownloadTaskState.Completed(
                    videoId = savedEntity.id,
                    title = savedEntity.title,
                    savedToGallery = savedEntity.isSavedInGallery,
                )
            }.onFailure { err ->
                _taskState.value = DownloadTaskState.Error(
                    ExtractionErrorType.DOWNLOAD_FAILED,
                    err.localizedMessage,
                )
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
                if (result.isSuccess) UiEvent.SavedToGallery else UiEvent.GallerySaveFailed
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
                    extractor = FacebookVideoExtractor(),
                    downloadManager = VideoDownloadManager(app),
                    galleryExporter = GalleryExporter(app),
                )
                val prefs = PreferencesRepository(app)
                return MainViewModel(repo, prefs) as T
            }
        }
    }
}
