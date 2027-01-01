package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.ArtworkCache
import kotlin.math.abs

private val FallbackBrushes = listOf(
    Brush.linearGradient(listOf(Color(0xFF0E3B31), Color(0xFF142126))),
    Brush.linearGradient(listOf(Color(0xFF1B2E4B), Color(0xFF121826))),
    Brush.linearGradient(listOf(Color(0xFF3A1F3D), Color(0xFF1A1424))),
    Brush.linearGradient(listOf(Color(0xFF42281B), Color(0xFF1E1716))),
    Brush.linearGradient(listOf(Color(0xFF173A3D), Color(0xFF101C22))),
    Brush.linearGradient(listOf(Color(0xFF2D234A), Color(0xFF151426)))
)

private val FallbackAccents = listOf(
    Color(0xFF2EE6A6),
    Color(0xFF66B3FF),
    Color(0xFFE68AF5),
    Color(0xFFFFA866),
    Color(0xFF5AE8D8),
    Color(0xFFB39DFF)
)

private val MONOGRAM_SPLIT_REGEX = Regex("[\\s\\-_•·]+")

@Composable
fun ArtworkTile(
    uri: String,
    size: Dp,
    title: String = "",
    remoteUrl: String? = null,
    cornerRadius: Dp = 12.dp,
    targetDecodePx: Int = 160,
    isActive: Boolean = false,
    largePlaceholder: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coverRevision by ArtworkCache.coverRevision.collectAsState()
    val cachedNow = remember(uri, remoteUrl, targetDecodePx, coverRevision) {
        ArtworkCache.getMemoryCached(uri, remoteUrl, targetDecodePx)
    }
    var bitmap by remember(uri, remoteUrl, targetDecodePx, coverRevision) {
        mutableStateOf(cachedNow)
    }

    LaunchedEffect(uri, remoteUrl, targetDecodePx, coverRevision) {
        if (cachedNow != null) {
            bitmap = cachedNow
            return@LaunchedEffect
        }
        bitmap = when {
            uri.isNotBlank() -> ArtworkCache.load(
                context = context,
                uriString = uri,
                targetSizePx = targetDecodePx,
                remoteFallbackUrl = remoteUrl
            )
            !remoteUrl.isNullOrBlank() -> ArtworkCache.loadRemote(
                context = context,
                urlString = remoteUrl,
                targetSizePx = targetDecodePx
            )
            else -> null
        }
    }

    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val seed = remember(uri, title) {
        abs((if (title.isNotBlank()) title else uri).hashCode())
    }
    val brush = FallbackBrushes[seed % FallbackBrushes.size]
    val accent = FallbackAccents[seed % FallbackAccents.size]
    val monogram = remember(title) { buildMonogram(title) }

    val borderColor = if (isActive) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(brush)
            .border(width = 1.dp, color = borderColor, shape = shape),
        contentAlignment = Alignment.Center
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = stringResource(R.string.cd_artwork),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (monogram != null) {
            Text(
                text = monogram,
                color = accent.copy(alpha = 0.92f),
                fontWeight = FontWeight.Bold,
                fontSize = if (largePlaceholder) {
                    (size.value * 0.24f).sp
                } else {
                    (size.value * 0.34f).coerceIn(13f, 24f).sp
                },
                maxLines = 1
            )
        } else {
            Icon(
                imageVector = if (largePlaceholder) Icons.Rounded.GraphicEq else Icons.Rounded.MusicNote,
                contentDescription = stringResource(R.string.cd_artwork),
                tint = if (isActive || largePlaceholder) {
                    MaterialTheme.colorScheme.primary
                } else {
                    accent.copy(alpha = 0.85f)
                },
                modifier = Modifier.size(if (largePlaceholder) size * 0.28f else size * 0.44f)
            )
        }
    }
}

private fun buildMonogram(title: String): String? {
    val words = title
        .trim()
        .split(MONOGRAM_SPLIT_REGEX)
        .filter { token -> token.any { it.isLetterOrDigit() } }
    if (words.isEmpty()) return null
    val first = words[0].firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: return null
    val second = words.getOrNull(1)?.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()
    return if (second != null) "$first$second" else first.toString()
}

