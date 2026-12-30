package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.DownloadEntity
import com.example.model.DownloadMode
import com.example.model.MediaFormatOption
import com.example.model.ResolutionSource
import com.example.model.ResolvedVideo
import com.example.model.formatBytes
import com.example.model.formatDuration
import com.example.model.formatSpeed
import com.example.ui.ActiveTransferInfo
import com.example.ui.KlipUiState
import com.example.ui.LookupState
import com.example.ui.components.DownloadRowCard

@Composable
fun FetchScreen(
    uiState: KlipUiState,
    recentDownloads: List<DownloadEntity>,
    onLinkChanged: (String) -> Unit,
    onPasteClick: (String?) -> Unit,
    onClearClick: () -> Unit,
    onFetchClick: () -> Unit,
    onSelectMode: (DownloadMode) -> Unit,
    onSelectFormat: (String) -> Unit,
    onDownloadClick: () -> Unit,
    onCancelTransfer: (Long) -> Unit,
    onOpenDownload: (DownloadEntity) -> Unit,
    onShareDownload: (DownloadEntity) -> Unit,
    onRetryDownload: (DownloadEntity) -> Unit,
    onDeleteDownload: (DownloadEntity) -> Unit,
    onViewAllClick: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboardManager = LocalClipboardManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Minimal Hero Heading + Link Input
            item(key = "input_section") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Drop a link.\nSave video or audio.",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = uiState.linkInput,
                            onValueChange = onLinkChanged,
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.hint_paste_link),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Link,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            trailingIcon = {
                                if (uiState.linkInput.isEmpty()) {
                                    IconButton(
                                        onClick = {
                                            keyboard?.hide()
                                            onPasteClick(clipboardManager.getText()?.text)
                                        },
                                        modifier = Modifier.testTag("paste_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.ContentPaste,
                                            contentDescription = stringResource(R.string.cd_paste),
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                } else {
                                    IconButton(
                                        onClick = onClearClick,
                                        modifier = Modifier.testTag("clear_link_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = stringResource(R.string.cd_clear),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    keyboard?.hide()
                                    onFetchClick()
                                }
                            ),
                            shape = MaterialTheme.shapes.medium,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                cursorColor = MaterialTheme.colorScheme.primary
                            ),
                            textStyle = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("url_input")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.helper_supported_links),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )

                        Button(
                            onClick = {
                                keyboard?.hide()
                                onFetchClick()
                            },
                            enabled = uiState.linkInput.isNotBlank() && uiState.lookupState !is LookupState.Loading,
                            shape = MaterialTheme.shapes.small,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.onSurface,
                                contentColor = MaterialTheme.colorScheme.background,
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            ),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("fetch_button")
                        ) {
                            if (uiState.lookupState is LookupState.Loading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.action_fetch),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }
            }

            // Dynamic Lookup State Section
            item(key = "lookup_result") {
                AnimatedVisibility(
                    visible = uiState.lookupState !is LookupState.Idle,
                    enter = fadeIn(spring()) + expandVertically(spring()),
                    exit = fadeOut(spring()) + shrinkVertically(spring())
                ) {
                    when (val state = uiState.lookupState) {
                        LookupState.Idle -> Unit
                        LookupState.Loading -> LoadingPreviewCard()
                        is LookupState.Error -> ErrorPreviewCard(
                            message = state.message,
                            onRetry = onFetchClick
                        )
                        is LookupState.Ready -> {
                            val activeForVideo = uiState.activeTransfers.values.firstOrNull {
                                it.videoId == state.video.videoId
                            }
                            ResolvedVideoCard(
                                video = state.video,
                                selectedMode = uiState.selectedMode,
                                selectedFormatId = uiState.selectedFormatId,
                                activeTransfer = activeForVideo,
                                onSelectMode = onSelectMode,
                                onSelectFormat = onSelectFormat,
                                onDownloadClick = onDownloadClick,
                                onCancelTransfer = onCancelTransfer,
                                onOpenSettings = onOpenSettings
                            )
                        }
                    }
                }
            }

            // Recent Downloads or Clean Empty State
            if (recentDownloads.isNotEmpty()) {
                item(key = "recent_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.recent_downloads),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        TextButton(
                            onClick = onViewAllClick,
                            modifier = Modifier.testTag("view_all_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_view_all),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                items(recentDownloads.take(3), key = { it.id }) { item ->
                    DownloadRowCard(
                        entity = item,
                        activeTransfer = uiState.activeTransfers[item.id],
                        onOpen = { onOpenDownload(item) },
                        onShare = { onShareDownload(item) },
                        onRetry = { onRetryDownload(item) },
                        onCancel = { onCancelTransfer(item.id) },
                        onDelete = { onDeleteDownload(item) }
                    )
                }
            } else if (uiState.lookupState is LookupState.Idle) {
                item(key = "empty_home") {
                    MinimalEmptyHomeState(modifier = Modifier.padding(top = 36.dp))
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun LoadingPreviewCard() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.large)
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(20.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = stringResource(R.string.status_fetching),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ErrorPreviewCard(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.errorContainer)
            .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f), MaterialTheme.shapes.large)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
        }
        OutlinedButton(
            onClick = onRetry,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.height(48.dp)
        ) {
            Text(stringResource(R.string.action_retry))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResolvedVideoCard(
    video: ResolvedVideo,
    selectedMode: DownloadMode,
    selectedFormatId: String?,
    activeTransfer: ActiveTransferInfo?,
    onSelectMode: (DownloadMode) -> Unit,
    onSelectFormat: (String) -> Unit,
    onDownloadClick: () -> Unit,
    onCancelTransfer: (Long) -> Unit,
    onOpenSettings: () -> Unit
) {
    val isAudio = selectedMode == DownloadMode.AUDIO
    val options = if (isAudio) video.audioOptions else video.videoOptions
    val selectedOption = options.firstOrNull { it.id == selectedFormatId } ?: options.firstOrNull()
    val accentColor by animateColorAsState(
        targetValue = if (isAudio) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
        label = "accentColor"
    )
    val accentContainer by animateColorAsState(
        targetValue = if (isAudio) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
        label = "accentContainer"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.large)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 16:9 Video Thumbnail with subtle dark bottom gradient & metadata badges
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            AsyncImage(
                model = video.thumbnailUrl,
                contentDescription = stringResource(R.string.cd_video_thumbnail),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, MaterialTheme.colorScheme.background.copy(alpha = 0.72f))
                        )
                    )
            )
            // Source badge top-left
            Box(
                modifier = Modifier
                    .padding(10.dp)
                    .align(Alignment.TopStart)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.78f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (video.source == ResolutionSource.CUSTOM_SERVER) {
                        stringResource(R.string.label_server_badge)
                    } else {
                        stringResource(R.string.label_direct_badge)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (video.source == ResolutionSource.CUSTOM_SERVER) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }

            // Duration badge bottom-right
            val durationText = formatDuration(video.durationSeconds)
            if (durationText.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .padding(10.dp)
                        .align(Alignment.BottomEnd)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.84f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = durationText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        // Title & Channel
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = video.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = video.channel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Segmented Mode Toggle: Video | Audio
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ModeSegment(
                label = "Video · MP4",
                icon = Icons.Rounded.Videocam,
                selected = selectedMode == DownloadMode.VIDEO,
                accentColor = MaterialTheme.colorScheme.primary,
                accentContainer = MaterialTheme.colorScheme.primaryContainer,
                onClick = { onSelectMode(DownloadMode.VIDEO) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("mode_video_button")
            )
            val audioBadge = if (video.source == ResolutionSource.CUSTOM_SERVER) "MP3" else "M4A"
            ModeSegment(
                label = "Audio · $audioBadge",
                icon = Icons.Rounded.GraphicEq,
                selected = selectedMode == DownloadMode.AUDIO,
                accentColor = MaterialTheme.colorScheme.secondary,
                accentContainer = MaterialTheme.colorScheme.secondaryContainer,
                onClick = { onSelectMode(DownloadMode.AUDIO) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("mode_audio_button")
            )
        }

        // Quality / Bitrate Selection Chips
        if (options.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                options.forEach { opt ->
                    QualityChip(
                        option = opt,
                        selected = opt.id == selectedOption?.id,
                        accentColor = accentColor,
                        accentContainer = accentContainer,
                        onClick = { onSelectFormat(opt.id) }
                    )
                }
            }
        }

        // Optional extraction note when direct stream is limited or restricted
        if (!video.extractionNote.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = video.extractionNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("note_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = stringResource(R.string.cd_settings),
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Primary Download Action or Inline Active Progress
        if (activeTransfer != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .background(accentContainer)
                    .border(1.dp, accentColor.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val info = buildString {
                        if (activeTransfer.totalBytes > 0L) {
                            append("${activeTransfer.progressPercent}% · ")
                            append(formatBytes(activeTransfer.bytesDownloaded))
                            append(" / ")
                            append(formatBytes(activeTransfer.totalBytes))
                        } else {
                            append("Downloading ")
                            append(formatBytes(activeTransfer.bytesDownloaded))
                        }
                        val spd = formatSpeed(activeTransfer.speedBytesPerSecond)
                        if (spd.isNotEmpty()) append(" · $spd")
                    }
                    Text(
                        text = info,
                        style = MaterialTheme.typography.labelMedium,
                        color = accentColor,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { onCancelTransfer(activeTransfer.recordId) },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.action_cancel),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (activeTransfer.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { activeTransfer.progressPercent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = accentColor,
                        trackColor = MaterialTheme.colorScheme.background.copy(alpha = 0.4f)
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = accentColor,
                        trackColor = MaterialTheme.colorScheme.background.copy(alpha = 0.4f)
                    )
                }
            }
        } else {
            val buttonLabel = if (selectedOption != null) {
                if (isAudio) {
                    "Download ${selectedOption.extension.uppercase()} · ${selectedOption.label}"
                } else {
                    "Download Video · ${selectedOption.label}"
                }
            } else {
                "Configure Endpoint"
            }
            val buttonBg = if (selectedOption == null) {
                MaterialTheme.colorScheme.surfaceContainerHighest
            } else {
                accentColor
            }
            val buttonFg = when {
                selectedOption == null -> MaterialTheme.colorScheme.onSurface
                isAudio -> MaterialTheme.colorScheme.background
                else -> Color.White
            }

            Button(
                onClick = onDownloadClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("download_button"),
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.buttonColors(
                    containerColor = buttonBg,
                    contentColor = buttonFg
                )
            ) {
                Icon(
                    imageVector = if (selectedOption == null) Icons.Outlined.Tune else Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = buttonLabel,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
private fun ModeSegment(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    accentColor: Color,
    accentContainer: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accentContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun QualityChip(
    option: MediaFormatOption,
    selected: Boolean,
    accentColor: Color,
    accentContainer: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) accentContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                width = 1.dp,
                color = if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.small
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag("quality_chip_${option.id}"),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = option.label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) accentColor else MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = option.sublabel,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) accentColor.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MinimalEmptyHomeState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.ArrowDownward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
        }
        Text(
            text = stringResource(R.string.empty_home_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(R.string.empty_home_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
