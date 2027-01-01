package com.example.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ResolvedAudio(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val streamUrl: String,
    val mimeType: String,
    val contentLength: Long,
    val headers: Map<String, String>,
    val clientName: String,
    val thumbnailUrl: String? = null,
    val isServerMp3: Boolean = false
)

class HttpStatusException(val code: Int, override val message: String) : IOException(message)

class MediaResolver {

    private val client = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(6, 30, TimeUnit.SECONDS))
        .retryOnConnectionFailure(true)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private data class ClientSpec(
        val name: String,
        val clientId: String,
        val version: String,
        val userAgent: String,
        val osName: String? = null,
        val osVersion: String? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val androidSdkVersion: Int? = null,
        val thirdPartyEmbed: Boolean = false
    )

    private val clients = listOf(
        ClientSpec(
            name = "VISIONOS",
            clientId = "101",
            version = "0.1",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15",
            osName = "visionOS",
            osVersion = "1.2",
            deviceMake = "Apple",
            deviceModel = "RealityDevice14,1"
        ),
        ClientSpec(
            name = "IOS",
            clientId = "5",
            version = "20.10.4",
            userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            osName = "iOS",
            osVersion = "18.3.2",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2"
        ),
        ClientSpec(
            name = "ANDROID_VR",
            clientId = "28",
            version = "1.62.27",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            osName = "Android",
            osVersion = "12L",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = 32
        ),
        ClientSpec(
            name = "ANDROID",
            clientId = "3",
            version = "20.10.38",
            userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14; gzip)",
            osName = "Android",
            osVersion = "14",
            androidSdkVersion = 34
        ),
        ClientSpec(
            name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            clientId = "85",
            version = "2.0",
            userAgent = "Mozilla/5.0 (Cobalt/23.lts.2.309559-gold) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/104.0.5112.102 Safari/537.36",
            thirdPartyEmbed = true
        )
    )

    suspend fun resolvePreview(
        rawUrl: String,
        customServerUrl: String = "",
        bitrateKbps: Int = 192,
        skipClients: Set<String> = emptySet()
    ): Result<ResolvedAudio> = withContext(Dispatchers.IO) {
        val videoId = YouTubeLinkParser.extractVideoId(rawUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Enter a valid YouTube link"))

        val serverBase = YouTubeLinkParser.validateCustomServerUrl(customServerUrl)
        if (!serverBase.isNullOrEmpty()) {
            val serverResult = resolveViaCobalt(videoId, rawUrl, serverBase, bitrateKbps)
            if (serverResult.isSuccess) return@withContext serverResult
        }

        val (oEmbed, visitorData) = coroutineScope {
            val oEmbedJob = async { fetchOEmbed(videoId) }
            val visitorJob = async { fetchVisitorData() }
            oEmbedJob.await() to visitorJob.await()
        }

        var lastError: Throwable? = null
        val orderedClients = clients.filter { it.name !in skipClients }
        if (orderedClients.isEmpty()) {
            return@withContext Result.failure(
                IOException("No working audio source left for this link")
            )
        }

        for (spec in orderedClients) {
            try {
                val resolved = resolveViaInnertube(videoId, spec, visitorData, oEmbed)
                if (resolved != null && probeStream(resolved.streamUrl, resolved.headers)) {
                    return@withContext Result.success(resolved)
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }

        Result.failure(lastError ?: IOException("Could not resolve audio stream"))
    }

    private fun resolveViaCobalt(
        videoId: String,
        rawUrl: String,
        serverBase: String,
        bitrateKbps: Int
    ): Result<ResolvedAudio> {
        return runCatching {
            val oEmbed = fetchOEmbed(videoId)
            val cleanUrl = YouTubeLinkParser.extractFirstUrl(rawUrl)
                ?: "https://www.youtube.com/watch?v=$videoId"
            val payload = JSONObject().apply {
                put("url", cleanUrl)
                put("downloadMode", "audio")
                put("audioFormat", "mp3")
                put("audioBitrate", bitrateKbps.toString())
            }
            val request = Request.Builder()
                .url("$serverBase/")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw HttpStatusException(response.code, "Server HTTP ${response.code}")
                }
                val body = JSONObject(response.body?.string().orEmpty())
                val status = body.optString("status")
                if (status != "tunnel" && status != "redirect") {
                    throw IOException(body.optString("error", "Server returned $status"))
                }
                val url = body.optString("url")
                if (!YouTubeLinkParser.isSafeHttpsMediaUrl(url)) {
                    throw IOException("Invalid server audio URL")
                }
                ResolvedAudio(
                    videoId = videoId,
                    title = oEmbed.first ?: body.optString("filename").substringBeforeLast('.').ifBlank { "Track" },
                    artist = oEmbed.second.orEmpty(),
                    durationSec = 0L,
                    streamUrl = url,
                    mimeType = "audio/mpeg",
                    contentLength = -1L,
                    headers = mapOf("Accept-Encoding" to "identity"),
                    clientName = "COBALT",
                    thumbnailUrl = oEmbed.third,
                    isServerMp3 = true
                )
            }
        }
    }

    private fun resolveViaInnertube(
        videoId: String,
        spec: ClientSpec,
        visitorData: String?,
        oEmbed: Triple<String?, String?, String?>
    ): ResolvedAudio? {
        val clientJson = JSONObject().apply {
            put("clientName", spec.name)
            put("clientVersion", spec.version)
            put("hl", "en")
            put("gl", "US")
            spec.osName?.let { put("osName", it) }
            spec.osVersion?.let { put("osVersion", it) }
            spec.deviceMake?.let { put("deviceMake", it) }
            spec.deviceModel?.let { put("deviceModel", it) }
            spec.androidSdkVersion?.let { put("androidSdkVersion", it) }
        }
        val contextJson = JSONObject().apply {
            put("client", clientJson)
            if (spec.thirdPartyEmbed) {
                put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/"))
            }
        }
        val bodyJson = JSONObject().apply {
            put("videoId", videoId)
            put("context", contextJson)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        val reqBuilder = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", spec.userAgent)
            .header("X-YouTube-Client-Name", spec.clientId)
            .header("X-YouTube-Client-Version", spec.version)
            .header("Origin", "https://www.youtube.com")
            .header("Content-Type", "application/json")
        if (!visitorData.isNullOrBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }

        return client.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw HttpStatusException(response.code, "HTTP ${response.code}")
            }
            val json = JSONObject(response.body?.string().orEmpty())
            val status = json.optJSONObject("playabilityStatus")?.optString("status")
            if (status != null && status != "OK") {
                val reason = json.optJSONObject("playabilityStatus")?.optString("reason")
                throw IOException(reason?.takeIf { it.isNotBlank() } ?: "Track unavailable ($status)")
            }

            val streamingData = json.optJSONObject("streamingData") ?: return null
            val formats = streamingData.optJSONArray("adaptiveFormats") ?: return null

            var bestUrl: String? = null
            var bestMime = ""
            var bestBitrate = -1
            var bestLength = -1L
            var bestScore = -1

            for (i in 0 until formats.length()) {
                val item = formats.optJSONObject(i) ?: continue
                val mimeRaw = item.optString("mimeType")
                if (!mimeRaw.startsWith("audio/")) continue
                val url = item.optString("url")
                if (url.isBlank() || !YouTubeLinkParser.isSafeHttpsMediaUrl(url)) continue

                val cleanMime = mimeRaw.substringBefore(';').trim()
                val bitrate = item.optInt("averageBitrate", item.optInt("bitrate", 0))
                val typeBonus = when {
                    cleanMime == "audio/mpeg" -> 3_000_000
                    cleanMime == "audio/mp4" -> 2_000_000
                    else -> 1_000_000
                }
                val score = typeBonus + bitrate
                if (score > bestScore) {
                    bestScore = score
                    bestUrl = url
                    bestMime = cleanMime
                    bestBitrate = bitrate
                    bestLength = item.optString("contentLength").toLongOrNull() ?: -1L
                }
            }

            if (bestUrl == null || bestBitrate < 0) return null

            val details = json.optJSONObject("videoDetails")
            val title = details?.optString("title")?.takeIf { it.isNotBlank() }
                ?: oEmbed.first
                ?: "Track"
            val artist = details?.optString("author")?.takeIf { it.isNotBlank() }
                ?: oEmbed.second.orEmpty()
            val durationSec = details?.optString("lengthSeconds")?.toLongOrNull() ?: 0L
            val thumb = oEmbed.third ?: details?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
                ?.let { arr -> if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)?.optString("url") else null }

            // Align media download headers to issuing client; omit X-Goog-Visitor-Id and force identity encoding.
            val downloadHeaders = linkedMapOf(
                "User-Agent" to spec.userAgent,
                "Accept" to "*/*",
                "Accept-Encoding" to "identity",
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/"
            )

            ResolvedAudio(
                videoId = videoId,
                title = title,
                artist = artist,
                durationSec = durationSec,
                streamUrl = bestUrl,
                mimeType = bestMime,
                contentLength = bestLength,
                headers = downloadHeaders,
                clientName = spec.name,
                thumbnailUrl = thumb,
                isServerMp3 = false
            )
        }
    }

    private fun probeStream(url: String, headers: Map<String, String>): Boolean {
        return runCatching {
            val builder = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-1")
            headers.forEach { (k, v) -> builder.header(k, v) }
            client.newCall(builder.build()).execute().use { resp ->
                resp.code == 200 || resp.code == 206
            }
        }.getOrDefault(false)
    }

    private fun fetchOEmbed(videoId: String): Triple<String?, String?, String?> {
        return runCatching {
            val request = Request.Builder()
                .url("https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$videoId&format=json")
                .header("Accept", "application/json")
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return Triple(null, null, null)
                val obj = JSONObject(resp.body?.string().orEmpty())
                Triple(
                    obj.optString("title").takeIf { it.isNotBlank() },
                    obj.optString("author_name").takeIf { it.isNotBlank() },
                    obj.optString("thumbnail_url").takeIf { it.isNotBlank() }
                )
            }
        }.getOrDefault(Triple(null, null, null))
    }

    private fun fetchVisitorData(): String? {
        return runCatching {
            val req = Request.Builder()
                .url("https://www.youtube.com/sw.js_data")
                .header("User-Agent", clients.first().userAgent)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val match = Regex("Cgt[A-Za-z0-9_%-]{20,}").find(raw)
                match?.value
            }
        }.getOrNull()
    }
}
