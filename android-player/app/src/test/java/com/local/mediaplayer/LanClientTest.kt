package com.local.mediaplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun appPrefsDisablesVolumeGestureByDefault() {
        val defaults = AppPrefs()
        assertFalse(defaults.volumeGestureEnabled)
        assertTrue(defaults.brightnessGestureEnabled)
        assertTrue(defaults.doubleTapSeekEnabled)
        assertTrue(defaults.autoPlayNext)
        assertEquals(1, defaults.defaultSpeedIndex)
        assertTrue(defaults.autoCheckUpdates)
    }

    @Test
    fun semverAndGithubReleaseParserWorkAccurately() {
        assertTrue(parseSemver("v0.2.0") > parseSemver("0.2.0-alpha"))
        assertTrue(parseSemver("0.2.0-alpha") > parseSemver("v0.1.0-alpha"))
        assertTrue(isTrustedUpdateUrl("https://github.com/dripdropfromablock/lan-media-suite/releases/download/v0.2.0/LAN-Media.apk"))
        assertFalse(isTrustedUpdateUrl("http://github.com/a/b.apk"))
        assertFalse(isTrustedUpdateUrl("https://evil.example.com/a.apk"))

        val json = """
            [
              {
                "tag_name": "v0.3.0-alpha",
                "draft": true,
                "assets": [{"name": "LAN-Media-v0.3.0-alpha.apk", "browser_download_url": "https://github.com/dripdropfromablock/lan-media-suite/releases/download/v0.3.0-alpha/LAN-Media.apk", "size": 1234}]
              },
              {
                "tag_name": "v0.2.5-alpha",
                "draft": false,
                "html_url": "https://github.com/dripdropfromablock/lan-media-suite/releases/tag/v0.2.5-alpha",
                "assets": [
                  {"name": "VidsbroDownloader.exe", "browser_download_url": "https://github.com/dripdropfromablock/lan-media-suite/releases/download/v0.2.5-alpha/VidsbroDownloader.exe", "size": 999},
                  {"name": "LAN-Media-v0.2.5-alpha.apk", "browser_download_url": "https://github.com/dripdropfromablock/lan-media-suite/releases/download/v0.2.5-alpha/LAN-Media-v0.2.5-alpha.apk", "size": 3300000, "digest": "sha256:abcdef0123456789"}
                ]
              },
              {
                "tag_name": "v0.1.0-alpha",
                "draft": false,
                "assets": [{"name": "LAN-Media-v0.1.0-alpha.apk", "browser_download_url": "https://github.com/dripdropfromablock/lan-media-suite/releases/download/v0.1.0-alpha/LAN-Media.apk", "size": 3200000}]
              }
            ]
        """.trimIndent()
        val picked = parseGithubReleaseUpdate(json, "0.2.0-alpha")
        assertEquals("v0.2.5-alpha", picked?.tag)
        assertEquals("LAN-Media-v0.2.5-alpha.apk", picked?.assetName)
        assertEquals("abcdef0123456789", picked?.sha256)
        assertNull(parseGithubReleaseUpdate(json, "0.2.5-alpha"))
    }

    @Test
    fun parsePcQueueJsonDecodesActiveQueuedAndFailed() {
        val raw = """
            {
              "paused": true,
              "active": [
                {"id": "1", "url": "https://vidsbro.com/d/abc123", "kind": "single", "percent": 62.5, "speed": 1048576, "subfolder": "Clips"}
              ],
              "queued": [
                {"index": 0, "url": "https://vidsbro.com/f/fold99", "kind": "folder", "subfolder": ""}
              ],
              "failed": [
                {"index": 0, "url": "https://gofile.io/d/xyz", "kind": "gofile", "subfolder": "Test"}
              ]
            }
        """.trimIndent()
        val parsed = LanClient.parsePcQueueJson(raw)
        assertTrue(parsed.paused)
        assertEquals(1, parsed.active.size)
        assertEquals(62.5f, parsed.active[0].percent)
        assertEquals(1048576L, parsed.active[0].speed)
        assertEquals("Clips", parsed.active[0].subfolder)
        assertEquals(1, parsed.queued.size)
        assertEquals("folder", parsed.queued[0].kind)
        assertEquals(1, parsed.failed.size)
    }
}
