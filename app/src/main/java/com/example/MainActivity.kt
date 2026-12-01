package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.model.ThemeMode
import com.example.ui.localization.LocalAppStrings
import com.example.ui.localization.stringsFor
import com.example.ui.navigation.BrowserRoute
import com.example.ui.navigation.HomeRoute
import com.example.ui.navigation.LibraryRoute
import com.example.ui.navigation.PlayerRoute
import com.example.ui.navigation.SettingsRoute
import com.example.ui.screens.BrowserScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VideoPlayerScreen
import com.example.ui.theme.ClipVaultTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.UiEvent
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var sharedTextCallback: ((String) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialSharedText = extractSharedText(intent)

        setContent {
            val viewModel: MainViewModel = viewModel(factory = MainViewModel.Factory)

            LaunchedEffect(initialSharedText) {
                if (!initialSharedText.isNullOrBlank()) {
                    viewModel.onIncomingSharedText(initialSharedText)
                }
            }

            sharedTextCallback = { text ->
                viewModel.onIncomingSharedText(text)
            }

            ClipVaultApp(viewModel = viewModel)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedText(intent)?.let { sharedText ->
            sharedTextCallback?.invoke(sharedText)
        }
    }

    private fun extractSharedText(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        if (intent.type != "text/plain") return null
        return intent.getStringExtra(Intent.EXTRA_TEXT)
    }
}

private data class TopNavItem(
    val route: Any,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
)

@Composable
private fun ClipVaultApp(viewModel: MainViewModel) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val strings = remember(prefs.language) { stringsFor(prefs.language) }

    val darkTheme = when (prefs.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    ClipVaultTheme(darkTheme = darkTheme) {
        CompositionLocalProvider(LocalAppStrings provides strings) {
            ClipVaultRootScaffold(viewModel = viewModel)
        }
    }
}

@Composable
private fun ClipVaultRootScaffold(viewModel: MainViewModel) {
    val strings = LocalAppStrings.current
    val context = LocalContext.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    val urlInput by viewModel.urlInput.collectAsStateWithLifecycle()
    val taskState by viewModel.taskState.collectAsStateWithLifecycle()
    val selectedQuality by viewModel.selectedQuality.collectAsStateWithLifecycle()
    val saveDirectlyToGallery by viewModel.saveDirectlyToGallery.collectAsStateWithLifecycle()
    val recentVideos by viewModel.recentVideos.collectAsStateWithLifecycle()
    val filteredVideos by viewModel.filteredVideos.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val libraryFilter by viewModel.libraryFilter.collectAsStateWithLifecycle()
    val browserCurrentUrl by viewModel.browserCurrentUrl.collectAsStateWithLifecycle()
    val browserScanState by viewModel.browserScanState.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()

    val legacyWritePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { granted -> viewModel.onLegacyWritePermissionResult(granted) },
    )

    val hasLegacyWritePermission: () -> Boolean = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            true
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                UiEvent.SavedToGallery -> snackbarHostState.showSnackbar(strings.savedToGalleryToast)
                UiEvent.SavedToMusic -> snackbarHostState.showSnackbar(strings.savedToMusicToast)
                UiEvent.GallerySaveFailed -> snackbarHostState.showSnackbar(strings.gallerySaveFailedToast)
                is UiEvent.BrowserError -> snackbarHostState.showSnackbar(strings.messageForError(event.errorType))
                UiEvent.RequestLegacyWritePermission -> {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        legacyWritePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    }
                }
            }
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val isPlayerScreen = currentDestination?.hasRoute<PlayerRoute>() == true

    val navItems = remember(strings) {
        listOf(
            TopNavItem(
                route = HomeRoute,
                label = strings.navDownloader,
                selectedIcon = Icons.Rounded.Download,
                unselectedIcon = Icons.Outlined.Download,
                testTag = "nav_home",
            ),
            TopNavItem(
                route = BrowserRoute,
                label = strings.navBrowser,
                selectedIcon = Icons.Rounded.Public,
                unselectedIcon = Icons.Outlined.Public,
                testTag = "nav_browser",
            ),
            TopNavItem(
                route = LibraryRoute,
                label = strings.navLibrary,
                selectedIcon = Icons.Rounded.VideoLibrary,
                unselectedIcon = Icons.Outlined.VideoLibrary,
                testTag = "nav_library",
            ),
            TopNavItem(
                route = SettingsRoute,
                label = strings.navSettings,
                selectedIcon = Icons.Rounded.Settings,
                unselectedIcon = Icons.Outlined.Settings,
                testTag = "nav_settings",
            ),
        )
    }

    val navigateToTopLevel: (Any) -> Unit = { targetRoute ->
        navController.navigate(targetRoute) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp && !isPlayerScreen

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = if (isPlayerScreen) WindowInsets(0, 0, 0, 0) else WindowInsets.statusBars,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!isPlayerScreen && !useNavRail) {
                    NavigationBar {
                        navItems.forEach { item ->
                            val selected = when (item.route) {
                                HomeRoute -> currentDestination?.hasRoute<HomeRoute>() == true
                                BrowserRoute -> currentDestination?.hasRoute<BrowserRoute>() == true
                                LibraryRoute -> currentDestination?.hasRoute<LibraryRoute>() == true
                                SettingsRoute -> currentDestination?.hasRoute<SettingsRoute>() == true
                                else -> false
                            }
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTopLevel(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label,
                                    )
                                },
                                label = { Text(item.label) },
                                modifier = Modifier.testTag(item.testTag),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useNavRail) {
                    NavigationRail(
                        modifier = Modifier
                            .fillMaxHeight()
                            .windowInsetsPadding(WindowInsets.statusBars),
                    ) {
                        navItems.forEach { item ->
                            val selected = when (item.route) {
                                HomeRoute -> currentDestination?.hasRoute<HomeRoute>() == true
                                BrowserRoute -> currentDestination?.hasRoute<BrowserRoute>() == true
                                LibraryRoute -> currentDestination?.hasRoute<LibraryRoute>() == true
                                SettingsRoute -> currentDestination?.hasRoute<SettingsRoute>() == true
                                else -> false
                            }
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTopLevel(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label,
                                    )
                                },
                                label = { Text(item.label) },
                                modifier = Modifier.testTag(item.testTag),
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = HomeRoute,
                    modifier = Modifier.weight(1f),
                ) {
                    composable<HomeRoute> {
                        HomeScreen(
                            urlInput = urlInput,
                            taskState = taskState,
                            selectedQuality = selectedQuality,
                            saveDirectlyToGallery = saveDirectlyToGallery,
                            recentVideos = recentVideos,
                            currentLanguage = preferences.language,
                            onUrlChange = viewModel::onUrlChanged,
                            onClearUrl = viewModel::clearUrl,
                            onFetchVideo = viewModel::fetchVideoInfo,
                            onSelectQuality = viewModel::selectQuality,
                            onToggleSaveToGallery = viewModel::setSaveDirectlyToGallery,
                            onStartDownload = { viewModel.startDownload(hasLegacyWritePermission()) },
                            onPauseDownload = viewModel::pauseDownload,
                            onResumeDownload = { viewModel.resumeDownload(hasLegacyWritePermission()) },
                            onCancelDownload = viewModel::cancelDownload,
                            onToggleLanguage = viewModel::toggleLanguage,
                            onOpenPlayer = { videoId -> navController.navigate(PlayerRoute(videoId)) },
                            onExportToGallery = { video ->
                                viewModel.exportToGallery(video, hasLegacyWritePermission())
                            },
                            onDeleteVideo = viewModel::deleteVideo,
                            onViewAllLibrary = { navigateToTopLevel(LibraryRoute) },
                        )
                    }

                    composable<BrowserRoute> {
                        BrowserScreen(
                            initialUrl = browserCurrentUrl,
                            taskState = taskState,
                            scanState = browserScanState,
                            selectedQuality = selectedQuality,
                            saveDirectlyToGallery = saveDirectlyToGallery,
                            onUpdateBrowserUrl = viewModel::updateBrowserCurrentUrl,
                            onScanBrowserPage = viewModel::scanBrowserPage,
                            onClearBrowserScan = viewModel::clearBrowserScan,
                            onPauseDownload = viewModel::pauseDownload,
                            onResumeDownload = { viewModel.resumeDownload(hasLegacyWritePermission()) },
                            onCancelDownload = viewModel::cancelDownload,
                            onOpenPlayer = { videoId -> navController.navigate(PlayerRoute(videoId)) },
                            onDownloadDetectedStream = { stream, headers, quality, saveToGallery, skipEmbeddedAds ->
                                viewModel.startDirectBrowserDownload(
                                    stream = stream,
                                    headers = headers,
                                    quality = quality,
                                    saveToGallery = saveToGallery,
                                    hasLegacyWritePermission = hasLegacyWritePermission(),
                                    skipEmbeddedAds = skipEmbeddedAds,
                                )
                            },
                            onShowYoutubeBlocked = {
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(strings.browserYoutubeBlocked)
                                }
                            },
                        )
                    }

                    composable<LibraryRoute> {
                        LibraryScreen(
                            videos = filteredVideos,
                            searchQuery = searchQuery,
                            activeFilter = libraryFilter,
                            onSearchQueryChange = viewModel::onSearchQueryChanged,
                            onFilterChange = viewModel::onLibraryFilterChanged,
                            onPlayClick = { videoId -> navController.navigate(PlayerRoute(videoId)) },
                            onSaveToGalleryClick = { video ->
                                viewModel.exportToGallery(video, hasLegacyWritePermission())
                            },
                            onDeleteConfirm = viewModel::deleteVideo,
                        )
                    }

                    composable<SettingsRoute> {
                        SettingsScreen(
                            preferences = preferences,
                            onLanguageChange = viewModel::setLanguage,
                            onDefaultQualityChange = viewModel::setDefaultQuality,
                            onAutoSaveChange = viewModel::setAutoSaveToGallery,
                            onThemeModeChange = viewModel::setThemeMode,
                            onShowCopiedMessage = {
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(strings.copiedToast)
                                }
                            },
                        )
                    }

                    composable<PlayerRoute> { backStackEntry ->
                        val route = backStackEntry.toRoute<PlayerRoute>()
                        val video by viewModel.observeVideo(route.videoId)
                            .collectAsStateWithLifecycle(initialValue = null)

                        VideoPlayerScreen(
                            video = video,
                            onBack = { navController.popBackStack() },
                            onSaveToGallery = { target ->
                                viewModel.exportToGallery(target, hasLegacyWritePermission())
                            },
                        )
                    }
                }
            }
        }
    }
}
