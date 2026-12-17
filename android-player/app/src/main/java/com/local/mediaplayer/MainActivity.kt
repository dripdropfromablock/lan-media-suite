package com.local.mediaplayer

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var pendingShareState by mutableStateOf<String?>(null)
    private var canEnterPipState by mutableStateOf(false)
    private var inPipModeState by mutableStateOf(false)

    private fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && canEnterPipState) {
            runCatching {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build(),
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPip()
    }

    @Deprecated("Deprecated in ComponentActivity")
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipModeState = isInPictureInPictureMode
    }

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

                var showPcQueue by remember { mutableStateOf(false) }
                var pcQueueStatus by remember { mutableStateOf<PcQueueStatus?>(null) }
                var pcQueueLoading by remember { mutableStateOf(false) }
                var pcQueueError by remember { mutableStateOf<String?>(null) }

                var renameTarget by remember { mutableStateOf<MediaFile?>(null) }
                var renaming by remember { mutableStateOf(false) }
                var renameError by remember { mutableStateOf<String?>(null) }

                var deleteTargets by remember { mutableStateOf<List<MediaFile>>(emptyList()) }
                var deleting by remember { mutableStateOf(false) }
                var deleteError by remember { mutableStateOf<String?>(null) }

                var activePlaylist by remember { mutableStateOf<List<MediaFile>>(emptyList()) }
                var activeIndex by remember { mutableIntStateOf(0) }
                var playing by remember { mutableStateOf(false) }
                var playerLocked by remember { mutableStateOf(false) }
                var watchRevision by remember { mutableIntStateOf(0) }

                canEnterPipState = playing && !playerLocked && !showSettings

                fun savedPinFor(url: String): String = prefs.getString("pin_$url", "") ?: ""
                fun savePinFor(url: String, pin: String) {
                    prefs.edit().putString("pin_$url", pin).apply()
                }

                fun showToast(msg: String) {
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }

                fun refreshPcQueue(pinOverride: String? = null, silent: Boolean = false) {
                    if (!connected || serverUrl.isBlank() || !serverInfo.queueControl) return
                    val usePin = pinOverride ?: savedPinFor(serverUrl)
                    if (!silent) pcQueueLoading = true
                    scope.launch {
                        try {
                            val st = withContext(Dispatchers.IO) { LanClient.fetchPcQueue(serverUrl, usePin) }
                            pcQueueStatus = st
                            if (!silent) {
                                pcQueueError = null
                                if (usePin.isNotBlank()) savePinFor(serverUrl, usePin)
                            }
                        } catch (exc: PinError) {
                            if (!silent) {
                                serverInfo = serverInfo.copy(pinRequired = true)
                                pcQueueError = exc.message ?: "Incorrect PC PIN"
                            }
                        } catch (exc: Exception) {
                            if (!silent) pcQueueError = exc.message ?: "Could not read PC queue"
                        } finally {
                            pcQueueLoading = false
                        }
                    }
                }

                LaunchedEffect(connected, serverInfo.queueControl, showPcQueue) {
                    if (!connected || !serverInfo.queueControl) {
                        pcQueueStatus = null
                        return@LaunchedEffect
                    }
                    refreshPcQueue(silent = !showPcQueue)
                    while (showPcQueue) {
                        delay(1800)
                        refreshPcQueue(silent = true)
                    }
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
                        deleteTargets.isNotEmpty() ||
                        renameTarget != null ||
                        showPcQueue ||
                        showSendDialog ||
                        playing ||
                        offlineMode ||
                        (connected && currentPath != "/"),
                ) {
                    when {
                        showQrScanner -> showQrScanner = false
                        deleteTargets.isNotEmpty() && !deleting -> {
                            deleteTargets = emptyList()
                            deleteError = null
                        }
                        renameTarget != null && !renaming -> {
                            renameTarget = null
                            renameError = null
                        }
                        showPcQueue -> {
                            showPcQueue = false
                            pcQueueError = null
                        }
                        showSendDialog && !sendingLinks -> {
                            showSendDialog = false
                            sendError = null
                        }
                        showSettings -> showSettings = false
                        playing -> if (!playerLocked) {
                            playing = false
                            playerLocked = false
                            watchRevision++
                        } else {
                            showToast("Screen is locked — tap Unlock controls")
                        }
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
                            inPipMode = inPipModeState,
                            onRequestPip = { enterPip() },
                            onLockedChange = { playerLocked = it },
                            onDownloadVideo = { video -> startDownload(video) },
                            onDeleteVideo = { video ->
                                deleteTargets = listOf(video)
                                deleteError = null
                            },
                            onClose = {
                                playing = false
                                playerLocked = false
                                watchRevision++
                            },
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
                            pcQueueCount = (pcQueueStatus?.active?.size ?: 0) + (pcQueueStatus?.queued?.size ?: 0),
                            queueControlEnabled = serverInfo.queueControl,
                            watchRevision = watchRevision,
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
                            onOpenPcQueue = {
                                pcQueueError = null
                                showPcQueue = true
                                refreshPcQueue(silent = false)
                            },
                            onDownloadVideo = { video -> startDownload(video) },
                            onDeleteVideo = { video ->
                                deleteTargets = listOf(video)
                                deleteError = null
                            },
                            onBatchDownload = { list ->
                                list.forEach { startDownload(it) }
                                if (list.isNotEmpty()) showToast("Saving ${list.size} video(s) offline")
                            },
                            onBatchDelete = { list ->
                                deleteTargets = list
                                deleteError = null
                            },
                            onRenameVideo = { video ->
                                renameTarget = video
                                renameError = null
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

                    if (showPcQueue) {
                        PcQueueDialog(
                            queueStatus = pcQueueStatus,
                            loading = pcQueueLoading,
                            error = pcQueueError,
                            initialPin = savedPinFor(serverUrl),
                            pinRequired = serverInfo.pinRequired,
                            onRefresh = { pin -> refreshPcQueue(pinOverride = pin, silent = false) },
                            onAction = { action, id, index, pin ->
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            LanClient.queueActionOnPc(serverUrl, action, id = id, index = index, pin = pin)
                                        }
                                        if (pin.isNotBlank()) savePinFor(serverUrl, pin)
                                        pcQueueError = null
                                        delay(150)
                                        refreshPcQueue(pinOverride = pin, silent = false)
                                    } catch (exc: PinError) {
                                        serverInfo = serverInfo.copy(pinRequired = true)
                                        pcQueueError = exc.message ?: "Incorrect PC PIN"
                                    } catch (exc: Exception) {
                                        pcQueueError = exc.message ?: "Queue command failed"
                                    }
                                }
                            },
                            onOpenSendLink = {
                                showPcQueue = false
                                sendLinksPrefill = ""
                                sendError = null
                                showSendDialog = true
                            },
                            onDismiss = {
                                showPcQueue = false
                                pcQueueError = null
                            },
                        )
                    }

                    val targetToRename = renameTarget
                    if (targetToRename != null) {
                        RenameMoveDialog(
                            video = targetToRename,
                            initialPin = savedPinFor(serverUrl),
                            pinRequired = serverInfo.pinRequired,
                            busy = renaming,
                            error = renameError,
                            onDismiss = {
                                renameTarget = null
                                renameError = null
                            },
                            onConfirm = { newPath, pin ->
                                renaming = true
                                renameError = null
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            LanClient.renameOnPc(serverUrl, targetToRename.path, newPath, pin)
                                        }
                                        if (pin.isNotBlank()) savePinFor(serverUrl, pin)
                                        renameTarget = null
                                        loadFolder(serverUrl, currentPath)
                                        showToast("Updated on PC")
                                    } catch (exc: PinError) {
                                        serverInfo = serverInfo.copy(pinRequired = true)
                                        if (pin == savedPinFor(serverUrl) && pin.isNotBlank()) savePinFor(serverUrl, "")
                                        renameError = exc.message ?: "Incorrect PC PIN"
                                    } catch (exc: Exception) {
                                        renameError = exc.message ?: "Rename failed"
                                    } finally {
                                        renaming = false
                                    }
                                }
                            },
                        )
                    }

                    if (deleteTargets.isNotEmpty()) {
                        val batch = deleteTargets
                        DeleteConfirmDialog(
                            videos = batch,
                            offlineMode = offlineMode,
                            initialPin = savedPinFor(serverUrl),
                            pinRequired = serverInfo.pinRequired,
                            deleting = deleting,
                            error = deleteError,
                            onDismiss = {
                                deleteTargets = emptyList()
                                deleteError = null
                            },
                            onConfirm = { pin ->
                                deleting = true
                                deleteError = null
                                val deletedSet = mutableSetOf<String>()
                                scope.launch {
                                    try {
                                        if (offlineMode) {
                                            batch.forEach { target ->
                                                val localPath = target.localFilePath
                                                    ?: OfflineStore.localFile(this@MainActivity, target.name).absolutePath
                                                OfflineStore.deleteLocal(localPath)
                                                deletedSet += target.path
                                            }
                                            offlineRevision++
                                        } else {
                                            withContext(Dispatchers.IO) {
                                                batch.forEach { target ->
                                                    LanClient.deleteOnPc(serverUrl, target.path, pin)
                                                    deletedSet += target.path
                                                }
                                            }
                                            if (pin.isNotBlank()) savePinFor(serverUrl, pin)
                                            loadFolder(serverUrl, currentPath)
                                        }
                                        if (playing) {
                                            val nextList = activePlaylist.filterNot { it.path in deletedSet }
                                            if (nextList.isEmpty()) {
                                                playing = false
                                                playerLocked = false
                                                activePlaylist = emptyList()
                                            } else {
                                                activePlaylist = nextList
                                                activeIndex = activeIndex.coerceIn(0, nextList.lastIndex)
                                            }
                                        }
                                        deleteTargets = emptyList()
                                        showToast(
                                            if (offlineMode) "Removed ${deletedSet.size} offline copy(ies)"
                                            else "Moved ${deletedSet.size} item(s) to Recycle Bin",
                                        )
                                    } catch (exc: PinError) {
                                        serverInfo = serverInfo.copy(pinRequired = true)
                                        if (pin == savedPinFor(serverUrl) && pin.isNotBlank()) savePinFor(serverUrl, "")
                                        deleteError = exc.message ?: "Incorrect PC PIN"
                                    } catch (exc: Exception) {
                                        deleteError = exc.message ?: "Delete failed"
                                        if (deletedSet.isNotEmpty() && !offlineMode) loadFolder(serverUrl, currentPath)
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
