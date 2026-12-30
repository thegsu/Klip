package com.example.data.network

import com.example.model.MediaFormatOption
import com.example.model.ResolutionSource
import com.example.model.ResolvedVideo
import com.example.model.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class MediaResolver(
    private val httpClient: OkHttpClient = defaultClient()
) {

    data class OEmbedMetadata(
        val title: String,
        val authorName: String,
        val thumbnailUrl: String
    )

    data class ResolvedDownloadStream(
        val url: String,
        val suggestedFileName: String?,
        val mimeType: String,
        val extension: String
    )

    sealed class ResolveResult {
        data class Success(val video: ResolvedVideo) : ResolveResult()
        data class Error(val message: String) : ResolveResult()
    }

    suspend fun resolve(rawUrl: String, customServerUrl: String): ResolveResult =
        withContext(Dispatchers.IO) {
            val parsed = YouTubeLinkParser.parse(rawUrl)
                ?: return@withContext ResolveResult.Error("Enter a valid YouTube video link.")

            val safeServer = if (customServerUrl.isNotBlank()) {
                YouTubeLinkParser.validateCustomServerUrl(customServerUrl)
            } else {
                ""
            }

            // Always try real oEmbed metadata first for dependable title, channel, and thumbnail
            val oEmbed = fetchOEmbed(parsed.canonicalUrl, parsed.videoId)

            if (!safeServer.isNullOrBlank()) {
                val title = oEmbed?.title ?: "Video ${parsed.videoId}"
                val channel = oEmbed?.authorName ?: "YouTube"
                val thumb = oEmbed?.thumbnailUrl ?: defaultThumbnail(parsed.videoId)

                return@withContext ResolveResult.Success(
                    ResolvedVideo(
                        videoId = parsed.videoId,
                        originalUrl = parsed.originalUrl,
                        canonicalUrl = parsed.canonicalUrl,
                        title = title,
                        channel = channel,
                        durationSeconds = null,
                        thumbnailUrl = thumb,
                        videoOptions = buildServerVideoOptions(),
                        audioOptions = buildServerAudioOptions(),
                        extractionNote = null,
                        source = ResolutionSource.CUSTOM_SERVER
                    )
                )
            }

            // Built-in direct Innertube stream lookup
            val directAttempt = fetchDirectPlayerStreams(parsed, oEmbed)
            if (directAttempt != null) {
                return@withContext ResolveResult.Success(directAttempt)
            }

            if (oEmbed != null) {
                return@withContext ResolveResult.Success(
                    ResolvedVideo(
                        videoId = parsed.videoId,
                        originalUrl = parsed.originalUrl,
                        canonicalUrl = parsed.canonicalUrl,
                        title = oEmbed.title,
                        channel = oEmbed.authorName,
                        durationSeconds = null,
                        thumbnailUrl = oEmbed.thumbnailUrl,
                        videoOptions = emptyList(),
                        audioOptions = emptyList(),
                        extractionNote = "Direct streams are restricted for this video. Add an HTTPS Cobalt endpoint in Preferences to download all qualities and MP3.",
                        source = ResolutionSource.DIRECT
                    )
                )
            }

            ResolveResult.Error("Couldn't reach video metadata. Check your connection and try again.")
        }

    suspend fun resolveStreamUrlForDownload(
        video: ResolvedVideo,
        option: MediaFormatOption,
        customServerUrl: String
    ): Result<ResolvedDownloadStream> = withContext(Dispatchers.IO) {
        if (option.source == ResolutionSource.DIRECT && !option.directUrl.isNullOrBlank()) {
            if (!YouTubeLinkParser.isSafeHttpsMediaUrl(option.directUrl)) {
                return@withContext Result.failure(IOException("Stream URL is not a valid HTTPS address."))
            }
            return@withContext Result.success(
                ResolvedDownloadStream(
                    url = option.directUrl,
                    suggestedFileName = "${YouTubeLinkParser.sanitizeFileName(video.title, video.videoId)}.${option.extension}",
                    mimeType = option.mimeType,
                    extension = option.extension
                )
            )
        }

        val validatedServer = YouTubeLinkParser.validateCustomServerUrl(customServerUrl)
        if (validatedServer.isNullOrBlank()) {
            return@withContext Result.failure(
                IOException("No direct stream available. Configure a custom HTTPS endpoint in Preferences.")
            )
        }

        try {
            val payload = JSONObject().apply {
                put("url", video.canonicalUrl)
                if (option.isAudioOnly) {
                    put("downloadMode", "audio")
                    put("audioFormat", option.extension)
                    put("audioBitrate", option.qualityValue)
                } else {
                    put("downloadMode", "auto")
                    put("videoQuality", option.qualityValue)
                }
            }

            val request = Request.Builder()
                .url(validatedServer)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Converter endpoint returned HTTP ${response.code}.")
                    )
                }
                val json = JSONObject(body)
                val status = json.optString("status")
                when (status) {
                    "tunnel", "redirect", "stream" -> {
                        val streamUrl = json.optString("url")
                        if (!YouTubeLinkParser.isSafeHttpsMediaUrl(streamUrl)) {
                            return@withContext Result.failure(
                                IOException("Endpoint did not return a valid HTTPS download URL.")
                            )
                        }
                        val filename = json.optString("filename").takeIf { it.isNotBlank() }
                        Result.success(
                            ResolvedDownloadStream(
                                url = streamUrl,
                                suggestedFileName = filename,
                                mimeType = option.mimeType,
                                extension = option.extension
                            )
                        )
                    }
                    "error" -> {
                        val errorCode = json.optJSONObject("error")?.optString("code")
                            ?: json.optString("text", "Endpoint reported an error.")
                        Result.failure(IOException(errorCode))
                    }
                    else -> {
                        val fallbackUrl = json.optString("url")
                        if (YouTubeLinkParser.isSafeHttpsMediaUrl(fallbackUrl)) {
                            Result.success(
                                ResolvedDownloadStream(
                                    url = fallbackUrl,
                                    suggestedFileName = null,
                                    mimeType = option.mimeType,
                                    extension = option.extension
                                )
                            )
                        } else {
                            Result.failure(IOException("Unexpected response from converter endpoint."))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Result.failure(IOException(e.message ?: "Failed to contact converter endpoint."))
        }
    }

    private fun fetchOEmbed(canonicalUrl: String, videoId: String): OEmbedMetadata? {
        return try {
            val encoded = URLEncoder.encode(canonicalUrl, "UTF-8")
            val req = Request.Builder()
                .url("https://www.youtube.com/oembed?url=$encoded&format=json")
                .header("User-Agent", USER_AGENT)
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                val title = json.optString("title").ifBlank { "Video $videoId" }
                val author = json.optString("author_name").ifBlank { "YouTube" }
                val thumb = json.optString("thumbnail_url").ifBlank { defaultThumbnail(videoId) }
                OEmbedMetadata(title, author, thumb)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchDirectPlayerStreams(
        parsed: YouTubeLinkParser.ParsedLink,
        oEmbed: OEmbedMetadata?
    ): ResolvedVideo? {
        val clients = listOf(
            PlayerClientConfig(
                clientName = "ANDROID_VR",
                clientVersion = "1.60.19",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            ),
            PlayerClientConfig(
                clientName = "ANDROID",
                clientVersion = "20.10.38",
                userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"
            )
        )

        var fallbackMetaTitle = oEmbed?.title
        var fallbackAuthor = oEmbed?.authorName
        var fallbackDuration: Long? = null
        var fallbackThumb = oEmbed?.thumbnailUrl ?: defaultThumbnail(parsed.videoId)
        var lastReason: String? = null

        for (cfg in clients) {
            val json = executePlayerRequest(parsed.videoId, cfg) ?: continue
            val videoDetails = json.optJSONObject("videoDetails")
            if (videoDetails != null) {
                fallbackMetaTitle = videoDetails.optString("title").ifBlank { fallbackMetaTitle }
                fallbackAuthor = videoDetails.optString("author").ifBlank { fallbackAuthor }
                fallbackDuration = videoDetails.optString("lengthSeconds").toLongOrNull() ?: fallbackDuration
                val thumbs = videoDetails.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                if (thumbs != null && thumbs.length() > 0) {
                    val best = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
                    if (!best.isNullOrBlank() && YouTubeLinkParser.isSafeHttpsMediaUrl(best)) {
                        fallbackThumb = best
                    }
                }
            }

            val playability = json.optJSONObject("playabilityStatus")
            val playabilityStatus = playability?.optString("status").orEmpty()
            if (playabilityStatus != "OK" && playabilityStatus.isNotEmpty()) {
                lastReason = playability?.optString("reason")?.takeIf { it.isNotBlank() }
                    ?: "Playback status: $playabilityStatus"
                continue
            }

            val streamingData = json.optJSONObject("streamingData") ?: continue
            val muxedFormats = streamingData.optJSONArray("formats") ?: JSONArray()
            val adaptiveFormats = streamingData.optJSONArray("adaptiveFormats") ?: JSONArray()

            val videoOptions = parseVideoOptions(muxedFormats, adaptiveFormats)
            val audioOptions = parseAudioOptions(adaptiveFormats)

            if (videoOptions.isNotEmpty() || audioOptions.isNotEmpty()) {
                val note = if (videoOptions.none { !it.isVideoOnlyWarning } && videoOptions.isNotEmpty()) {
                    "Only video-only streams available directly. Add a custom HTTPS endpoint for merged MP4/MP3."
                } else {
                    null
                }
                return ResolvedVideo(
                    videoId = parsed.videoId,
                    originalUrl = parsed.originalUrl,
                    canonicalUrl = parsed.canonicalUrl,
                    title = fallbackMetaTitle ?: "Video ${parsed.videoId}",
                    channel = fallbackAuthor ?: "YouTube",
                    durationSeconds = fallbackDuration,
                    thumbnailUrl = fallbackThumb,
                    videoOptions = videoOptions,
                    audioOptions = audioOptions,
                    extractionNote = note,
                    source = ResolutionSource.DIRECT
                )
            } else {
                lastReason = "Streams require cipher decoding or a custom converter endpoint."
            }
        }

        if (fallbackMetaTitle != null) {
            return ResolvedVideo(
                videoId = parsed.videoId,
                originalUrl = parsed.originalUrl,
                canonicalUrl = parsed.canonicalUrl,
                title = fallbackMetaTitle,
                channel = fallbackAuthor ?: "YouTube",
                durationSeconds = fallbackDuration,
                thumbnailUrl = fallbackThumb,
                videoOptions = emptyList(),
                audioOptions = emptyList(),
                extractionNote = buildFriendlyNote(lastReason),
                source = ResolutionSource.DIRECT
            )
        }

        return null
    }

    private fun executePlayerRequest(videoId: String, cfg: PlayerClientConfig): JSONObject? {
        return try {
            val payload = JSONObject().apply {
                put("videoId", videoId)
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", cfg.clientName)
                        put("clientVersion", cfg.clientVersion)
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
            }

            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", cfg.userAgent)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                if (raw.isBlank()) return null
                JSONObject(raw)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseVideoOptions(
        muxedFormats: JSONArray,
        adaptiveFormats: JSONArray
    ): List<MediaFormatOption> {
        val byQuality = linkedMapOf<Int, MediaFormatOption>()

        // Prefer muxed (audio + video) formats first
        for (i in 0 until muxedFormats.length()) {
            val fmt = muxedFormats.optJSONObject(i) ?: continue
            val directUrl = fmt.optString("url")
            if (directUrl.isBlank() || !YouTubeLinkParser.isSafeHttpsMediaUrl(directUrl)) continue
            val rawMime = fmt.optString("mimeType").substringBefore(';').trim()
            if (!rawMime.startsWith("video/")) continue

            val height = fmt.optInt("height", 0)
            val label = fmt.optString("qualityLabel").ifBlank { if (height > 0) "${height}p" else "Video" }
            val qualityKey = height.takeIf { it > 0 } ?: label.filter { it.isDigit() }.toIntOrNull() ?: 360
            val contentLength = fmt.optString("contentLength").toLongOrNull()
            val ext = if (rawMime.contains("webm")) "webm" else "mp4"
            val sizeText = formatBytes(contentLength)
            val sublabel = listOfNotNull(ext.uppercase(), sizeText.takeIf { it.isNotEmpty() }).joinToString(" · ")

            byQuality[qualityKey] = MediaFormatOption(
                id = "muxed_${fmt.optInt("itag")}_$qualityKey",
                label = label,
                sublabel = sublabel,
                qualityValue = qualityKey.toString(),
                mimeType = rawMime,
                extension = ext,
                contentLengthBytes = contentLength,
                directUrl = directUrl,
                source = ResolutionSource.DIRECT,
                isAudioOnly = false,
                isVideoOnlyWarning = false
            )
        }

        // Fill higher qualities from adaptive MP4 streams if not present as muxed
        for (i in 0 until adaptiveFormats.length()) {
            val fmt = adaptiveFormats.optJSONObject(i) ?: continue
            val directUrl = fmt.optString("url")
            if (directUrl.isBlank() || !YouTubeLinkParser.isSafeHttpsMediaUrl(directUrl)) continue
            val rawMime = fmt.optString("mimeType").substringBefore(';').trim()
            if (!rawMime.equals("video/mp4", ignoreCase = true)) continue

            val height = fmt.optInt("height", 0)
            if (height !in listOf(360, 480, 720, 1080, 1440, 2160)) continue
            if (byQuality.containsKey(height)) continue

            val label = "${height}p"
            val contentLength = fmt.optString("contentLength").toLongOrNull()
            val sizeText = formatBytes(contentLength)
            val sublabel = listOfNotNull("MP4 (muted)", sizeText.takeIf { it.isNotEmpty() }).joinToString(" · ")

            byQuality[height] = MediaFormatOption(
                id = "adapt_${fmt.optInt("itag")}_$height",
                label = label,
                sublabel = sublabel,
                qualityValue = height.toString(),
                mimeType = rawMime,
                extension = "mp4",
                contentLengthBytes = contentLength,
                directUrl = directUrl,
                source = ResolutionSource.DIRECT,
                isAudioOnly = false,
                isVideoOnlyWarning = true
            )
        }

        return byQuality.entries
            .sortedByDescending { it.key }
            .map { it.value }
    }

    private fun parseAudioOptions(adaptiveFormats: JSONArray): List<MediaFormatOption> {
        val candidates = mutableListOf<MediaFormatOption>()
        for (i in 0 until adaptiveFormats.length()) {
            val fmt = adaptiveFormats.optJSONObject(i) ?: continue
            val directUrl = fmt.optString("url")
            if (directUrl.isBlank() || !YouTubeLinkParser.isSafeHttpsMediaUrl(directUrl)) continue
            val rawMime = fmt.optString("mimeType").substringBefore(';').trim()
            if (!rawMime.startsWith("audio/")) continue

            val bitrateBps = fmt.optInt("bitrate", 0)
            val bitrateKbps = (bitrateBps / 1000).coerceAtLeast(32)
            val contentLength = fmt.optString("contentLength").toLongOrNull()
            val ext = when {
                rawMime.contains("mp4") -> "m4a"
                rawMime.contains("mpeg") -> "mp3"
                rawMime.contains("webm") -> "webm"
                else -> "m4a"
            }
            val sizeText = formatBytes(contentLength)
            val sublabel = listOfNotNull(ext.uppercase(), sizeText.takeIf { it.isNotEmpty() }).joinToString(" · ")

            candidates.add(
                MediaFormatOption(
                    id = "audio_${fmt.optInt("itag")}_$bitrateKbps",
                    label = "${bitrateKbps} kbps",
                    sublabel = sublabel,
                    qualityValue = bitrateKbps.toString(),
                    mimeType = if (ext == "m4a") "audio/mp4" else rawMime,
                    extension = ext,
                    bitrateKbps = bitrateKbps,
                    contentLengthBytes = contentLength,
                    directUrl = directUrl,
                    source = ResolutionSource.DIRECT,
                    isAudioOnly = true
                )
            )
        }

        // Deduplicate by extension + rounded bitrate band, prefer M4A first then highest bitrate
        return candidates
            .sortedWith(
                compareByDescending<MediaFormatOption> { it.extension == "m4a" || it.extension == "mp3" }
                    .thenByDescending { it.bitrateKbps ?: 0 }
            )
            .distinctBy { "${it.extension}_${(it.bitrateKbps ?: 0) / 32}" }
            .take(4)
    }

    private fun buildServerVideoOptions(): List<MediaFormatOption> = listOf(
        MediaFormatOption(
            id = "srv_v_1080",
            label = "1080p",
            sublabel = "MP4 · Full HD",
            qualityValue = "1080",
            mimeType = "video/mp4",
            extension = "mp4",
            source = ResolutionSource.CUSTOM_SERVER
        ),
        MediaFormatOption(
            id = "srv_v_720",
            label = "720p",
            sublabel = "MP4 · HD",
            qualityValue = "720",
            mimeType = "video/mp4",
            extension = "mp4",
            source = ResolutionSource.CUSTOM_SERVER
        ),
        MediaFormatOption(
            id = "srv_v_480",
            label = "480p",
            sublabel = "MP4 · SD",
            qualityValue = "480",
            mimeType = "video/mp4",
            extension = "mp4",
            source = ResolutionSource.CUSTOM_SERVER
        ),
        MediaFormatOption(
            id = "srv_v_360",
            label = "360p",
            sublabel = "MP4 · Light",
            qualityValue = "360",
            mimeType = "video/mp4",
            extension = "mp4",
            source = ResolutionSource.CUSTOM_SERVER
        )
    )

    private fun buildServerAudioOptions(): List<MediaFormatOption> = listOf(
        MediaFormatOption(
            id = "srv_a_320",
            label = "320 kbps",
            sublabel = "MP3 · High",
            qualityValue = "320",
            mimeType = "audio/mpeg",
            extension = "mp3",
            bitrateKbps = 320,
            source = ResolutionSource.CUSTOM_SERVER,
            isAudioOnly = true
        ),
        MediaFormatOption(
            id = "srv_a_192",
            label = "192 kbps",
            sublabel = "MP3 · Balanced",
            qualityValue = "192",
            mimeType = "audio/mpeg",
            extension = "mp3",
            bitrateKbps = 192,
            source = ResolutionSource.CUSTOM_SERVER,
            isAudioOnly = true
        ),
        MediaFormatOption(
            id = "srv_a_128",
            label = "128 kbps",
            sublabel = "MP3 · Small",
            qualityValue = "128",
            mimeType = "audio/mpeg",
            extension = "mp3",
            bitrateKbps = 128,
            source = ResolutionSource.CUSTOM_SERVER,
            isAudioOnly = true
        )
    )

    private fun buildFriendlyNote(reason: String?): String {
        val base = if (!reason.isNullOrBlank()) {
            "$reason "
        } else {
            "Direct streams aren't available for this video. "
        }
        return "${base}Add an HTTPS Cobalt endpoint in Preferences for full quality video and MP3."
    }

    private fun defaultThumbnail(videoId: String): String =
        "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    private data class PlayerClientConfig(
        val clientName: String,
        val clientVersion: String,
        val userAgent: String
    )

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
