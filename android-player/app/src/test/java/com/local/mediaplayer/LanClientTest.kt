package com.local.mediaplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanClientTest {
    @Test
    fun normalizeServerUrlHandlesHostAndPorts() {
        assertEquals("http://192.168.1.5:8081", LanClient.normalizeServerUrl("192.168.1.5:8081/"))
        assertEquals("http://192.168.1.5:8080", LanClient.normalizeServerUrl("http://192.168.1.5:8080"))
        assertNull(LanClient.normalizeServerUrl("ftp://192.168.1.5"))
        assertNull(LanClient.normalizeServerUrl("   "))
    }

    @Test
    fun buildUrlFormatsPathsAndQueries() {
        assertEquals(
            "http://192.168.1.5:8081/Folder%20A/clip.mp4?thumb=1",
            LanClient.buildUrl("http://192.168.1.5:8081/", "/Folder%20A/clip.mp4", "thumb=1"),
        )
    }

    @Test
    fun parseListingJsonDecodesFoldersAndVideos() {
        val raw = """
            {
              "title": "Saved Videos",
              "path": "/",
              "dirs": [{"name": "Albums", "path": "/Albums/"}],
              "files": [
                {"name": "clip.mp4", "path": "/clip.mp4", "size": 2048, "mtime": 1700000100, "video": true},
                {"name": "notes.txt", "path": "/notes.txt", "size": 12, "video": false}
              ]
            }
        """.trimIndent()
        val res = LanClient.parseListingJson(raw)
        assertEquals("Saved Videos", res.title)
        assertEquals(1, res.dirs.size)
        assertEquals(2, res.files.size)
        assertTrue(res.files[0].video)
        assertEquals(1700000100L, res.files[0].mtime)
        assertEquals(0L, res.files[1].mtime)
        assertEquals("2.0 KB", formatBytes(2048))
        assertEquals("01:05", formatDuration(65_000))
    }

    @Test
    fun parseQrServerExtractsUrlAndOptionalPin() {
        val withPin = LanClient.parseQrServer("http://192.168.1.5:8081/#pin=4821")
        assertEquals("http://192.168.1.5:8081", withPin?.url)
        assertEquals("4821", withPin?.pin)

        val bare = LanClient.parseQrServer("192.168.1.5:8080/")
        assertEquals("http://192.168.1.5:8080", bare?.url)
        assertNull(bare?.pin)

        assertNull(LanClient.parseQrServer("   "))
    }

    @Test
    fun extractSupportedLinksDeduplicatesAndParsesMixedText() {
        val text = """
            Check these out:
            https://vidsbro.com/d/abc123 and https://tribunvideo.com/f/fold99
            https://gofile.io/d/xyz789
            duplicate: https://vidsbro.com/d/abc123
        """.trimIndent()
        val links = LanClient.extractSupportedLinks(text)
        assertEquals(
            listOf(
                "https://vidsbro.com/d/abc123",
                "https://tribunvideo.com/f/fold99",
                "https://gofile.io/d/xyz789",
            ),
            links,
        )
    }

    @Test
    fun sortMediaFilesOrdersNewestNameAndSize() {
        val a = MediaFile(name = "bravo.mp4", path = "/bravo.mp4", size = 500, video = true, mtime = 100)
        val b = MediaFile(name = "alpha.mp4", path = "/alpha.mp4", size = 200, video = true, mtime = 300)
        val c = MediaFile(name = "charlie.mp4", path = "/charlie.mp4", size = 900, video = true, mtime = 200)
        val items = listOf(a, b, c)

        assertEquals(listOf(b, c, a), LanClient.sortMediaFiles(items, SortMode.NEWEST))
        assertEquals(listOf(b, a, c), LanClient.sortMediaFiles(items, SortMode.NAME))
        assertEquals(listOf(c, a, b), LanClient.sortMediaFiles(items, SortMode.SIZE))
    }
}
