package com.local.mediaplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class MediaDir(val name: String, val path: String)

data class MediaFile(
    val name: String,
    val path: String,
    val size: Long,
    val video: Boolean,
    val mtime: Long = 0L,
    val localFilePath: String? = null,
)

data class DirListing(
    val title: String,
    val path: String,
    val dirs: List<MediaDir>,
    val files: List<MediaFile>,
)

enum class SortMode(val label: String) {
    NEWEST("Newest"),
    NAME("Name"),
    SIZE("Size"),
}

data class ScannedServer(val url: String, val pin: String?)

data class ServerInfo(val queueEnabled: Boolean, val pinRequired: Boolean, val queueControl: Boolean = false)

data class PcActiveDownload(
    val id: String,
    val url: String,
    val kind: String,
    val percent: Float,
    val speed: Long,
    val subfolder: String,
)

data class PcQueuedItem(
    val index: Int,
    val url: String,
    val kind: String,
    val subfolder: String,
)

data class PcQueueStatus(
    val paused: Boolean,
    val active: List<PcActiveDownload>,
    val queued: List<PcQueuedItem>,
    val failed: List<PcQueuedItem>,
)

class PinError(message: String) : IOException(message)

private val LINK_REGEX = Regex(
    """https?://(?:www\.)?(?:(?:vidsbro\.com|vidrible\.com|tribunvideo\.com)/(?:d|e|f)/[A-Za-z0-9]+|gofile\.io/d/[A-Za-z0-9]+)""",
    RegexOption.IGNORE_CASE,
)

object LanClient {
    fun normalizeServerUrl(raw: String): String? {
        val trimmed = raw.trim().substringBefore('#').trimEnd('/')
        if (trimmed.isEmpty()) return null
        val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
        return try {
            val parsed = URL(withScheme)
            if (parsed.protocol !in setOf("http", "https") || parsed.host.isNullOrBlank()) return null
            val portPart = if (parsed.port != -1) ":${parsed.port}" else ""
            "${parsed.protocol}://${parsed.host}$portPart"
        } catch (_: Exception) {
            null
        }
    }

    fun parseQrServer(raw: String): ScannedServer? {
        val trimmed = raw.trim()
        val norm = normalizeServerUrl(trimmed) ?: return null
        val frag = trimmed.substringAfter('#', "")
        val pin = Regex("""(?:^|&)pin=([0-9]+)""").find(frag)?.groupValues?.getOrNull(1)
        return ScannedServer(norm, pin)
    }

    fun extractSupportedLinks(raw: String): List<String> {
        val matches = LINK_REGEX.findAll(raw).map { it.value }.distinct().toList()
        if (matches.isNotEmpty()) return matches
        return raw.lines()
            .map { it.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
    }

    fun sortMediaFiles(list: List<MediaFile>, mode: SortMode): List<MediaFile> = when (mode) {
        SortMode.NEWEST -> list.sortedWith(compareByDescending<MediaFile> { it.mtime }.thenBy { it.name.lowercase() })
        SortMode.NAME -> list.sortedBy { it.name.lowercase() }
        SortMode.SIZE -> list.sortedWith(compareByDescending<MediaFile> { it.size }.thenBy { it.name.lowercase() })
    }

    fun buildUrl(baseUrl: String, path: String, query: String? = null): String {
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = if (path.startsWith('/')) path else "/$path"
        return if (query.isNullOrBlank()) "$cleanBase$cleanPath" else "$cleanBase$cleanPath?$query"
    }

    fun mediaUri(serverUrl: String, video: MediaFile): String =
        video.localFilePath?.let { Uri.fromFile(File(it)).toString() }
            ?: buildUrl(serverUrl, video.path)

    fun parseListingJson(jsonText: String): DirListing {
        val obj = JSONObject(jsonText)
        val dirsArr = obj.optJSONArray("dirs")
        val dirs = buildList {
            if (dirsArr != null) {
                for (i in 0 until dirsArr.length()) {
                    val d = dirsArr.getJSONObject(i)
                    add(MediaDir(d.getString("name"), d.getString("path")))
                }
            }
        }
        val filesArr = obj.optJSONArray("files")
        val files = buildList {
            if (filesArr != null) {
                for (i in 0 until filesArr.length()) {
                    val f = filesArr.getJSONObject(i)
                    add(
                        MediaFile(
                            name = f.getString("name"),
                            path = f.getString("path"),
                            size = f.optLong("size", 0L),
                            video = f.optBoolean("video", false),
                            mtime = f.optLong("mtime", 0L),
                        ),
                    )
                }
            }
        }
        return DirListing(
            title = obj.optString("title", "Saved Videos"),
            path = obj.optString("path", "/"),
            dirs = dirs,
            files = files,
        )
    }

    fun fetchListing(baseUrl: String, path: String = "/"): DirListing {
        val url = URL(buildUrl(baseUrl, path, "json=1"))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 8000
            requestMethod = "GET"
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Server returned HTTP $code")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return parseListingJson(body)
        } finally {
            conn.disconnect()
        }
    }

    fun fetchServerInfo(baseUrl: String): ServerInfo {
        val url = URL(buildUrl(baseUrl, "/info"))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 2500
            readTimeout = 4000
        }
        return try {
            if (conn.responseCode != 200) ServerInfo(queueEnabled = false, pinRequired = false)
            else {
                val obj = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                ServerInfo(
                    queueEnabled = obj.optBoolean("queue_enabled", false),
                    pinRequired = obj.optBoolean("pin_required", false),
                    queueControl = obj.optBoolean("queue_control", false),
                )
            }
        } catch (_: Exception) {
            ServerInfo(queueEnabled = false, pinRequired = false)
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(baseUrl: String, endpoint: String, payload: JSONObject, pin: String): JSONObject {
        val url = URL(buildUrl(baseUrl, endpoint))
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 4000
            readTimeout = 8000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (pin.isNotBlank()) setRequestProperty("X-Pin", pin.trim())
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
            val errMsg = json.optString("error", "Server returned HTTP $code")
            if (code == 403) throw PinError(errMsg)
            if (code !in 200..299) throw IOException(errMsg)
            return json
        } finally {
            conn.disconnect()
        }
    }

    fun enqueueOnPc(baseUrl: String, links: List<String>, subfolder: String, pin: String): Int {
        val body = JSONObject().apply {
            put("links", JSONArray(links))
            put("subfolder", subfolder.trim())
            if (pin.isNotBlank()) put("pin", pin.trim())
        }
        return postJson(baseUrl, "/queue", body, pin).optInt("added", 0)
    }

    fun deleteOnPc(baseUrl: String, remotePath: String, pin: String) {
        val body = JSONObject().apply {
            put("path", remotePath)
            if (pin.isNotBlank()) put("pin", pin.trim())
        }
        postJson(baseUrl, "/delete", body, pin)
    }

    fun renameOnPc(baseUrl: String, remotePath: String, newPath: String, pin: String) {
        val body = JSONObject().apply {
            put("path", remotePath)
            put("new_path", newPath.trim())
            if (pin.isNotBlank()) put("pin", pin.trim())
        }
        postJson(baseUrl, "/rename", body, pin)
    }

    fun parsePcQueueJson(raw: String): PcQueueStatus {
        val root = JSONObject(raw)
        fun readQueued(arr: JSONArray?): List<PcQueuedItem> {
            val out = mutableListOf<PcQueuedItem>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    out += PcQueuedItem(
                        index = o.optInt("index", i),
                        url = o.optString("url"),
                        kind = o.optString("kind", "single"),
                        subfolder = o.optString("subfolder", ""),
                    )
                }
            }
            return out
        }
        val actArr = root.optJSONArray("active")
        val active = mutableListOf<PcActiveDownload>()
        if (actArr != null) {
            for (i in 0 until actArr.length()) {
                val o = actArr.optJSONObject(i) ?: continue
                active += PcActiveDownload(
                    id = o.optString("id"),
                    url = o.optString("url"),
                    kind = o.optString("kind", "single"),
                    percent = o.optDouble("percent", 0.0).toFloat(),
                    speed = o.optLong("speed", 0L),
                    subfolder = o.optString("subfolder", ""),
                )
            }
        }
        return PcQueueStatus(
            paused = root.optBoolean("paused", false),
            active = active,
            queued = readQueued(root.optJSONArray("queued")),
            failed = readQueued(root.optJSONArray("failed")),
        )
    }

    fun fetchPcQueue(baseUrl: String, pin: String): PcQueueStatus {
        val url = URL(buildUrl(baseUrl, "/queue"))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 3000
            readTimeout = 5000
            if (pin.isNotBlank()) setRequestProperty("X-Pin", pin.trim())
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code == 403) {
                val err = runCatching { JSONObject(text).optString("error", "Invalid PIN") }.getOrDefault("Invalid PIN")
                throw PinError(err)
            }
            if (code !in 200..299) {
                val err = runCatching { JSONObject(text).optString("error", "HTTP $code") }.getOrDefault("HTTP $code")
                throw IOException(err)
            }
            return parsePcQueueJson(text)
        } finally {
            conn.disconnect()
        }
    }

    fun queueActionOnPc(baseUrl: String, action: String, id: String? = null, index: Int? = null, pin: String = "") {
        val body = JSONObject().apply {
            put("action", action)
            if (id != null) put("id", id)
            if (index != null) put("index", index)
            if (pin.isNotBlank()) put("pin", pin.trim())
        }
        postJson(baseUrl, "/queue/action", body, pin)
    }

    fun probeServer(candidateBaseUrl: String): Boolean {
        return try {
            val u = URL(buildUrl(candidateBaseUrl, "/", "json=1"))
            val conn = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = 500
                readTimeout = 700
                requestMethod = "HEAD"
            }
            try {
                conn.responseCode == 200 && conn.getHeaderField("X-Media-Server") == "gofile-downloads"
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            false
        }
    }

    fun discoverLanServers(): List<String> {
        val candidates = linkedSetOf<String>()
        // Include emulator host alias first if probing inside an AVD
        val ports = listOf(8080, 8081, 8082)
        for (p in ports) candidates += "http://10.0.2.2:$p"

        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        val parts = addr.hostAddress?.split('.') ?: continue
                        if (parts.size == 4) {
                            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                            for (host in 1..254) {
                                for (p in ports) candidates += "http://$prefix.$host:$p"
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore interface enumeration failures
        }

        val found = java.util.Collections.synchronizedList(mutableListOf<String>())
        val pool = Executors.newFixedThreadPool(48)
        for (base in candidates) {
            pool.execute {
                val parsed = URL(base)
                try {
                    Socket().use { sock ->
                        sock.connect(InetSocketAddress(parsed.host, parsed.port), 160)
                    }
                    if (probeServer(base)) {
                        found += base
                    }
                } catch (_: Exception) {
                }
            }
        }
        pool.shutdown()
        pool.awaitTermination(8, TimeUnit.SECONDS)
        return found.distinct().sorted()
    }
}

object ThumbLoader {
    private val maxKb = (Runtime.getRuntime().maxMemory() / 1024).toInt().coerceAtMost(24 * 1024)
    private val cache = object : LruCache<String, Bitmap>(maxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val inFlight = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val pool = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun cached(url: String): Bitmap? = cache.get(url)

    fun load(source: String, onLoaded: (Bitmap?) -> Unit) {
        cache.get(source)?.let { onLoaded(it); return }
        if (!inFlight.add(source)) return
        pool.execute {
            var bmp: Bitmap? = null
            try {
                if (source.startsWith("/")) {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(source)
                        val raw = mmr.getFrameAtTime(1_000_000L) ?: mmr.getFrameAtTime(0L)
                        if (raw != null) {
                            val w = 360.coerceAtMost(raw.width)
                            val h = (raw.height.toFloat() / raw.width.coerceAtLeast(1) * w).toInt().coerceAtLeast(1)
                            bmp = Bitmap.createScaledBitmap(raw, w, h, true)
                            if (bmp !== raw) raw.recycle()
                            cache.put(source, bmp)
                        }
                    } finally {
                        runCatching { mmr.release() }
                    }
                } else {
                    val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3000
                        readTimeout = 6000
                    }
                    try {
                        if (conn.responseCode == 200) {
                            bmp = BitmapFactory.decodeStream(conn.inputStream)
                            if (bmp != null) cache.put(source, bmp)
                        }
                    } finally {
                        conn.disconnect()
                    }
                }
            } catch (_: Exception) {
            } finally {
                inFlight.remove(source)
                mainHandler.post { onLoaded(bmp) }
            }
        }
    }
}

object OfflineStore {
    private val dlPool = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun rootDir(context: Context): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "LANMedia").apply { mkdirs() }

    private fun safeName(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "video.mp4" }

    fun localFile(context: Context, name: String): File = File(rootDir(context), safeName(name))

    fun isSaved(context: Context, name: String): Boolean {
        val f = localFile(context, name)
        return f.isFile && f.length() > 0L
    }

    fun count(context: Context): Int =
        rootDir(context).listFiles()?.count { it.isFile && !it.name.endsWith(".tmp") } ?: 0

    fun listListing(context: Context): DirListing {
        val files = rootDir(context).listFiles().orEmpty()
            .filter { it.isFile && !it.name.endsWith(".tmp") && it.length() > 0L }
            .sortedByDescending { it.lastModified() }
            .map { f ->
                MediaFile(
                    name = f.name,
                    path = f.absolutePath,
                    size = f.length(),
                    video = true,
                    mtime = f.lastModified() / 1000L,
                    localFilePath = f.absolutePath,
                )
            }
        return DirListing(title = "Saved Offline", path = "/offline/", dirs = emptyList(), files = files)
    }

    fun deleteLocal(path: String): Boolean = runCatching { File(path).delete() }.getOrDefault(false)

    fun saveVideo(
        context: Context,
        remoteUrl: String,
        fileName: String,
        onProgress: (Int) -> Unit,
        onDone: (Result<File>) -> Unit,
    ) {
        val dest = localFile(context, fileName)
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        dlPool.execute {
            val res = runCatching {
                val conn = (URL(remoteUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 20000
                }
                try {
                    if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong
                    val buf = ByteArray(64 * 1024)
                    var got = 0L
                    var lastPct = -1
                    conn.inputStream.use { inp ->
                        tmp.outputStream().use { out ->
                            while (true) {
                                val n = inp.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                got += n
                                val pct = if (total > 0) ((got * 100) / total).toInt().coerceIn(0, 99) else 0
                                if (pct != lastPct) {
                                    lastPct = pct
                                    mainHandler.post { onProgress(pct) }
                                }
                            }
                        }
                    }
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) throw IOException("Could not save file")
                    dest
                } finally {
                    conn.disconnect()
                }
            }.onFailure { tmp.delete() }
            mainHandler.post { onDone(res) }
        }
    }
}

object WatchProgress {
    private const val PREF = "lan_watch_progress"

    private fun key(video: MediaFile): String = "${video.name}|${video.size}"

    fun get(context: Context, video: MediaFile): Pair<Long, Long>? {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(key(video), null) ?: return null
        val parts = raw.split(':')
        if (parts.size != 2) return null
        val pos = parts[0].toLongOrNull() ?: return null
        val dur = parts[1].toLongOrNull() ?: return null
        return if (pos > 0L && dur > 0L) pos to dur else null
    }

    fun save(context: Context, video: MediaFile, posMs: Long, durMs: Long) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val k = key(video)
        if (durMs <= 15_000L || posMs < 5_000L || posMs >= (durMs * 0.93).toLong()) {
            prefs.edit().remove(k).apply()
        } else {
            prefs.edit().putString(k, "$posMs:$durMs").apply()
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var idx = -1
    while (v >= 1024.0 && idx < units.lastIndex) {
        v /= 1024.0
        idx++
    }
    return if (v < 10) "%.1f %s".format(v, units[idx]) else "%.0f %s".format(v, units[idx])
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
