package com.local.mediaplayer

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun ConnectScreen(
    initialUrl: String,
    recentUrls: List<String>,
    error: String?,
    scanning: Boolean,
    discovered: List<String>,
    offlineCount: Int,
    onConnect: (String) -> Unit,
    onScanWifi: () -> Unit,
    onOpenQrScanner: () -> Unit,
    onOpenOffline: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl.ifBlank { "http://192.168." }) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.Bg)
            .statusBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("LAN Media", color = Palette.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            IconButton(onClick = onOpenSettings) {
                Icon(AppIcons.Settings, contentDescription = "Settings", tint = Palette.Muted)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Connect to Media Downloader on your PC over Wi-Fi. No internet required.",
            color = Palette.Muted,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(20.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Palette.Surface)
                .border(1.dp, Palette.Border, RoundedCornerShape(16.dp))
                .padding(16.dp),
        ) {
            Text("Server address", color = Palette.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Palette.Card)
                    .border(1.dp, Palette.Border, RoundedCornerShape(10.dp))
                    .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Palette.Text, fontSize = 15.sp),
                    cursorBrush = SolidColor(Palette.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onConnect(urlInput) }),
                    modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                )
                IconButton(onClick = onOpenQrScanner) {
                    Icon(AppIcons.Qr, contentDescription = "Scan QR", tint = Palette.Accent, modifier = Modifier.size(20.dp))
                }
            }

            if (!error.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(error, color = Palette.Err, fontSize = 12.sp, lineHeight = 17.sp)
            }

            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { onConnect(urlInput) },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.AccentDark),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    Text("Connect", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                OutlinedButton(
                    onClick = onScanWifi,
                    enabled = !scanning,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    if (scanning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.Accent)
                        Spacer(Modifier.width(8.dp))
                        Text("Scanning", color = Palette.Text, fontSize = 13.sp)
                    } else {
                        Icon(AppIcons.Wifi, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Find PC", color = Palette.Text, fontSize = 13.sp)
                    }
                }
            }
        }

        if (offlineCount > 0) {
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Palette.Surface)
                    .border(1.dp, Palette.Border, RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenOffline)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Offline, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    "Saved Offline ($offlineCount)",
                    color = Palette.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text("Watch now", color = Palette.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        val suggestions = (discovered + recentUrls).distinct()
        if (suggestions.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            Text(
                if (discovered.isNotEmpty()) "Found on Wi-Fi" else "Recent servers",
                color = Palette.Muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            suggestions.take(4).forEach { server ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.Surface)
                        .border(1.dp, Palette.Border, RoundedCornerShape(10.dp))
                        .clickable { onConnect(server) }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Palette.Ok))
                    Spacer(Modifier.width(10.dp))
                    Text(server, color = Palette.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text("Open", color = Palette.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserScreen(
    serverUrl: String,
    listing: DirListing?,
    loading: Boolean,
    error: String?,
    gridMode: Boolean,
    offlineMode: Boolean,
    offlineCount: Int,
    sortMode: SortMode,
    downloadingPaths: Map<String, Int>,
    pcQueueCount: Int,
    queueControlEnabled: Boolean,
    watchRevision: Int,
    onToggleGrid: () -> Unit,
    onCycleSort: () -> Unit,
    onToggleOffline: () -> Unit,
    onOpenSendLink: () -> Unit,
    onOpenPcQueue: () -> Unit,
    onDownloadVideo: (MediaFile) -> Unit,
    onDeleteVideo: (MediaFile) -> Unit,
    onBatchDownload: (List<MediaFile>) -> Unit,
    onBatchDelete: (List<MediaFile>) -> Unit,
    onRenameVideo: (MediaFile) -> Unit,
    onRefresh: () -> Unit,
    onNavigatePath: (String) -> Unit,
    onSwitchServer: () -> Unit,
    onOpenVideo: (MediaFile, List<MediaFile>) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectionMode by remember(listing?.path, offlineMode) { mutableStateOf(false) }
    var selectedPaths by remember(listing?.path, offlineMode) { mutableStateOf<Set<String>>(emptySet()) }
    var previewVideo by remember { mutableStateOf<MediaFile?>(null) }
    var previewScrub by remember { mutableStateOf<Float?>(null) }
    var previewAtTop by remember { mutableStateOf(true) }

    val cfg = LocalConfiguration.current
    val columns = when {
        !gridMode -> 1
        cfg.screenWidthDp >= 600 -> 3
        else -> 2
    }

    val filteredDirs = remember(listing, searchQuery) {
        val q = searchQuery.trim()
        listing?.dirs.orEmpty().filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
    }
    val videos = remember(listing, searchQuery, sortMode) {
        val q = searchQuery.trim()
        val matched = listing?.files.orEmpty().filter { it.video && (q.isEmpty() || it.name.contains(q, ignoreCase = true)) }
        LanClient.sortMediaFiles(matched, sortMode)
    }
    val otherFiles = remember(listing, searchQuery) {
        val q = searchQuery.trim()
        listing?.files.orEmpty().filter { !it.video && (q.isEmpty() || it.name.contains(q, ignoreCase = true)) }
    }
    val continueItems = remember(videos, watchRevision) {
        videos.mapNotNull { v ->
            WatchProgress.get(context, v)?.let { (pos, dur) -> Triple(v, pos, dur) }
        }
    }
    val unsavedInFolder = remember(videos, offlineMode, downloadingPaths) {
        if (offlineMode) emptyList()
        else videos.filter { it.path !in downloadingPaths && !OfflineStore.isSaved(context, it.name) }
    }
    val selectedVideos = remember(videos, selectedPaths) {
        videos.filter { it.path in selectedPaths }
    }

    Box(modifier = Modifier.fillMaxSize().background(Palette.Bg).statusBarsPadding()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Palette.Surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!offlineMode && (listing?.path ?: "/") != "/") {
                    IconButton(onClick = {
                        val parts = listing!!.path.trim('/').split('/').filter { it.isNotEmpty() }
                        val parent = if (parts.size <= 1) "/" else "/" + parts.dropLast(1).joinToString("/") + "/"
                        onNavigatePath(parent)
                    }) {
                        Icon(AppIcons.Back, contentDescription = "Back", tint = Palette.Text)
                    }
                }
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = listing?.title ?: if (offlineMode) "Saved Offline" else "Saved Videos",
                        color = Palette.Text,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onSwitchServer)
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (offlineMode) Palette.Accent else Palette.Ok),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (offlineMode) "Offline storage · Tap to switch" else serverUrl.removePrefix("http://"),
                            color = Palette.Muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }
                if (!offlineMode && serverUrl.isNotBlank()) {
                    IconButton(onClick = onOpenSendLink, modifier = Modifier.size(40.dp)) {
                        Icon(AppIcons.Send, contentDescription = "Send link to PC", tint = Palette.Accent)
                    }
                }
                IconButton(
                    onClick = {
                        showSearch = !showSearch
                        if (!showSearch) searchQuery = ""
                    },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(if (showSearch) AppIcons.Close else AppIcons.Search, contentDescription = "Search", tint = Palette.Text)
                }
                IconButton(onClick = onToggleGrid, modifier = Modifier.size(40.dp)) {
                    Icon(if (gridMode) AppIcons.ListView else AppIcons.Grid, contentDescription = "View", tint = Palette.Text)
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(40.dp)) {
                    Icon(AppIcons.Refresh, contentDescription = "Refresh", tint = Palette.Text)
                }
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(40.dp)) {
                    Icon(AppIcons.Settings, contentDescription = "Settings", tint = Palette.Muted)
                }
            }

            // Sort + Offline + Queue + Select compact scrollable bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Palette.Surface)
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Palette.Card)
                        .border(1.dp, Palette.Border, RoundedCornerShape(8.dp))
                        .clickable(onClick = onCycleSort)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AppIcons.Sort, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sort: ${sortMode.label}", color = Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                if (serverUrl.isNotBlank() || offlineCount > 0) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (offlineMode) Palette.Accent.copy(alpha = 0.16f) else Palette.Card)
                            .border(1.dp, if (offlineMode) Palette.Accent else Palette.Border, RoundedCornerShape(8.dp))
                            .clickable(onClick = onToggleOffline)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            AppIcons.Offline,
                            contentDescription = null,
                            tint = if (offlineMode) Palette.Accent else Palette.Muted,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (offlineMode) "Back to PC" else "Offline ($offlineCount)",
                            color = if (offlineMode) Palette.Accent else Palette.Text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                if (!offlineMode && queueControlEnabled) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (pcQueueCount > 0) Palette.Accent.copy(alpha = 0.16f) else Palette.Card)
                            .border(1.dp, if (pcQueueCount > 0) Palette.Accent else Palette.Border, RoundedCornerShape(8.dp))
                            .clickable(onClick = onOpenPcQueue)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            AppIcons.QueueList,
                            contentDescription = null,
                            tint = if (pcQueueCount > 0) Palette.Accent else Palette.Muted,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (pcQueueCount > 0) "PC Queue ($pcQueueCount)" else "PC Queue",
                            color = if (pcQueueCount > 0) Palette.Accent else Palette.Text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                if (videos.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selectionMode) Palette.Accent.copy(alpha = 0.16f) else Palette.Card)
                            .border(1.dp, if (selectionMode) Palette.Accent else Palette.Border, RoundedCornerShape(8.dp))
                            .clickable {
                                selectionMode = !selectionMode
                                if (!selectionMode) selectedPaths = emptySet()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            AppIcons.SelectBox,
                            contentDescription = null,
                            tint = if (selectionMode) Palette.Accent else Palette.Muted,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (selectionMode) "Selecting" else "Select",
                            color = if (selectionMode) Palette.Accent else Palette.Text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                if (unsavedInFolder.isNotEmpty() && !selectionMode) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Palette.Card)
                            .border(1.dp, Palette.Border, RoundedCornerShape(8.dp))
                            .clickable { onBatchDownload(unsavedInFolder) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(AppIcons.Download, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save all (${unsavedInFolder.size})", color = Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            if (showSearch) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Palette.Surface)
                        .padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Palette.Card)
                            .border(1.dp, Palette.Border, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        if (searchQuery.isEmpty()) {
                            Text("Filter videos in this folder...", color = Palette.Muted, fontSize = 14.sp)
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Palette.Text, fontSize = 14.sp),
                            cursorBrush = SolidColor(Palette.Accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // Breadcrumbs
            val currentPath = if (offlineMode) "/" else (listing?.path ?: "/")
            val segs = currentPath.trim('/').split('/').filter { it.isNotEmpty() }
            if (segs.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Home",
                        color = Palette.Accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable { onNavigatePath("/") }.padding(4.dp),
                    )
                    var acc = ""
                    segs.forEachIndexed { idx, seg ->
                        acc += "/$seg"
                        val target = "$acc/"
                        val decoded = java.net.URLDecoder.decode(seg, "UTF-8")
                        Text(" / ", color = Palette.Muted, fontSize = 13.sp)
                        val isLast = idx == segs.lastIndex
                        Text(
                            decoded,
                            color = if (isLast) Palette.Text else Palette.Accent,
                            fontSize = 13.sp,
                            fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium,
                            modifier = Modifier.clickable(enabled = !isLast) { onNavigatePath(target) }.padding(4.dp),
                        )
                    }
                }
            }

            if (loading && listing == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Palette.Accent)
                }
            } else if (!error.isNullOrBlank() && listing == null) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(error, color = Palette.Err, fontSize = 14.sp)
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = onRefresh,
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.AccentDark),
                    ) {
                        Text("Retry", fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = 12.dp,
                        bottom = if (selectionMode) 88.dp else 12.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (!selectionMode && searchQuery.isBlank() && continueItems.isNotEmpty()) {
                        item(span = { GridItemSpan(columns) }) {
                            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                                Text(
                                    "Continue Watching",
                                    color = Palette.Text,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    continueItems.forEach { (video, pos, dur) ->
                                        ContinueCard(
                                            serverUrl = serverUrl,
                                            video = video,
                                            frac = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                                            leftLabel = "${formatDuration((dur - pos).coerceAtLeast(0L))} left",
                                            onTap = { onOpenVideo(video, videos) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (filteredDirs.isNotEmpty()) {
                        item(span = { GridItemSpan(columns) }) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                            ) {
                                filteredDirs.forEach { dir ->
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Palette.Surface)
                                            .border(1.dp, Palette.Border, RoundedCornerShape(12.dp))
                                            .clickable {
                                                searchQuery = ""
                                                onNavigatePath(dir.path)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(AppIcons.Folder, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            dir.name,
                                            color = Palette.Text,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (videos.isNotEmpty()) {
                        item(span = { GridItemSpan(columns) }) {
                            Text(
                                "Hold any video to preview · Tap to play",
                                color = Palette.Muted,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
                            )
                        }
                    }

                    items(videos, key = { it.path }) { video ->
                        val watch = remember(video.path, video.size, watchRevision) { WatchProgress.get(context, video) }
                        val savedLocal = remember(video.name, offlineMode, downloadingPaths) {
                            offlineMode || video.localFilePath != null || OfflineStore.isSaved(context, video.name)
                        }
                        val isSelected = video.path in selectedPaths
                        VideoCard(
                            serverUrl = serverUrl,
                            video = video,
                            gridMode = gridMode,
                            offlineMode = offlineMode,
                            savedLocal = savedLocal,
                            downloadPct = downloadingPaths[video.path],
                            watchFrac = watch?.let { (p, d) -> (p.toFloat() / d.toFloat()).coerceIn(0f, 1f) },
                            selectionMode = selectionMode,
                            selected = isSelected,
                            onTap = {
                                if (selectionMode) {
                                    selectedPaths = if (isSelected) selectedPaths - video.path else selectedPaths + video.path
                                } else {
                                    onOpenVideo(video, videos)
                                }
                            },
                            onDownload = { onDownloadVideo(video) },
                            onDelete = { onDeleteVideo(video) },
                            onPreviewStart = { top ->
                                previewAtTop = top
                                previewScrub = null
                                previewVideo = video
                            },
                            onPreviewScrub = { frac -> previewScrub = frac },
                            onPreviewEnd = {
                                previewVideo = null
                                previewScrub = null
                            },
                        )
                    }

                    items(otherFiles, key = { it.path }) { f ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Palette.Surface)
                                .border(1.dp, Palette.Border, RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(AppIcons.File, contentDescription = null, tint = Palette.Muted, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(f.name, color = Palette.Text, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(8.dp))
                            Text(formatBytes(f.size), color = Palette.Muted, fontSize = 11.sp)
                        }
                    }

                    if (filteredDirs.isEmpty() && videos.isEmpty() && otherFiles.isEmpty()) {
                        item(span = { GridItemSpan(columns) }) {
                            Box(modifier = Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                                Text("No videos here yet.", color = Palette.Muted, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
        }

        previewVideo?.let { active ->
            FloatingVideoPreview(
                video = active,
                mediaUrl = LanClient.mediaUri(serverUrl, active),
                scrubFraction = previewScrub,
                showAtTop = previewAtTop,
            )
        }

        if (selectionMode) {
            val allSelected = selectedPaths.size == videos.size && videos.isNotEmpty()
            val unsavedSelected = selectedVideos.filter {
                !offlineMode && it.path !in downloadingPaths && !OfflineStore.isSaved(context, it.name)
            }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Palette.Surface)
                    .border(1.dp, Palette.Border, RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${selectedVideos.size}",
                    color = Palette.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                TextButton(onClick = {
                    selectedPaths = if (allSelected) emptySet() else videos.map { it.path }.toSet()
                }) {
                    Text(if (allSelected) "None" else "All", color = Palette.Accent, fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
                if (unsavedSelected.isNotEmpty()) {
                    IconButton(onClick = {
                        onBatchDownload(unsavedSelected)
                        selectionMode = false
                        selectedPaths = emptySet()
                    }) {
                        Icon(AppIcons.Download, contentDescription = "Save offline", tint = Palette.Accent, modifier = Modifier.size(20.dp))
                    }
                }
                if (!offlineMode && selectedVideos.size == 1) {
                    IconButton(onClick = {
                        val one = selectedVideos.first()
                        selectionMode = false
                        selectedPaths = emptySet()
                        onRenameVideo(one)
                    }) {
                        Icon(AppIcons.Edit, contentDescription = "Rename", tint = Palette.Text, modifier = Modifier.size(19.dp))
                    }
                }
                if (selectedVideos.isNotEmpty()) {
                    IconButton(onClick = {
                        val batch = selectedVideos
                        selectionMode = false
                        selectedPaths = emptySet()
                        onBatchDelete(batch)
                    }) {
                        Icon(AppIcons.Trash, contentDescription = "Delete selected", tint = Palette.Err, modifier = Modifier.size(20.dp))
                    }
                }
                TextButton(onClick = {
                    selectionMode = false
                    selectedPaths = emptySet()
                }) {
                    Text("Done", color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ContinueCard(
    serverUrl: String,
    video: MediaFile,
    frac: Float,
    leftLabel: String,
    onTap: () -> Unit,
) {
    val thumbUrl = remember(serverUrl, video.path, video.localFilePath) {
        video.localFilePath ?: LanClient.buildUrl(serverUrl, video.path, "thumb=1")
    }
    var bmp by remember(thumbUrl) { mutableStateOf<Bitmap?>(ThumbLoader.cached(thumbUrl)) }
    LaunchedEffect(thumbUrl) {
        if (bmp == null) ThumbLoader.load(thumbUrl) { bmp = it }
    }
    Column(
        modifier = Modifier
            .width(164.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Palette.Surface)
            .border(1.dp, Palette.Border, RoundedCornerShape(10.dp))
            .clickable(onClick = onTap),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .background(Palette.Card),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp!!.asImageBitmap(),
                    contentDescription = video.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(AppIcons.Play, contentDescription = null, tint = Palette.Muted, modifier = Modifier.size(24.dp))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Palette.Bg.copy(alpha = 0.65f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(frac)
                        .height(3.dp)
                        .background(Palette.Accent),
                )
            }
        }
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(video.name, color = Palette.Text, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            Text(leftLabel, color = Palette.Accent, fontSize = 10.sp)
        }
    }
}

@Composable
private fun VideoCard(
    serverUrl: String,
    video: MediaFile,
    gridMode: Boolean,
    offlineMode: Boolean,
    savedLocal: Boolean,
    downloadPct: Int?,
    watchFrac: Float?,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onTap: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onPreviewStart: (showAtTop: Boolean) -> Unit,
    onPreviewScrub: (Float) -> Unit,
    onPreviewEnd: () -> Unit,
) {
    val thumbUrl = remember(serverUrl, video.path, video.localFilePath) {
        video.localFilePath ?: LanClient.buildUrl(serverUrl, video.path, "thumb=1")
    }
    var bmp by remember(thumbUrl) { mutableStateOf<Bitmap?>(ThumbLoader.cached(thumbUrl)) }
    LaunchedEffect(thumbUrl) {
        if (bmp == null) {
            ThumbLoader.load(thumbUrl) { loaded -> bmp = loaded }
        }
    }

    val haptic = LocalHapticFeedback.current
    val screenHeightPx = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    var cardTopY by remember { mutableStateOf(0f) }

    val gestureMod = if (selectionMode) {
        Modifier.clickable(onClick = onTap)
    } else {
        Modifier
            .onGloballyPositioned { coords -> cardTopY = coords.positionInRoot().y }
            .pointerInput(video.path, selectionMode) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startPos = down.position
                    var quickTapped = false
                    var cancelledByScroll = false

                    // Wait up to 180ms: release => tap, large move => grid scroll, hold => live preview.
                    val held = withTimeoutOrNull(180L) {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                            if (change.changedToUpIgnoreConsumed()) {
                                quickTapped = true
                                break
                            }
                            if ((change.position - startPos).getDistance() > viewConfiguration.touchSlop) {
                                cancelledByScroll = true
                                break
                            }
                        }
                    } == null

                    if (quickTapped) {
                        onTap()
                        return@awaitEachGesture
                    }
                    if (cancelledByScroll || !held) {
                        return@awaitEachGesture
                    }

                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val showAtTop = (cardTopY + startPos.y) > screenHeightPx * 0.45f
                    onPreviewStart(showAtTop)
                    var hasScrubbed = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            val dx = change.position.x - startPos.x
                            if (hasScrubbed || kotlin.math.abs(dx) > viewConfiguration.touchSlop) {
                                hasScrubbed = true
                                val frac = (0.15f + dx / 420f).coerceIn(0f, 1f)
                                onPreviewScrub(frac)
                            }
                        }
                    } finally {
                        onPreviewEnd()
                    }
                }
            }
    }

    val cardBorder = if (selected) Palette.Accent else Palette.Border
    val borderWidth = if (selected) 2.dp else 1.dp

    if (gridMode) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.Surface)
                .border(borderWidth, cardBorder, RoundedCornerShape(12.dp))
                .then(gestureMod),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .background(Palette.Card),
                contentAlignment = Alignment.Center,
            ) {
                if (bmp != null) {
                    Image(
                        bitmap = bmp!!.asImageBitmap(),
                        contentDescription = video.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(AppIcons.Play, contentDescription = null, tint = Palette.Muted, modifier = Modifier.size(30.dp))
                }
                if (selectionMode) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(if (selected) Palette.Accent else Palette.Bg.copy(alpha = 0.72f))
                            .border(1.5.dp, if (selected) Palette.Accent else Palette.Text, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            Icon(AppIcons.Check, contentDescription = "Selected", tint = Palette.AccentDark, modifier = Modifier.size(13.dp))
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Palette.Bg.copy(alpha = 0.82f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(formatBytes(video.size), color = Palette.Text, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                }
                if (downloadPct != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Palette.Accent)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text("$downloadPct%", color = Palette.AccentDark, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (!offlineMode && savedLocal) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Palette.Bg.copy(alpha = 0.82f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text("Offline", color = Palette.Ok, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (watchFrac != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Palette.Bg.copy(alpha = 0.6f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(watchFrac)
                                .height(3.dp)
                                .background(Palette.Accent),
                        )
                    }
                }
            }
            Text(
                text = video.name,
                color = Palette.Text,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.Surface)
                .border(borderWidth, cardBorder, RoundedCornerShape(12.dp))
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).then(gestureMod),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(96.dp)
                        .aspectRatio(16f / 10f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Palette.Card),
                    contentAlignment = Alignment.Center,
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp!!.asImageBitmap(),
                            contentDescription = video.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(AppIcons.Play, contentDescription = null, tint = Palette.Muted, modifier = Modifier.size(22.dp))
                    }
                    if (watchFrac != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(Palette.Bg.copy(alpha = 0.6f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(watchFrac)
                                    .height(3.dp)
                                    .background(Palette.Accent),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = video.name,
                        color = Palette.Text,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(formatBytes(video.size), color = Palette.Muted, fontSize = 11.sp)
                }
            }
            if (!offlineMode) {
                if (downloadPct != null) {
                    Text("$downloadPct%", color = Palette.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
                } else {
                    IconButton(onClick = onDownload, enabled = !savedLocal) {
                        Icon(
                            AppIcons.Download,
                            contentDescription = "Save offline",
                            tint = if (savedLocal) Palette.Ok else Palette.Accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            IconButton(onClick = onDelete) {
                Icon(AppIcons.Trash, contentDescription = "Delete", tint = Palette.Muted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun DialogField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = 1,
    keyboardType: KeyboardType = KeyboardType.Text,
    errorHighlight: Boolean = false,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Palette.Card)
            .border(1.dp, if (errorHighlight) Palette.Err else Palette.Border, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (value.isEmpty()) {
            Text(placeholder, color = Palette.Muted, fontSize = 13.sp)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            textStyle = TextStyle(color = Palette.Text, fontSize = 13.sp),
            cursorBrush = SolidColor(Palette.Accent),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun SendLinksDialog(
    initialLinks: String,
    initialPin: String,
    pinRequired: Boolean,
    sending: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSend: (linksText: String, subfolder: String, pin: String) -> Unit,
) {
    val context = LocalContext.current
    var linksText by remember(initialLinks) { mutableStateOf(initialLinks) }
    var subfolder by remember { mutableStateOf("") }
    var pinText by remember(initialPin) { mutableStateOf(initialPin) }
    val linkCount = remember(linksText) { LanClient.extractSupportedLinks(linksText).size }

    AlertDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        containerColor = Palette.Surface,
        titleContentColor = Palette.Text,
        textContentColor = Palette.Text,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Send Links to PC", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                        if (clip.isNotEmpty()) {
                            linksText = if (linksText.isBlank()) clip else "$linksText\n$clip"
                        }
                    },
                    enabled = !sending,
                ) {
                    Text("Paste", color = Palette.Accent, fontSize = 12.sp)
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DialogField(
                    value = linksText,
                    onValueChange = { linksText = it },
                    placeholder = "Paste vidsbro / gofile links (one per line)",
                    singleLine = false,
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DialogField(
                        value = subfolder,
                        onValueChange = { subfolder = it },
                        placeholder = "Subfolder (optional)",
                        modifier = Modifier.weight(1f),
                    )
                    if (pinRequired || initialPin.isNotBlank() || error != null) {
                        DialogField(
                            value = pinText,
                            onValueChange = { pinText = it.filter(Char::isDigit).take(6) },
                            placeholder = "PIN",
                            keyboardType = KeyboardType.Number,
                            errorHighlight = error != null && pinText.isBlank(),
                            modifier = Modifier.width(86.dp),
                        )
                    }
                }
                if (error != null) {
                    Text(error, color = Palette.Err, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSend(linksText, subfolder, pinText.trim()) },
                enabled = !sending && linkCount > 0,
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.AccentDark),
            ) {
                if (sending) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.AccentDark)
                } else {
                    Text(if (linkCount > 1) "Queue ($linkCount)" else "Queue", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !sending) {
                Text("Cancel", color = Palette.Muted)
            }
        },
    )
}

@Composable
fun DeleteConfirmDialog(
    videos: List<MediaFile>,
    offlineMode: Boolean,
    initialPin: String,
    pinRequired: Boolean,
    deleting: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (pin: String) -> Unit,
) {
    var pinText by remember(initialPin) { mutableStateOf(initialPin) }
    val count = videos.size
    val singleName = videos.firstOrNull()?.name.orEmpty()

    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        containerColor = Palette.Surface,
        titleContentColor = Palette.Text,
        textContentColor = Palette.Text,
        title = {
            Text(
                when {
                    offlineMode && count > 1 -> "Remove $count Offline Copies"
                    offlineMode -> "Remove Offline Copy"
                    count > 1 -> "Delete $count Files on PC"
                    else -> "Delete on PC"
                },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    when {
                        offlineMode && count > 1 -> "Remove $count selected videos from this phone?"
                        offlineMode -> "Remove \"$singleName\" from this phone?"
                        count > 1 -> "Move $count selected files to the PC Recycle Bin?"
                        else -> "Move \"$singleName\" to the PC Recycle Bin?"
                    },
                    color = Palette.Muted,
                    fontSize = 13.sp,
                )
                if (!offlineMode && (pinRequired || error != null)) {
                    DialogField(
                        value = pinText,
                        onValueChange = { pinText = it.filter(Char::isDigit).take(6) },
                        placeholder = "4-digit PC PIN",
                        keyboardType = KeyboardType.Number,
                        errorHighlight = error != null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (error != null) {
                    Text(error, color = Palette.Err, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(pinText.trim()) },
                enabled = !deleting,
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Err, contentColor = Palette.ErrInk),
            ) {
                if (deleting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.ErrInk)
                } else {
                    Text(if (offlineMode) "Remove" else "Delete", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !deleting) {
                Text("Cancel", color = Palette.Muted)
            }
        },
    )
}

@Composable
fun RenameMoveDialog(
    video: MediaFile,
    initialPin: String,
    pinRequired: Boolean,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (newPath: String, pin: String) -> Unit,
) {
    val defaultRel = remember(video.path) {
        runCatching { java.net.URLDecoder.decode(video.path.trimStart('/'), "UTF-8") }.getOrDefault(video.name)
    }
    var pathText by remember(video.path) { mutableStateOf(defaultRel) }
    var pinText by remember(initialPin) { mutableStateOf(initialPin) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Palette.Surface,
        titleContentColor = Palette.Text,
        textContentColor = Palette.Text,
        title = { Text("Rename or Move on PC", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Use \"Subfolder/filename.mp4\" to move into a subfolder.", color = Palette.Muted, fontSize = 12.sp)
                DialogField(
                    value = pathText,
                    onValueChange = { pathText = it },
                    placeholder = "filename.mp4",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (pinRequired || error != null) {
                    DialogField(
                        value = pinText,
                        onValueChange = { pinText = it.filter(Char::isDigit).take(6) },
                        placeholder = "4-digit PC PIN",
                        keyboardType = KeyboardType.Number,
                        errorHighlight = error != null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (error != null) {
                    Text(error, color = Palette.Err, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(pathText.trim(), pinText.trim()) },
                enabled = !busy && pathText.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.AccentDark),
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.AccentDark)
                } else {
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel", color = Palette.Muted) }
        },
    )
}

@Composable
fun PcQueueDialog(
    queueStatus: PcQueueStatus?,
    loading: Boolean,
    error: String?,
    initialPin: String,
    pinRequired: Boolean,
    onRefresh: (pin: String) -> Unit,
    onAction: (action: String, id: String?, index: Int?, pin: String) -> Unit,
    onOpenSendLink: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pinText by remember(initialPin) { mutableStateOf(initialPin) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Surface,
        titleContentColor = Palette.Text,
        textContentColor = Palette.Text,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("PC Queue", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onOpenSendLink) {
                    Text("+ Add Links", color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (error != null) {
                    Text(error, color = Palette.Err, fontSize = 12.sp)
                }
                if ((pinRequired && queueStatus == null) || error != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DialogField(
                            value = pinText,
                            onValueChange = { pinText = it.filter(Char::isDigit).take(6) },
                            placeholder = "PC PIN",
                            keyboardType = KeyboardType.Number,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onRefresh(pinText.trim()) }) {
                            Text("Unlock", color = Palette.Accent, fontSize = 12.sp)
                        }
                    }
                }
                if (queueStatus == null && loading) {
                    Box(modifier = Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Palette.Accent, modifier = Modifier.size(24.dp))
                    }
                } else if (queueStatus != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                onAction(if (queueStatus.paused) "resume" else "pause", null, null, pinText.trim())
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(if (queueStatus.paused) "Resume" else "Pause", color = Palette.Text, fontSize = 12.sp)
                        }
                        if (queueStatus.failed.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { onAction("retry_failed", null, null, pinText.trim()) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("Retry (${queueStatus.failed.size})", color = Palette.Accent, fontSize = 12.sp)
                            }
                        }
                        if (queueStatus.queued.isNotEmpty()) {
                            TextButton(onClick = { onAction("clear", null, null, pinText.trim()) }) {
                                Text("Clear", color = Palette.Muted, fontSize = 12.sp)
                            }
                        }
                    }

                    if (queueStatus.active.isEmpty() && queueStatus.queued.isEmpty() && queueStatus.failed.isEmpty()) {
                        Text("PC download queue is empty.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                    }

                    queueStatus.active.forEach { act ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Palette.Card)
                                .border(1.dp, Palette.Border, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    act.url.removePrefix("https://").removePrefix("http://"),
                                    color = Palette.Text,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "${act.percent.toInt()}%" + if (act.speed > 0) " · ${formatBytes(act.speed)}/s" else "",
                                    color = Palette.Accent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (act.percent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(3.dp),
                                color = Palette.Accent,
                                trackColor = Palette.Border,
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    if (act.subfolder.isNotEmpty()) "${act.kind} -> ${act.subfolder}" else act.kind,
                                    color = Palette.Muted,
                                    fontSize = 10.sp,
                                )
                                Text(
                                    "Cancel",
                                    color = Palette.Err,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clickable { onAction("cancel", act.id, null, pinText.trim()) },
                                )
                            }
                        }
                    }

                    queueStatus.queued.forEach { q ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Palette.Card)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    q.url.removePrefix("https://").removePrefix("http://"),
                                    color = Palette.Text,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (q.subfolder.isNotEmpty()) {
                                    Text("-> ${q.subfolder}", color = Palette.Muted, fontSize = 10.sp)
                                }
                            }
                            Text(
                                "Rm",
                                color = Palette.Err,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable { onAction("remove", null, q.index, pinText.trim()) }.padding(6.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onRefresh(pinText.trim()) }) {
                Text("Refresh", color = Palette.Accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = Palette.Muted) }
        },
    )
}
