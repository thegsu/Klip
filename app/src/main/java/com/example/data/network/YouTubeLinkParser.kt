package com.example.data.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object YouTubeLinkParser {

    private val ALLOWED_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "www.youtu.be",
        "youtube-nocookie.com",
        "www.youtube-nocookie.com"
    )

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val URL_IN_TEXT_REGEX = Regex("https?://[^\\s<>\"']+")

    data class ParsedLink(
        val videoId: String,
        val canonicalUrl: String,
        val originalUrl: String
    )

    fun extractFirstUrl(rawText: String): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return ""
        val match = URL_IN_TEXT_REGEX.find(trimmed)
        return match?.value?.trimEnd('.', ',', ')', ']') ?: trimmed
    }

    fun parse(rawInput: String): ParsedLink? {
        val candidate = extractFirstUrl(rawInput)
        if (candidate.isBlank()) return null

        val normalized = if (candidate.startsWith("http://", ignoreCase = true) ||
            candidate.startsWith("https://", ignoreCase = true)
        ) {
            candidate
        } else {
            "https://$candidate"
        }

        val httpUrl = normalized.toHttpUrlOrNull() ?: return null
        val scheme = httpUrl.scheme.lowercase()
        if (scheme != "https" && scheme != "http") return null

        val host = httpUrl.host.lowercase()
        if (host !in ALLOWED_HOSTS) return null

        val videoId = extractVideoId(host, httpUrl.pathSegments, httpUrl.queryParameter("v"))
            ?: return null

        if (!VIDEO_ID_REGEX.matches(videoId)) return null

        return ParsedLink(
            videoId = videoId,
            canonicalUrl = "https://www.youtube.com/watch?v=$videoId",
            originalUrl = httpUrl.toString()
        )
    }

    private fun extractVideoId(
        host: String,
        pathSegments: List<String>,
        watchParam: String?
    ): String? {
        if (!watchParam.isNullOrBlank() && VIDEO_ID_REGEX.matches(watchParam)) {
            return watchParam
        }

        val cleanSegments = pathSegments.filter { it.isNotBlank() }
        if (cleanSegments.isEmpty()) return null

        if (host == "youtu.be" || host == "www.youtu.be") {
            return cleanSegments.firstOrNull()?.takeIf { VIDEO_ID_REGEX.matches(it) }
        }

        val first = cleanSegments[0].lowercase()
        if ((first == "shorts" || first == "embed" || first == "live" || first == "v") &&
            cleanSegments.size >= 2
        ) {
            return cleanSegments[1].takeIf { VIDEO_ID_REGEX.matches(it) }
        }

        return null
    }

    /**
     * Validates an optional user-provided HTTPS converter endpoint URL.
     * Blank string is valid (means use built-in resolver).
     */
    fun validateCustomServerUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (!parsed.scheme.equals("https", ignoreCase = true)) return null
        if (parsed.host.isBlank() || parsed.host.contains(' ')) return null
        return trimmed
    }

    /**
     * Validates any remote media download URL before opening an HTTP stream.
     */
    fun isSafeHttpsMediaUrl(rawUrl: String): Boolean {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
        return parsed.scheme.equals("https", ignoreCase = true) && parsed.host.isNotBlank()
    }

    fun sanitizeFileName(rawTitle: String, fallback: String): String {
        val cleaned = rawTitle
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\.{2,}"), " ")
            .replace(Regex("\\s+"), " ")
            .trim('.', ' ')
            .take(80)
        return cleaned.ifBlank { fallback }
    }
}
