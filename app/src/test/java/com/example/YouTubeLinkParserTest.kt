package com.example

import com.example.data.network.YouTubeLinkParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeLinkParserTest {

    @Test
    fun parse_standardWatchUrl_extractsVideoId() {
        val parsed = YouTubeLinkParser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")
        assertNotNull(parsed)
        assertEquals("dQw4w9WgXcQ", parsed?.videoId)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", parsed?.canonicalUrl)
    }

    @Test
    fun parse_shortAndShortsAndMusicUrls_extractsVideoId() {
        assertEquals("dQw4w9WgXcQ", YouTubeLinkParser.parse("https://youtu.be/dQw4w9WgXcQ")?.videoId)
        assertEquals("dQw4w9WgXcQ", YouTubeLinkParser.parse("https://www.youtube.com/shorts/dQw4w9WgXcQ")?.videoId)
        assertEquals("dQw4w9WgXcQ", YouTubeLinkParser.parse("https://music.youtube.com/watch?v=dQw4w9WgXcQ")?.videoId)
    }

    @Test
    fun parse_sharedTextWithLink_extractsVideoId() {
        val parsed = YouTubeLinkParser.parse("Watch this cool track https://youtu.be/dQw4w9WgXcQ.")
        assertNotNull(parsed)
        assertEquals("dQw4w9WgXcQ", parsed?.videoId)
    }

    @Test
    fun parse_rejectsNonYouTubeAndInvalidSchemes() {
        assertNull(YouTubeLinkParser.parse("https://evil.example/watch?v=dQw4w9WgXcQ"))
        assertNull(YouTubeLinkParser.parse("javascript:alert(1)"))
        assertNull(YouTubeLinkParser.parse("not a link"))
        assertNull(YouTubeLinkParser.parse("https://www.youtube.com/watch?v=short"))
    }

    @Test
    fun validateCustomServerUrl_requiresHttpsOrBlank() {
        assertEquals("", YouTubeLinkParser.validateCustomServerUrl("   "))
        assertEquals("https://cobalt.example.com", YouTubeLinkParser.validateCustomServerUrl("https://cobalt.example.com/"))
        assertNull(YouTubeLinkParser.validateCustomServerUrl("http://insecure.example.com"))
        assertNull(YouTubeLinkParser.validateCustomServerUrl("file:///etc/passwd"))
    }

    @Test
    fun isSafeHttpsMediaUrl_blocksHttpAndInvalid() {
        assertTrue(YouTubeLinkParser.isSafeHttpsMediaUrl("https://rr1---sn-test.googlevideo.com/videoplayback"))
        assertFalse(YouTubeLinkParser.isSafeHttpsMediaUrl("http://example.com/video.mp4"))
        assertFalse(YouTubeLinkParser.isSafeHttpsMediaUrl("data:text/html,hi"))
    }

    @Test
    fun sanitizeFileName_removesTraversalAndUnsafeChars() {
        assertEquals("my song title", YouTubeLinkParser.sanitizeFileName("../my:song/title?*", "fallback"))
        assertEquals("fallback", YouTubeLinkParser.sanitizeFileName("///...", "fallback"))
    }
}
