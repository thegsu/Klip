package com.example

import com.example.data.AudioLibraryScanner
import com.example.model.AudioTrack
import com.example.model.SortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SonaPlayerLogicTest {

    @Test
    fun formatDuration_formatsMinutesAndHours() {
        assertEquals("0:00", AudioLibraryScanner.formatDuration(0L))
        assertEquals("0:45", AudioLibraryScanner.formatDuration(45_000L))
        assertEquals("3:07", AudioLibraryScanner.formatDuration(187_000L))
        assertEquals("1:02:05", AudioLibraryScanner.formatDuration(3_725_000L))
    }

    @Test
    fun resolveTrackTitle_prefersTagThenCleansFileName() {
        assertEquals("Midnight City", AudioLibraryScanner.resolveTrackTitle("Midnight City", "file.mp3"))
        assertEquals("cool track", AudioLibraryScanner.resolveTrackTitle("<unknown>", "cool_track.mp3"))
        assertEquals("demo song", AudioLibraryScanner.resolveTrackTitle("", "Music/demo__song.flac"))
    }

    @Test
    fun isAudioFile_acceptsAudioMimeAndExtensions() {
        assertTrue(AudioLibraryScanner.isAudioFile("song.mp3", null))
        assertTrue(AudioLibraryScanner.isAudioFile("voice.m4a", null))
        assertTrue(AudioLibraryScanner.isAudioFile("file.bin", "audio/mpeg"))
        assertFalse(AudioLibraryScanner.isAudioFile("cover.jpg", "image/jpeg"))
        assertFalse(AudioLibraryScanner.isAudioFile("notes.txt", "text/plain"))
    }

    @Test
    fun sortTracks_ordersByRecentTitleAndDuration() {
        val tracks = listOf(
            AudioTrack("1", "u1", "Zeta", "", 120_000L, 100L, 10L),
            AudioTrack("2", "u2", "Alpha", "", 300_000L, 200L, 20L),
            AudioTrack("3", "u3", "Mid", "", 180_000L, 300L, 30L)
        )

        assertEquals(listOf("3", "2", "1"), AudioLibraryScanner.sortTracks(tracks, SortOrder.RECENT).map { it.id })
        assertEquals(listOf("2", "3", "1"), AudioLibraryScanner.sortTracks(tracks, SortOrder.TITLE).map { it.id })
        assertEquals(listOf("2", "3", "1"), AudioLibraryScanner.sortTracks(tracks, SortOrder.DURATION).map { it.id })
    }

    @Test
    fun linkParser_extractsIdsAndSanitizesNames() {
        assertEquals(
            "dQw4w9WgXcQ",
            com.example.data.network.YouTubeLinkParser.extractVideoId("https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=abc")
        )
        assertEquals(
            "dQw4w9WgXcQ",
            com.example.data.network.YouTubeLinkParser.extractVideoId("https://youtu.be/dQw4w9WgXcQ")
        )
        assertEquals(
            null,
            com.example.data.network.YouTubeLinkParser.extractVideoId("https://example.com/watch?v=dQw4w9WgXcQ")
        )
        assertEquals(
            "my song title",
            com.example.data.network.YouTubeLinkParser.sanitizeFileName("../my:song/title?*")
        )
        assertEquals(
            null,
            com.example.data.network.YouTubeLinkParser.validateCustomServerUrl("http://insecure.example")
        )
        assertEquals(
            "https://cobalt.example",
            com.example.data.network.YouTubeLinkParser.validateCustomServerUrl("https://cobalt.example/")
        )
    }

    @Test
    fun urisMatch_normalizesPrimaryAndExternalVolumes() {
        assertTrue(
            AudioLibraryScanner.urisMatch(
                "content://media/external_primary/audio/media/42",
                "content://media/external/audio/media/42"
            )
        )
        assertFalse(
            AudioLibraryScanner.urisMatch(
                "content://media/external_primary/audio/media/42",
                "content://media/external/audio/media/99"
            )
        )
    }
}

