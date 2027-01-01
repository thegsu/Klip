package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ArtworkCache
import com.example.data.AudioLibraryScanner
import com.example.model.AppTab
import com.example.ui.PlayerViewModel
import com.example.ui.components.MiniPlayerBar
import com.example.ui.components.NowPlayingSheet
import com.example.ui.components.SettingsDrawerSheet
import com.example.ui.screens.DownloadScreen
import com.example.ui.screens.SongsScreen
import com.example.ui.theme.KlipTheme

class MainActivity : ComponentActivity() {

    private val viewModel: PlayerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        handleIncomingIntent(intent)

        setContent {
            KlipTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> viewModel.onUiVisibilityChanged(true)
                            Lifecycle.Event.ON_STOP -> viewModel.onUiVisibilityChanged(false)
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val folderPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree()
                ) { uri ->
                    if (uri != null) {
                        viewModel.onFolderSelected(uri)
                    }
                }

                var askedNotificationPermission by remember { mutableStateOf(false) }
                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { _ -> }

                fun maybeRequestNotificationPermission() {
                    if (askedNotificationPermission) return
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!granted) {
                            askedNotificationPermission = true
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }

                val launchFolderPicker: () -> Unit = {
                    folderPickerLauncher.launch(AudioLibraryScanner.buildInitialMusicUri())
                }

                if (uiState.activeTab == AppTab.DOWNLOAD && !uiState.isNowPlayingExpanded) {
                    BackHandler { viewModel.selectTab(AppTab.SONGS) }
                }

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    val useRail = maxWidth >= 600.dp
                    val activeTrack = uiState.currentTrack
                    val historyCovers = remember(uiState.download.history) {
                        buildMap {
                            uiState.download.history.forEach { item ->
                                val url = item.thumbnailUrl
                                if (!url.isNullOrBlank()) {
                                    put(ArtworkCache.canonicalUriKey(item.uri), url)
                                }
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxSize()) {
                        if (useRail) {
                            SonaNavigationRail(
                                activeTab = uiState.activeTab,
                                onSelectTab = viewModel::selectTab
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .statusBarsPadding(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .widthIn(max = 600.dp)
                            ) {
                                // Shared minimal top bar with sona. wordmark and top-right 3-line Settings menu
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = buildAnnotatedString {
                                            append("sona")
                                            withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary)) {
                                                append(".")
                                            }
                                        },
                                        style = MaterialTheme.typography.displaySmall,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.weight(1f)
                                    )

                                    if (uiState.activeTab == AppTab.SONGS) {
                                        if (uiState.tracks.isNotEmpty()) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                                    .border(
                                                        1.dp,
                                                        MaterialTheme.colorScheme.outline,
                                                        RoundedCornerShape(8.dp)
                                                    )
                                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                Text(
                                                    text = uiState.tracks.size.toString(),
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }

                                        IconButton(
                                            onClick = viewModel::toggleSearchVisibility,
                                            modifier = Modifier.testTag("search_toggle_button")
                                        ) {
                                            Icon(
                                                imageVector = if (uiState.isSearchVisible) {
                                                    Icons.Rounded.Close
                                                } else {
                                                    Icons.Rounded.Search
                                                },
                                                contentDescription = stringResource(
                                                    if (uiState.isSearchVisible) {
                                                        R.string.cd_close_search
                                                    } else {
                                                        R.string.cd_search
                                                    }
                                                ),
                                                tint = if (uiState.isSearchVisible) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onBackground
                                                },
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }

                                    IconButton(
                                        onClick = viewModel::openSettings,
                                        modifier = Modifier.testTag("settings_menu_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Menu,
                                            contentDescription = stringResource(R.string.cd_settings),
                                            tint = MaterialTheme.colorScheme.onBackground,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                }

                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    val contentBottomPad = if (activeTrack != null) 16.dp else 16.dp
                                    when (uiState.activeTab) {
                                        AppTab.SONGS -> SongsScreen(
                                            uiState = uiState,
                                            bottomPadding = contentBottomPad,
                                            onTrackClick = { track ->
                                                maybeRequestNotificationPermission()
                                                viewModel.playTrack(track)
                                            },
                                            onPlayAll = {
                                                maybeRequestNotificationPermission()
                                                viewModel.playAll()
                                            },
                                            onShuffleAll = {
                                                maybeRequestNotificationPermission()
                                                viewModel.shuffleAndPlay()
                                            },
                                            onSearchQueryChange = viewModel::onSearchQueryChange,
                                            onOpenSettings = viewModel::openSettings,
                                            onChooseFolder = launchFolderPicker,
                                            onGoToDownload = { viewModel.selectTab(AppTab.DOWNLOAD) }
                                        )

                                        AppTab.DOWNLOAD -> DownloadScreen(
                                            download = uiState.download,
                                            folderDisplayPath = uiState.folderDisplayPath,
                                            bottomPadding = contentBottomPad,
                                            onLinkChange = viewModel::onDownloadLinkChange,
                                            onClearLink = viewModel::clearDownloadLink,
                                            onFetch = viewModel::fetchLink,
                                            onSelectBitrate = viewModel::selectDownloadBitrate,
                                            onDownload = viewModel::startDownload,
                                            onCancel = viewModel::cancelDownload,
                                            onPlaySaved = {
                                                maybeRequestNotificationPermission()
                                                viewModel.playLastDownloaded()
                                            },
                                            onPlayHistoryItem = { item ->
                                                maybeRequestNotificationPermission()
                                                viewModel.playHistoryItem(item)
                                            },
                                            onRemoveHistoryItem = viewModel::removeHistoryItem,
                                            onClearHistory = viewModel::clearHistory,
                                            onOpenSettings = viewModel::openSettings
                                        )
                                    }
                                }

                                if (activeTrack != null) {
                                    val activeRemoteCover = historyCovers[ArtworkCache.canonicalUriKey(activeTrack.uri)]
                                    MiniPlayerBar(
                                        track = activeTrack,
                                        isPlaying = uiState.isPlaying,
                                        progressFlow = viewModel.playbackProgress,
                                        remoteCoverUrl = activeRemoteCover,
                                        onExpand = viewModel::openNowPlaying,
                                        onTogglePlayPause = viewModel::togglePlayPause,
                                        onNext = viewModel::skipNext,
                                        applyNavBarPadding = useRail
                                    )
                                }
                            }

                            if (!useRail) {
                                SonaBottomBar(
                                    activeTab = uiState.activeTab,
                                    onSelectTab = viewModel::selectTab
                                )
                            }
                        }
                    }

                    // Full-screen Now Playing overlay
                    AnimatedVisibility(
                        visible = uiState.isNowPlayingExpanded && activeTrack != null,
                        enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
                        exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut()
                    ) {
                        if (activeTrack != null) {
                            val activeRemoteCover = historyCovers[ArtworkCache.canonicalUriKey(activeTrack.uri)]
                            NowPlayingSheet(
                                track = activeTrack,
                                trackIndex = uiState.currentTrackIndex,
                                totalTracks = uiState.tracks.size,
                                isPlaying = uiState.isPlaying,
                                progressFlow = viewModel.playbackProgress,
                                shuffleEnabled = uiState.shuffleEnabled,
                                repeatMode = uiState.repeatMode,
                                remoteCoverUrl = activeRemoteCover,
                                onCollapse = viewModel::closeNowPlaying,
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onNext = viewModel::skipNext,
                                onPrevious = viewModel::skipPrevious,
                                onSeek = viewModel::seekTo,
                                onToggleShuffle = viewModel::toggleShuffle,
                                onCycleRepeat = viewModel::cycleRepeatMode
                            )
                        }
                    }

                    if (uiState.isSettingsOpen) {
                        SettingsDrawerSheet(
                            folderDisplayPath = uiState.folderDisplayPath,
                            isCustomFolder = uiState.isCustomFolder,
                            sortOrder = uiState.sortOrder,
                            customServerUrl = uiState.customServerUrl,
                            onDismiss = viewModel::closeSettings,
                            onChooseFolder = launchFolderPicker,
                            onResetDefaultFolder = viewModel::resetToDefaultFolder,
                            onRescan = viewModel::rescan,
                            onSelectSort = viewModel::setSortOrder,
                            onSaveServerUrl = viewModel::setCustomServerUrl
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!shared.isNullOrBlank()) {
                viewModel.handleSharedLink(shared)
            }
        }
    }
}

@Composable
private fun SonaBottomBar(
    activeTab: AppTab,
    onSelectTab: (AppTab) -> Unit
) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onBackground,
        windowInsets = WindowInsets.navigationBars,
        tonalElevation = 0.dp
    ) {
        NavigationBarItem(
            selected = activeTab == AppTab.SONGS,
            onClick = { onSelectTab(AppTab.SONGS) },
            icon = {
                Icon(
                    imageVector = if (activeTab == AppTab.SONGS) {
                        Icons.Rounded.MusicNote
                    } else {
                        Icons.Outlined.MusicNote
                    },
                    contentDescription = stringResource(R.string.nav_songs)
                )
            },
            label = {
                Text(
                    text = stringResource(R.string.nav_songs),
                    style = MaterialTheme.typography.labelMedium
                )
            },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = MaterialTheme.colorScheme.primary,
                selectedTextColor = MaterialTheme.colorScheme.primary,
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.testTag("nav_songs_tab")
        )

        NavigationBarItem(
            selected = activeTab == AppTab.DOWNLOAD,
            onClick = { onSelectTab(AppTab.DOWNLOAD) },
            icon = {
                Icon(
                    imageVector = if (activeTab == AppTab.DOWNLOAD) {
                        Icons.Rounded.Download
                    } else {
                        Icons.Outlined.Download
                    },
                    contentDescription = stringResource(R.string.nav_download)
                )
            },
            label = {
                Text(
                    text = stringResource(R.string.nav_download),
                    style = MaterialTheme.typography.labelMedium
                )
            },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = MaterialTheme.colorScheme.primary,
                selectedTextColor = MaterialTheme.colorScheme.primary,
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.testTag("nav_download_tab")
        )
    }
}

@Composable
private fun SonaNavigationRail(
    activeTab: AppTab,
    onSelectTab: (AppTab) -> Unit
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.statusBarsPadding()
    ) {
        Spacer(modifier = Modifier.weight(1f))
        NavigationRailItem(
            selected = activeTab == AppTab.SONGS,
            onClick = { onSelectTab(AppTab.SONGS) },
            icon = {
                Icon(
                    imageVector = if (activeTab == AppTab.SONGS) {
                        Icons.Rounded.MusicNote
                    } else {
                        Icons.Outlined.MusicNote
                    },
                    contentDescription = stringResource(R.string.nav_songs)
                )
            },
            label = {
                Text(
                    text = stringResource(R.string.nav_songs),
                    style = MaterialTheme.typography.labelMedium
                )
            },
            colors = NavigationRailItemDefaults.colors(
                selectedIconColor = MaterialTheme.colorScheme.primary,
                selectedTextColor = MaterialTheme.colorScheme.primary,
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.testTag("rail_songs_tab")
        )
        NavigationRailItem(
            selected = activeTab == AppTab.DOWNLOAD,
            onClick = { onSelectTab(AppTab.DOWNLOAD) },
            icon = {
                Icon(
                    imageVector = if (activeTab == AppTab.DOWNLOAD) {
                        Icons.Rounded.Download
                    } else {
                        Icons.Outlined.Download
                    },
                    contentDescription = stringResource(R.string.nav_download)
                )
            },
            label = {
                Text(
                    text = stringResource(R.string.nav_download),
                    style = MaterialTheme.typography.labelMedium
                )
            },
            colors = NavigationRailItemDefaults.colors(
                selectedIconColor = MaterialTheme.colorScheme.primary,
                selectedTextColor = MaterialTheme.colorScheme.primary,
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.testTag("rail_download_tab")
        )
        Spacer(modifier = Modifier.weight(1f))
    }
}
