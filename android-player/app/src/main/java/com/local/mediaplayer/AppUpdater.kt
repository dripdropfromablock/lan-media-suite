package com.local.mediaplayer

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

const val GITHUB_REPO_URL = "https://github.com/dripdropfromablock/lan-media-suite"
const val GITHUB_RELEASES_WEB = "$GITHUB_REPO_URL/releases"
private const val GITHUB_RELEASES_API = "https://api.github.com/repos/dripdropfromablock/lan-media-suite/releases?per_page=10"
private const val MAX_APK_BYTES = 150L * 1024 * 1024

private val TRUSTED_UPDATE_HOSTS = setOf(
    "api.github.com",
    "github.com",
    "release-assets.githubusercontent.com",
    "objects.githubusercontent.com",
    "github-releases.githubusercontent.com",
)

private val SEMVER_REGEX = Regex("""^\s*v?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([A-Za-z0-9.]+))?""")

data class Semver(val major: Int, val minor: Int, val patch: Int, val pre: String?) : Comparable<Semver> {
    override fun compareTo(other: Semver): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (pre == null && other.pre == null) return 0
        if (pre == null) return 1
        if (other.pre == null) return -1
        return pre.lowercase().compareTo(other.pre.lowercase())
    }
}

data class AppUpdateInfo(
    val tag: String,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String?,
    val htmlUrl: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class CheckFailed(val message: String) : UpdateState
    data class Available(val info: AppUpdateInfo) : UpdateState
    data class Downloading(val info: AppUpdateInfo, val percent: Int?) : UpdateState
    data class NeedsPermission(val info: AppUpdateInfo) : UpdateState
    data class Installing(val info: AppUpdateInfo) : UpdateState
    data class InstallFailed(val info: AppUpdateInfo, val message: String) : UpdateState
}

private class UpdateFailure(message: String) : IOException(message)

internal fun parseSemver(raw: String): Semver {
    val m = SEMVER_REGEX.find(raw) ?: return Semver(0, 0, 0, null)
    return Semver(
        major = m.groupValues[1].toIntOrNull() ?: 0,
        minor = m.groupValues[2].toIntOrNull() ?: 0,
        patch = m.groupValues[3].toIntOrNull() ?: 0,
        pre = m.groupValues[4].takeIf { it.isNotEmpty() },
    )
}

internal fun isTrustedUpdateUrl(raw: String): Boolean = runCatching {
    val u = URI(raw.trim())
    u.scheme == "https" && u.userInfo == null && u.port == -1 && (u.host?.lowercase() in TRUSTED_UPDATE_HOSTS)
}.getOrDefault(false)

internal fun parseGithubReleaseUpdate(releasesJson: String, currentVersion: String): AppUpdateInfo? {
    val arr = JSONArray(releasesJson)
    val currentSemver = parseSemver(currentVersion)
    var bestVer = currentSemver
    var best: AppUpdateInfo? = null
    for (i in 0 until arr.length()) {
        val rel = arr.optJSONObject(i) ?: continue
        if (rel.optBoolean("draft", false)) continue
        val tag = rel.optString("tag_name").trim()
        if (tag.isEmpty()) continue
        val ver = parseSemver(tag)
        if (ver <= bestVer) continue

        val assets = rel.optJSONArray("assets") ?: continue
        var chosenName = ""
        var chosenUrl = ""
        var chosenSize = 0L
        var chosenDigest: String? = null
        for (j in 0 until assets.length()) {
            val a = assets.optJSONObject(j) ?: continue
            val name = a.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val url = a.optString("browser_download_url")
            if (!isTrustedUpdateUrl(url)) continue
            val prefer = chosenName.isEmpty() || "lan-media" in name.lowercase()
            if (prefer) {
                chosenName = name
                chosenUrl = url
                chosenSize = a.optLong("size", 0L)
                val rawDigest = a.optString("digest").trim().lowercase()
                chosenDigest = if (rawDigest.startsWith("sha256:")) rawDigest.substringAfter("sha256:") else null
                if ("lan-media" in name.lowercase()) break
            }
        }
        if (chosenUrl.isEmpty()) continue
        bestVer = ver
        best = AppUpdateInfo(
            tag = tag,
            assetName = chosenName,
            downloadUrl = chosenUrl,
            sizeBytes = chosenSize,
            sha256 = chosenDigest,
            htmlUrl = rel.optString("html_url").ifBlank { GITHUB_RELEASES_WEB },
        )
    }
    return best
}

object AppUpdater {
    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var stagedApk: File? = null

    private val busy: Boolean
        get() = state is UpdateState.Checking ||
            state is UpdateState.Downloading ||
            state is UpdateState.NeedsPermission ||
            state is UpdateState.Installing

    fun check(currentVersion: String, manual: Boolean) {
        if (busy) return
        if (manual) state = UpdateState.Checking
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) {
                    val body = readGithubText(GITHUB_RELEASES_API)
                    parseGithubReleaseUpdate(body, currentVersion)
                }
                state = when {
                    found != null -> UpdateState.Available(found)
                    manual -> UpdateState.UpToDate
                    else -> state
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (manual) state = UpdateState.CheckFailed("Could not reach GitHub releases.")
            }
        }
    }

    fun install(context: Context, info: AppUpdateInfo) {
        if (busy) return
        val app = context.applicationContext
        state = UpdateState.Downloading(info, null)
        job = scope.launch {
            val thisJob = currentCoroutineContext()[Job]
            try {
                val apk = withContext(Dispatchers.IO) {
                    val folder = File(app.cacheDir, "updates")
                    folder.deleteRecursively()
                    if (!folder.mkdirs()) throw UpdateFailure("Could not prepare update folder.")
                    val target = File(folder, "update.apk")
                    val sha = downloadApkFile(info.downloadUrl, target) { pct ->
                        if (thisJob?.isActive != false) state = UpdateState.Downloading(info, pct)
                    }
                    if (info.sha256 != null && !sha.equals(info.sha256, ignoreCase = true)) {
                        throw UpdateFailure("Downloaded APK checksum mismatch.")
                    }
                    verifyApkSignature(app, target)
                    target
                }
                stagedApk = apk
                handOverToInstaller(app, info, apk)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: UpdateFailure) {
                stagedApk?.delete()
                state = UpdateState.InstallFailed(info, err.message ?: "Update failed.")
            } catch (_: Exception) {
                stagedApk?.delete()
                state = UpdateState.InstallFailed(info, "Download stopped. Check connection and retry.")
            }
        }
    }

    fun cancel() {
        val info = when (val cur = state) {
            is UpdateState.Downloading -> cur.info
            is UpdateState.NeedsPermission -> cur.info
            is UpdateState.InstallFailed -> cur.info
            else -> return
        }
        job?.cancel()
        stagedApk?.delete()
        stagedApk = null
        state = UpdateState.Available(info)
    }

    fun openInstallPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
            )
        }
    }

    fun resumeIfReady(context: Context) {
        val waiting = state as? UpdateState.NeedsPermission ?: return
        val apk = stagedApk ?: run { state = UpdateState.Available(waiting.info); return }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()) {
            scope.launch { handOverToInstaller(context.applicationContext, waiting.info, apk) }
        }
    }

    private suspend fun handOverToInstaller(context: Context, info: AppUpdateInfo, apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            state = UpdateState.NeedsPermission(info)
            return
        }
        state = UpdateState.Installing(info)
        try {
            withContext(Dispatchers.IO) { commitPackageSession(context, apk) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            state = UpdateState.InstallFailed(info, "Android could not start the package installer.")
        }
    }

    internal fun onInstallerStatus(status: Int, message: String?) {
        val info = (state as? UpdateState.Installing)?.info ?: return
        state = when (status) {
            PackageInstaller.STATUS_SUCCESS -> UpdateState.Idle
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateState.Available(info)
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                UpdateState.InstallFailed(info, "Signature conflict: uninstall older copy first." + (message?.let { " ($it)" } ?: ""))
            else -> UpdateState.InstallFailed(info, "Install failed" + (message?.let { ": $it" } ?: "."))
        }
        if (state !is UpdateState.InstallFailed) {
            stagedApk?.delete()
            stagedApk = null
        }
    }
}

private fun openTrustedHttps(url: String, timeoutMs: Int): HttpsURLConnection {
    var current = URL(url)
    repeat(5) {
        if (!isTrustedUpdateUrl(current.toString())) throw UpdateFailure("Untrusted update host.")
        val conn = current.openConnection() as HttpsURLConnection
        var ok = false
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "LANMedia/${BuildConfig.VERSION_NAME}")
            when (conn.responseCode) {
                301, 302, 303, 307, 308 -> {
                    val loc = conn.getHeaderField("Location") ?: throw UpdateFailure("Missing redirect target.")
                    current = URI(current.toString()).resolve(loc).toURL()
                }
                200 -> { ok = true; return conn }
                else -> throw IOException("HTTP ${conn.responseCode}")
            }
        } finally {
            if (!ok) conn.disconnect()
        }
    }
    throw IOException("Too many redirects")
}

private fun readGithubText(url: String): String {
    val conn = openTrustedHttps(url, 8_000)
    return try {
        val buf = ByteArray(8192)
        val out = ByteArrayOutputStream()
        conn.inputStream.use { inp ->
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                if (out.size() + n > 512 * 1024) throw IOException("Response too large")
                out.write(buf, 0, n)
            }
        }
        out.toString(Charsets.UTF_8.name())
    } finally {
        conn.disconnect()
    }
}

private suspend fun downloadApkFile(url: String, target: File, onPercent: (Int?) -> Unit): String {
    val conn = openTrustedHttps(url, 15_000)
    return try {
        val total = conn.contentLengthLong.takeIf { it > 0L }
        if (total != null && total > MAX_APK_BYTES) throw UpdateFailure("APK exceeds size limit.")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        var lastPct = -1
        withContext(Dispatchers.Main) { onPercent(if (total == null) null else 0) }
        conn.inputStream.use { inp ->
            target.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = inp.read(buf)
                    if (n <= 0) break
                    done += n
                    if (done > MAX_APK_BYTES) throw UpdateFailure("APK exceeds size limit.")
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                    if (total != null) {
                        val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            withContext(Dispatchers.Main) { onPercent(pct) }
                        }
                    }
                }
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } finally {
        conn.disconnect()
    }
}

private fun verifyApkSignature(context: Context, apk: File) {
    val pm = context.packageManager
    val flags = PackageManager.GET_SIGNING_CERTIFICATES
    val info = if (Build.VERSION.SDK_INT >= 33) {
        pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION") pm.getPackageArchiveInfo(apk.path, flags)
    } ?: throw UpdateFailure("Invalid APK archive.")
    if (info.packageName != context.packageName) throw UpdateFailure("Package name mismatch.")
    val sig = info.signingInfo ?: return
    val signers = if (sig.hasMultipleSigners()) sig.apkContentsSigners else sig.signingCertificateHistory
    if (!signers.isNullOrEmpty() && signers.none {
            pm.hasSigningCertificate(context.packageName, it.toByteArray(), PackageManager.CERT_INPUT_RAW_X509)
        }
    ) {
        throw UpdateFailure("Update APK signing key differs from installed app.")
    }
}

private fun commitPackageSession(context: Context, apk: File) {
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(context.packageName)
        setSize(apk.length())
    }
    val sessionId = installer.createSession(params)
    var committed = false
    try {
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { inp ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    inp.copyTo(out)
                    session.fsync(out)
                }
            }
            val mutability = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(
                context,
                sessionId,
                Intent(context, UpdateInstallReceiver::class.java).setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or mutability,
            )
            session.commit(pending.intentSender)
            committed = true
        }
    } finally {
        if (!committed) runCatching { installer.abandonSession(sessionId) }
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            AppUpdater.onInstallerStatus(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
            return
        }
        val confirm = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }
        runCatching {
            context.startActivity(checkNotNull(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            AppUpdater.onInstallerStatus(PackageInstaller.STATUS_FAILURE, "Install prompt failed to open")
        }
    }
}
