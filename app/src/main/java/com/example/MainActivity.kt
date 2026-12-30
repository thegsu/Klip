package com.example

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.KlipViewModel
import com.example.ui.components.SettingsSheet
import com.example.ui.screens.FetchScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.theme.KlipTheme

enum class KlipDestination {
    FETCH,
    LIBRARY
}

class MainActivity : ComponentActivity() {

    private val viewModel: KlipViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        handleShareIntent(intent)

        setContent {
            KlipTheme {
                KlipApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)
            viewModel.handleIncomingShareText(shared)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KlipApp(viewModel: KlipViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()

    var currentDestination by rememberSaveable { mutableStateOf(KlipDestination.FETCH) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.consumeSnackbar()
    }

    BackHandler(enabled = currentDestination != KlipDestination.FETCH) {
        currentDestination = KlipDestination.FETCH
    }

    val activeCount = uiState.activeTransfers.size

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpanded = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = MaterialTheme.shapes.medium
                    )
                }
            },
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "klip",
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { viewModel.openSettingsSheet() },
                            modifier = Modifier.testTag("settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = stringResource(R.string.cd_settings),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    )
                )
            },
            bottomBar = {
                if (!isExpanded) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.background,
                            tonalElevation = 0.dp
                        ) {
                            NavigationBarItem(
                                selected = currentDestination == KlipDestination.FETCH,
                                onClick = { currentDestination = KlipDestination.FETCH },
                                icon = {
                                    Icon(
                                        imageVector = if (currentDestination == KlipDestination.FETCH) {
                                            Icons.Rounded.Download
                                        } else {
                                            Icons.Outlined.Download
                                        },
                                        contentDescription = stringResource(R.string.nav_fetch)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(R.string.nav_fetch),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                    selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                ),
                                modifier = Modifier.testTag("nav_fetch_tab")
                            )
                            NavigationBarItem(
                                selected = currentDestination == KlipDestination.LIBRARY,
                                onClick = { currentDestination = KlipDestination.LIBRARY },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (activeCount > 0) {
                                                Badge(
                                                    containerColor = MaterialTheme.colorScheme.primary,
                                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                                ) {
                                                    Text("$activeCount")
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = if (currentDestination == KlipDestination.LIBRARY) {
                                                Icons.Rounded.Folder
                                            } else {
                                                Icons.Outlined.Folder
                                            },
                                            contentDescription = stringResource(R.string.nav_library)
                                        )
                                    }
                                },
                                label = {
                                    Text(
                                        text = stringResource(R.string.nav_library),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                    selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                ),
                                modifier = Modifier.testTag("nav_library_tab")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isExpanded) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.background,
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        NavigationRailItem(
                            selected = currentDestination == KlipDestination.FETCH,
                            onClick = { currentDestination = KlipDestination.FETCH },
                            icon = {
                                Icon(
                                    imageVector = if (currentDestination == KlipDestination.FETCH) {
                                        Icons.Rounded.Download
                                    } else {
                                        Icons.Outlined.Download
                                    },
                                    contentDescription = stringResource(R.string.nav_fetch)
                                )
                            },
                            label = { Text(stringResource(R.string.nav_fetch)) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh
                            )
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        NavigationRailItem(
                            selected = currentDestination == KlipDestination.LIBRARY,
                            onClick = { currentDestination = KlipDestination.LIBRARY },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (activeCount > 0) {
                                            Badge(
                                                containerColor = MaterialTheme.colorScheme.primary,
                                                contentColor = MaterialTheme.colorScheme.onPrimary
                                            ) {
                                                Text("$activeCount")
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (currentDestination == KlipDestination.LIBRARY) {
                                            Icons.Rounded.Folder
                                        } else {
                                            Icons.Outlined.Folder
                                        },
                                        contentDescription = stringResource(R.string.nav_library)
                                    )
                                }
                            },
                            label = { Text(stringResource(R.string.nav_library)) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh
                            )
                        )
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (currentDestination) {
                        KlipDestination.FETCH -> FetchScreen(
                            uiState = uiState,
                            recentDownloads = downloads,
                            onLinkChanged = viewModel::onLinkInputChanged,
                            onPasteClick = viewModel::pasteAndFetch,
                            onClearClick = viewModel::clearLink,
                            onFetchClick = { viewModel.fetchLink() },
                            onSelectMode = viewModel::selectMode,
                            onSelectFormat = viewModel::selectFormat,
                            onDownloadClick = viewModel::startSelectedDownload,
                            onCancelTransfer = viewModel::cancelDownload,
                            onOpenDownload = viewModel::openDownload,
                            onShareDownload = viewModel::shareDownload,
                            onRetryDownload = viewModel::retryDownload,
                            onDeleteDownload = viewModel::deleteDownload,
                            onViewAllClick = { currentDestination = KlipDestination.LIBRARY },
                            onOpenSettings = viewModel::openSettingsSheet
                        )
                        KlipDestination.LIBRARY -> LibraryScreen(
                            downloads = downloads,
                            activeTransfers = uiState.activeTransfers,
                            selectedFilter = uiState.libraryFilter,
                            onSelectFilter = viewModel::setLibraryFilter,
                            onOpenDownload = viewModel::openDownload,
                            onShareDownload = viewModel::shareDownload,
                            onRetryDownload = viewModel::retryDownload,
                            onCancelTransfer = viewModel::cancelDownload,
                            onDeleteDownload = viewModel::deleteDownload,
                            onClearCompleted = viewModel::clearCompletedDownloads
                        )
                    }
                }
            }
        }
    }

    if (uiState.showSettingsSheet) {
        SettingsSheet(
            currentPreferences = preferences,
            onDismiss = viewModel::closeSettingsSheet,
            onSave = viewModel::savePreferences
        )
    }
}
