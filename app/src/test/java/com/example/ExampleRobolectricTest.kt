package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.FolderPreferences
import com.example.model.DownloadHistoryItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertTrue("Expected non-blank app_name", appName.isNotBlank())
  }

  @Test
  fun `download history round trips json`() {
    val original = listOf(
      DownloadHistoryItem(
        id = "h1",
        title = "Neon Rain",
        artist = "Sona Artist",
        uri = "content://media/external/audio/media/42",
        thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
        bitrateKbps = 320,
        timestampMs = 1_700_000_000_000L
      ),
      DownloadHistoryItem(
        id = "h2",
        title = "Night Drive",
        artist = "",
        uri = "content://media/external/audio/media/43",
        thumbnailUrl = null,
        bitrateKbps = 128,
        timestampMs = 1_700_000_010_000L
      )
    )
    val encoded = FolderPreferences.encodeHistory(original)
    val decoded = FolderPreferences.decodeHistory(encoded)
    assertEquals(original, decoded)
    assertEquals(emptyList<DownloadHistoryItem>(), FolderPreferences.decodeHistory("not json"))
  }
}
