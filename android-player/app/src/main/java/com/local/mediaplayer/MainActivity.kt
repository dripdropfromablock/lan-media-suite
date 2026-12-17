package com.local.mediaplayer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var pendingShareState by mutableStateOf<String?>(null)

    private fun extractShareText(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        return intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.ifEmpty { null }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractShareText(intent)?.let { pendingShareState = it }
    }

    override fun onResume() {
        super.onResume()
        AppUpdater.resumeIfReady(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extractShareText(intent)?.let { pendingShareState = it }
        val prefs = getSharedPreferences("lan_media", Context.MODE_PRIVATE)

        setContent {
            var appPrefs by remember { mutableStateOf(AppPrefs.load(prefs)) }
            fun updateAppPrefs(next: AppPrefs) {
                appPrefs = next
                next.save(prefs)
            }

            LanMediaTheme(look = appPrefs.themeLook, accent = appPrefs.accentColor) {
                val scope = rememberCoroutineScope()
                var serverUrl by remember { mutableStateOf(prefs.getString("last_url", "") ?: "") }
                var recentUrls by remember {
                    val saved = prefs.getString("recent_urls", "") ?: ""
                    mutableStateOf(saved.split('\n').filter { it.isNotBlank() })
                }
                var sortMode by remember {
                    val raw = prefs.getString("sort_mode", SortMode.NEWEST.name) ?: SortMode.NEWEST.name
                    mutableStateOf(SortMode.entries.firstOrNull { it.name == raw } ?: SortMode.NEWEST)
                }

                var connected by remember { mutableStateOf(false) }
                var currentPath by remember { mutableStateOf("/") }
                var listing by remember { mutableStateOf<DirListing?>(null) }
                var loading by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf<String?>(null) }
                var scanning by remember { mutableStateOf(false) }
                var discovered by remember { mutableStateOf<List<String>>(emptyList()) }
                var serverInfo by remember { mutableStateOf(ServerInfo(queueEnabled = true, pinRequired = false)) }

                var offlineMode by remember { mutableStateOf(false) }
                var offlineRevision by remember { mutableIntStateOf(0) }
                val offlineCount = remember(offlineRevision) { OfflineStore.count(this@MainActivity) }
                val offlineListing = remember(offlineRevision, offlineMode) {
                    if (offlineMode) OfflineStore.listListing(this@MainActivity) else null
                }
                var downloadingPaths by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }

                var showQrScanner by remember { mutableStateOf(false) }
                var showSettings by remember { mutableStateOf(false) }
                var dismissedUpdateTag by remember { mutableStateOf<String?>(null) }
                var showSendDialog by remember { mutableStateOf(false) }
                var sendLinksPrefill by remember { mutableStateOf("") }
                var sendingLinks by remember { mutableStateOf(false) }
                var sendError by remember { mutableStateOf<String?>(null) }

                var deleteTarget by remember { mutableStateOf<MediaFile?>(null) }
                var deleting by remember { mutableStateOf(false) }
                var deleteError by remember { mutableStateOf<String?>(null) }

                var activePlaylist by remember { mutableStateOf<List<MediaFile>>(emptyList()) }
                var activeIndex by remember { mutableIntStateOf(0) }
                var playing by remember { mutableStateOf(false) }

                fun savedPinFor(url: String): String = prefs.getString("pin_$url", "") ?: ""
                fun savePinFor(url: String, pin: String) {
                    prefs.edit().putString("pin_$url", pin).apply()
                }

                fun showToast(msg: String) {
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }

                fun saveServer(url: String) {
                    val updated = (listOf(url) + recentUrls).distinct().take(5)
                    recentUrls = updated
                    prefs.edit()
                        .putString("last_url", url)
                        .putString("recent_urls", updated.joinToString("\n"))
                        .apply()
                }

                fun loadFolder(base: String, path: String, onSuccessMarkConnected: Boolean = false) {
                    loading = true
                    error = null
                    scope.launch {
                        try {
                            val res = withContext(Dispatchers.IO) { LanClient.fetchListing(base, path) }
                            listing = res
                            currentPath = res.path
                            if (onSuccessMarkConnected) {
                                serverUrl = base
                                saveServer(base)
                                connected = true
                                offlineMode = false
                            }
                            runCatching {
                                withContext(Dispatchers.IO) { LanClient.fetchServerInfo(base) }
                            }.getOrNull()?.let { serverInfo = it }
                        } catch (exc: Exception) {
                            error = exc.message ?: "Could not reach server."
                            if (onSuccessMarkConnected) connected = false
                        } finally {
                            loading = false
                        }
                    }
                }

                fun connectTo(rawUrl: String) {
                    val parsed = LanClient.parseQrServer(rawUrl)
                    if (parsed == null) {
                        error = "Enter a valid address like http://192.168.1.50:8080"
                        return
                    }
                    parsed.pin?.let { savePinFor(parsed.url, it) }
                    loadFolder(parsed.url, "/", onSuccessMarkConnected = true)
                }

                fun scanWifi() {
                    if (scanning) return
                    scanning = true
                    error = null
                    scope.launch {
                        val found = withContext(Dispatchers.IO) { LanClient.discoverLanServers() }
                        discovered = found
                        scanning = false
                        if (found.size == 1) {
                            connectTo(found.first())
                        } else if (found.isEmpty()) {
                            error = "No Media Downloader found on ports 8080-8082. Check PC firewall or type the address."
                        }
                    }
                }

                fun startDownload(video: MediaFile) {
                    if (video.path in downloadingPaths || OfflineStore.isSaved(this@MainActivity, video.name)) return
                    downloadingPaths = downloadingPaths + (video.path to 0)
                    OfflineStore.saveVideo(
                        context = this@MainActivity,
                        remoteUrl = LanClient.buildUrl(serverUrl, video.path),
                        fileName = video.name,
                        onProgress = { pct ->
                            downloadingPaths = downloadingPaths + (video.path to pct)
                        },
                        onDone = { res ->
                            downloadingPaths = downloadingPaths - video.path
                            offlineRevision++
                            res.onSuccess { showToast("Saved offline: ${video.name}") }
                                .onFailure { showToast("Save failed: ${it.message ?: "error"}") }
                        },
                    )
                }

                val localPerm = "android.permission.ACCESS_LOCAL_NETWORK"
                fun hasLocalNetworkPerm(): Boolean =
                    Build.VERSION.SDK_INT < 37 ||
                        ContextCompat.checkSelfPermission(this@MainActivity, localPerm) == PackageManager.PERMISSION_GRANTED

                fun startInitialLoad() {
                    if (serverUrl.isNotBlank()) {
                        loadFolder(serverUrl, "/", onSuccessMarkConnected = true)
                    } else {
                        scanWifi()
                    }
                }

                val permLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    if (granted) {
                        startInitialLoad()
                    } else {
                        error = "Allow Local Network access so the app can reach your PC over Wi-Fi."
                    }
                }

                val cameraPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    if (granted) {
                        showQrScanner = true
                    } else {
                        error = "Allow Camera access to scan the PC QR code."
                    }
                }

                LaunchedEffect(Unit) {
                    if (hasLocalNetworkPerm()) {
                        startInitialLoad()
                    } else {
                        permLauncher.launch(localPerm)
                    }
                    if (appPrefs.autoCheckUpdates) {
                        AppUpdater.check(BuildConfig.VERSION_NAME, manual = false)
                    }
                }

                val sharedText = pendingShareState
                LaunchedEffect(sharedText, connected) {
                    if (sharedText != null && connected) {
                        showSettings = false
                        sendLinksPrefill = sharedText
                        sendError = null
                        offlineMode = false
                        showSendDialog = true
                        pendingShareState = null
                    }
                }

                BackHandler(
                    enabled = showQrScanner ||
                        showSettings ||
                        deleteTarget != null ||
                        showSendDialog ||
                        playing ||
                        offlineMode ||
                        (connected && currentPath != "/"),
                ) {
                    when {
                        showQrScanner -> showQrScanner = false
                        deleteTarget != null && !deleting -> {
                            deleteTarget = null
                            deleteError = null
                        }
                        showSendDialog && !sendingLinks -> {
                            showSendDialog = false
                            sendError = null
                        }
                        showSettings -> showSettings = false
                        playing -> playing = false
                        offlineMode -> {
                            offlineMode = false
                            if (connected && listing == null && serverUrl.isNotBlank()) {
                                loadFolder(serverUrl, currentPath)
                            }
                        }
                        currentPath != "/" -> {
                            val parts = currentPath.trim('/').split('/').filter { it.isNotEmpty() }
                            val parent = if (parts.size <= 1) "/" else "/" + parts.dropLast(1).joinToString("/") + "/"
                            loadFolder(serverUrl, parent)
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    if (showSettings) {
                        SettingsScreen(
                            prefs = appPrefs,
                            offlineCount = offlineCount,
                            updateState = AppUpdater.state,
                            onUpdatePrefs = { updateAppPrefs(it) },
                            onCheckUpdates = { AppUpdater.check(BuildConfig.VERSION_NAME, manual = true) },
                            onInstallUpdate = { info -> AppUpdater.install(this@MainActivity, info) },
                            onCancelUpdate = { AppUpdater.cancel() },
                            onOpenInstallPermission = { AppUpdater.openInstallPermission(this@MainActivity) },
                            onClose = { showSettings = false },
                        )
                    } else if (playing && activePlaylist.isNotEmpty()) {
                        PlayerScreen(
                            serverUrl = serverUrl,
                            playlist = activePlaylist,
                            initialIndex = activeIndex,
                            offlineMode = offlineMode,
                            downloadingPaths = downloadingPaths,
                            volumeGestureEnabled = appPrefs.volumeGestureEnabled,
                            brightnessGestureEnabled = appPrefs.brightnessGestureEnabled,
                            doubleTapSeekEnabled = appPrefs.doubleTapSeekEnabled,
                            autoPlayNext = appPrefs.autoPlayNext,
                            defaultSpeedIndex = appPrefs.defaultSpeedIndex,
                            preferSoftwareDefault = appPrefs.preferSoftwareDefault,
                            onDownloadVideo = { video -> startDownload(video) },
                            onDeleteVideo = { video ->
                                deleteTarget = video
                                deleteError = null
                            },
                            onClose = { playing = false },
                        )
                    } else if (!connected && !offlineMode) {
                        ConnectScreen(
                            initialUrl = serverUrl,
                            recentUrls = recentUrls,
                            error = error,
                            scanning = scanning,
                            discovered = discovered,
                            offlineCount = offlineCount,
                            onConnect = { raw ->
                                val parsed = LanClient.parseQrServer(raw)
                                if (parsed != null) {
                                    parsed.pin?.let { savePinFor(parsed.url, it) }
                                    serverUrl = parsed.url
                                }
                                if (!hasLocalNetworkPerm()) permLauncher.launch(localPerm) else connectTo(raw)
                            },
                            onScanWifi = {
                                if (!hasLocalNetworkPerm()) permLauncher.launch(localPerm) else scanWifi()
                            },
                            onOpenQrScanner = {
                                val camGranted = ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.CAMERA,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (camGranted) showQrScanner = true else cameraPermLauncher.launch(Manifest.permission.CAMERA)
                            },
                            onOpenOffline = {
                                offlineRevision++
                                offlineMode = true
                            },
                            onOpenSettings = {
                                offlineRevision++
                                showSettings = true
                            },
                        )
                    } else {
                        BrowserScreen(
                            serverUrl = serverUrl,
                            listing = if (offlineMode) offlineListing else listing,
                            loading = if (offlineMode) false else loading,
                            error = if (offlineMode) null else error,
                            gridMode = appPrefs.gridMode,
                            offlineMode = offlineMode,
                            offlineCount = offlineCount,
                            sortMode = sortMode,
                            downloadingPaths = downloadingPaths,
                            onToggleGrid = {
                                updateAppPrefs(appPrefs.copy(gridMode = !appPrefs.gridMode))
                            },
                            onCycleSort = {
                                val entries = SortMode.entries
                                val next = entries[(entries.indexOf(sortMode) + 1) % entries.size]
                                sortMode = next
                                prefs.edit().putString("sort_mode", next.name).apply()
                            },
                            onToggleOffline = {
                                if (offlineMode) {
                                    offlineMode = false
                                    if (connected && listing == null && serverUrl.isNotBlank()) {
                                        loadFolder(serverUrl, currentPath)
                                    }
                                } else {
                                    offlineRevision++
                                    offlineMode = true
                                }
                            },
                            onOpenSendLink = {
                                sendLinksPrefill = ""
                                sendError = null
                                showSendDialog = true
                            },
                            onDownloadVideo = { video -> startDownload(video) },
                            onDeleteVideo = { video ->
                                deleteTarget = video
                                deleteError = null
                            },
                            onRefresh = {
                                if (offlineMode) offlineRevision++ else loadFolder(serverUrl, currentPath)
                            },
                            onNavigatePath = { nextPath ->
                                if (!offlineMode) loadFolder(serverUrl, nextPath)
                            },
                            onSwitchServer = {
                                offlineMode = false
                                connected = false
                                listing = null
                                error = null
                            },
                            onOpenVideo = { video, list ->
                                activePlaylist = list
                                activeIndex = list.indexOfFirst { it.path == video.path }.coerceAtLeast(0)
                                playing = true
                            },
                            onOpenSettings = {
                                offlineRevision++
                                showSettings = true
                            },
                        )
                    }

                    val updState = AppUpdater.state
                    val showGlobalUpdateModal = !showSettings && !playing && (
                        updState is UpdateState.Downloading ||
                            updState is UpdateState.NeedsPermission ||
                            updState is UpdateState.InstallFailed ||
                            (updState is UpdateState.Available && dismissedUpdateTag != updState.info.tag)
                        )
                    if (showGlobalUpdateModal) {
                        AppUpdateDialog(
                            state = updState,
                            onInstall = { info -> AppUpdater.install(this@MainActivity, info) },
                            onDismissAvailable = {
                                if (updState is UpdateState.Available) dismissedUpdateTag = updState.info.tag
                            },
                            onCancel = { AppUpdater.cancel() },
                            onOpenPermission = { AppUpdater.openInstallPermission(this@MainActivity) },
                        )
                    }

                    if (showQrScanner) {
                        QrScannerOverlay(
                            onScanned = { raw ->
                                showQrScanner = false
                                val parsed = LanClient.parseQrServer(raw)
                                if (parsed == null) {
                                    error = "Unrecognized QR code."
                                } else {
                                    parsed.pin?.let { savePinFor(parsed.url, it) }
                                    serverUrl = parsed.url
                                    offlineMode = false
                                    if (!hasLocalNetworkPerm()) permLauncher.launch(localPerm) else connectTo(raw)
                                }
                            },
                            onDismiss = { showQrScanner = false },
                        )
                    }

                    if (showSendDialog) {
                        SendLinksDialog(
                            initialLinks = sendLinksPrefill,
                            initialPin = savedPinFor(serverUrl),
                            pinRequired = serverInfo.pinRequired,
                            sending = sendingLinks,
                            error = sendError,
                            onDismiss = {
                                showSendDialog = false
                                sendError = null
                            },
                            onSend = { linksText, subfolder, pin ->
                                val links = LanClient.extractSupportedLinks(linksText)
                                if (links.isEmpty()) {
                                    sendError = "No valid links found."
                                    return@SendLinksDialog
                                }
                                sendingLinks = true
                                sendError = null
                                scope.launch {
                                    try {
                                        val queued = withContext(Dispatchers.IO) {
                                            LanClient.enqueueOnPc(serverUrl, links, subfolder.trim(), pin)
                                        }
                                        if (pin.isNotBlank()) savePinFor(serverUrl, pin)
                                        showSendDialog = false
                                        sendLinksPrefill = ""
                                        showToast("Queued $queued link(s) on PC")
                                    } catch (exc: PinError) {
                                        serverInfo = serverInfo.copy(pinRequired = true)
                                        if (pin == savedPinFor(serverUrl) && pin.isNotBlank()) savePinFor(serverUrl, "")
                                        sendError = exc.message ?: "Incorrect PC PIN"
                                    } catch (exc: Exception) {
                                        sendError = exc.message ?: "Could not queue links"
                                    } finally {
                                        sendingLinks = false
                                    }
                                }
                            },
                        )
                    }

                    val targetToDelete = deleteTarget
                    if (targetToDelete != null) {
                        DeleteConfirmDialog(
                            video = targetToDelete,
                            offlineMode = offlineMode,
                            initialPin = savedPinFor(serverUrl),
                            pinRequired = serverInfo.pinRequired,
                            deleting = deleting,
                            error = deleteError,
                            onDismiss = {
                                deleteTarget = null
                                deleteError = null
                            },
                            onConfirm = { pin ->
                                deleting = true
                                deleteError = null
                                scope.launch {
                                    try {
                                        if (offlineMode) {
                                            val localPath = targetToDelete.localFilePath
                                                ?: OfflineStore.localFile(this@MainActivity, targetToDelete.name).absolutePath
                                            OfflineStore.deleteLocal(localPath)
                                            offlineRevision++
                                        } else {
                                            withContext(Dispatchers.IO) {
                                                LanClient.deleteOnPc(serverUrl, targetToDelete.path, pin)
                                            }
                                            if (pin.isNotBlank()) savePinFor(serverUrl, pin)
                                            loadFolder(serverUrl, currentPath)
                                        }
                                        if (playing) {
                                            val nextList = activePlaylist.filterNot { it.path == targetToDelete.path }
                                            if (nextList.isEmpty()) {
                                                playing = false
                                                activePlaylist = emptyList()
                                            } else {
                                                activePlaylist = nextList
                                                activeIndex = activeIndex.coerceIn(0, nextList.lastIndex)
                                            }
                                        }
                                        deleteTarget = null
                                        showToast(if (offlineMode) "Removed offline copy" else "Moved to Recycle Bin")
                                    } catch (exc: PinError) {
                                        serverInfo = serverInfo.copy(pinRequired = true)
                                        if (pin == savedPinFor(serverUrl) && pin.isNotBlank()) savePinFor(serverUrl, "")
                                        deleteError = exc.message ?: "Incorrect PC PIN"
                                    } catch (exc: Exception) {
                                        deleteError = exc.message ?: "Delete failed"
                                    } finally {
                                        deleting = false
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
