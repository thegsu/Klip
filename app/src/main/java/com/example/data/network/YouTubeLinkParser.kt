package com.example.data.network

import java.net.URI
import java.util.Locale

object YouTubeLinkParser {

    private val ALLOWED_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "www.youtu.be"
    )

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val URL_REGEX = Regex("https?://[^\\s<>\"'()]+")

    fun extractFirstUrl(text: String): String? {
        return URL_REGEX.find(text)?.value?.trimEnd('.', ',', ';', ')', ']')
    }

    fun extractVideoId(input: String): String? {
        val candidate = extractFirstUrl(input.trim()) ?: input.trim()
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null

        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host !in ALLOWED_HOSTS) return null

        val path = uri.path.orEmpty()
        val idCandidate = when {
            host == "youtu.be" || host == "www.youtu.be" -> {
                path.trim('/').substringBefore('/')
            }
            path.startsWith("/shorts/") -> {
                path.removePrefix("/shorts/").substringBefore('/')
            }
            path.startsWith("/embed/") -> {
                path.removePrefix("/embed/").substringBefore('/')
            }
            path.startsWith("/live/") -> {
                path.removePrefix("/live/").substringBefore('/')
            }
            path == "/watch" -> {
                parseQueryParam(uri.rawQuery, "v")
            }
            else -> parseQueryParam(uri.rawQuery, "v")
        }

        return idCandidate?.takeIf { VIDEO_ID_REGEX.matches(it) }
    }

    fun isSafeHttpsMediaUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme?.equals("https", ignoreCase = true) == true &&
            !uri.host.isNullOrBlank()
    }

    fun validateCustomServerUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.host.isNullOrBlank()) return null
        return trimmed
    }

    fun sanitizeFileName(raw: String, maxLength: Int = 80): String {
        val cleaned = raw
            .replace(Regex("\\.{2,}"), " ")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim('.', ' ')
        val bounded = if (cleaned.length > maxLength) cleaned.take(maxLength).trim('.', ' ') else cleaned
        return bounded.ifEmpty { "track" }
    }

    private fun parseQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            if (pair.substring(0, idx) == key) {
                return pair.substring(idx + 1)
            }
        }
        return null
    }
}
