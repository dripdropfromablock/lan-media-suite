package com.local.mediaplayer

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.os.Build
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

internal var sessionPreferSoftware = false

@OptIn(UnstableApi::class)
internal fun buildExoPlayer(context: Context, preferSoftware: Boolean): ExoPlayer {
    val selector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        if (!preferSoftware) return@MediaCodecSelector all
        all.filter { it.softwareOnly || !it.hardwareAccelerated }.ifEmpty { all }
    }
    val renderers = DefaultRenderersFactory(context)
        .setEnableDecoderFallback(true)
        .setMediaCodecSelector(selector)
    return ExoPlayer.Builder(context, renderers).build()
}

internal fun isDecoderError(error: PlaybackException): Boolean {
    if (error.errorCode in setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )
    ) return true

    var cur: Throwable? = error.cause
    while (cur != null) {
        if (cur is android.media.MediaCodec.CodecException ||
            cur.stackTrace.any { it.className.startsWith("android.media.MediaCodec") }
        ) return true
        cur = cur.cause
    }
    return false
}

private val SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

private enum class AspectMode(val label: String, val resizeMode: Int) {
    FIT("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    FILL("Fill", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL),
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    serverUrl: String,
    playlist: List<MediaFile>,
    initialIndex: Int,
    offlineMode: Boolean,
    downloadingPaths: Map<String, Int>,
    volumeGestureEnabled: Boolean = false,
    brightnessGestureEnabled: Boolean = true,
    doubleTapSeekEnabled: Boolean = true,
    autoPlayNext: Boolean = true,
    defaultSpeedIndex: Int = 1,
    preferSoftwareDefault: Boolean = false,
    inPipMode: Boolean = false,
    onRequestPip: (() -> Unit)? = null,
    onLockedChange: (Boolean) -> Unit = {},
    onDownloadVideo: (MediaFile) -> Unit,
    onDeleteVideo: (MediaFile) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

    var currentIndex by remember { mutableIntStateOf(initialIndex.coerceIn(0, (playlist.size - 1).coerceAtLeast(0))) }
    val currentVideo = playlist.getOrNull(currentIndex)
    if (currentVideo == null) {
        onClose()
        return
    }

    var preferSoftware by remember(currentIndex, preferSoftwareDefault) {
        mutableStateOf(preferSoftwareDefault || sessionPreferSoftware)
    }
    var resumePosMs by remember(currentIndex) {
        mutableLongStateOf(WatchProgress.get(context, currentVideo)?.first ?: 0L)
    }
    var playbackError by remember(currentIndex) { mutableStateOf<String?>(null) }

    val player = remember(preferSoftware) {
        buildExoPlayer(context, preferSoftware).apply {
            playWhenReady = true
        }
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var playWhenReady by remember(preferSoftware) { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var seekingPos by remember { mutableStateOf<Float?>(null) }
    var speedIdx by remember { mutableIntStateOf(defaultSpeedIndex.coerceIn(0, SPEEDS.lastIndex)) }
    var muted by remember { mutableStateOf(false) }
    var loopOne by remember { mutableStateOf(false) }
    var landscape by remember { mutableStateOf(false) }
    var aspectIdx by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var showLockPrompt by remember { mutableStateOf(false) }
    var showTracksDialog by remember { mutableStateOf(false) }
    var currentTracks by remember { mutableStateOf(Tracks.EMPTY) }
    var hudText by remember { mutableStateOf<String?>(null) }
    var viewWidth by remember { mutableIntStateOf(1) }

    LaunchedEffect(locked) {
        onLockedChange(locked)
    }

    LaunchedEffect(showLockPrompt) {
        if (showLockPrompt) {
            delay(2500)
            showLockPrompt = false
        }
    }

    // System bars immersive toggle + orientation management
    DisposableEffect(Unit) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(landscape) {
        activity?.requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(currentIndex) {
        positionMs = 0L
        durationMs = 0L
    }

    LaunchedEffect(currentIndex, preferSoftware) {
        playbackError = null
        isBuffering = true
        val url = LanClient.mediaUri(serverUrl, currentVideo)
        player.setMediaItem(MediaItem.fromUri(url))
        if (resumePosMs > 0L) {
            player.seekTo(resumePosMs)
            hudText = "Resumed ${formatDuration(resumePosMs)}"
        }
        player.prepare()
        player.play()
        controlsVisible = true
    }

    LaunchedEffect(player, speedIdx) {
        player.playbackParameters = PlaybackParameters(SPEEDS[speedIdx])
    }

    LaunchedEffect(player, muted) {
        player.volume = if (muted) 0f else 1f
    }

    LaunchedEffect(player, loopOne) {
        player.repeatMode = if (loopOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                isBuffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED && !loopOne && autoPlayNext && currentIndex < playlist.lastIndex) {
                    currentIndex++
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayWhenReadyChanged(pwr: Boolean, reason: Int) {
                playWhenReady = pwr
            }

            override fun onTracksChanged(tracks: Tracks) {
                currentTracks = tracks
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!preferSoftware && isDecoderError(error)) {
                    sessionPreferSoftware = true
                    resumePosMs = player.currentPosition.coerceAtLeast(0L)
                    preferSoftware = true
                } else {
                    isBuffering = false
                    isPlaying = false
                    playWhenReady = false
                    playbackError = "Cannot play video (${error.errorCodeName})"
                }
            }
        }
        player.addListener(listener)
        onDispose {
            WatchProgress.save(context, currentVideo, player.currentPosition, player.duration)
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(player, currentVideo) {
        var tick = 0
        while (true) {
            durationMs = player.duration.coerceAtLeast(0L)
            if (seekingPos == null) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
                if (tick % 8 == 0 && durationMs > 0L) {
                    WatchProgress.save(context, currentVideo, positionMs, durationMs)
                }
            }
            tick++
            delay(250)
        }
    }

    LaunchedEffect(controlsVisible, isPlaying) {
        if (controlsVisible && isPlaying) {
            delay(3500)
            controlsVisible = false
        }
    }

    LaunchedEffect(hudText) {
        if (hudText != null) {
            delay(1100)
            hudText = null
        }
    }

    var brightnessFrac by remember {
        val cur = activity?.window?.attributes?.screenBrightness ?: -1f
        mutableFloatStateOf(if (cur in 0f..1f) cur else 0.5f)
    }
    var volumeAccum by remember { mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()) }

    val playerFg = Color(0xFFF1F5F9)
    val playerMuted = Color(0xFF94A3B8)
    val playerErr = Color(0xFFFCA5A5)
    val playerOk = Color(0xFF4ADE80)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { viewWidth = it.width.coerceAtLeast(1) }
            .pointerInput(player, doubleTapSeekEnabled, locked) {
                detectTapGestures(
                    onTap = {
                        if (locked) {
                            showLockPrompt = !showLockPrompt
                        } else {
                            controlsVisible = !controlsVisible
                        }
                    },
                    onDoubleTap = if (doubleTapSeekEnabled && !locked) {
                        { offset ->
                            if (offset.x < viewWidth * 0.4f) {
                                val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                player.seekTo(target)
                                hudText = "-10s"
                            } else if (offset.x > viewWidth * 0.6f) {
                                val cap = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                                val target = (player.currentPosition + 10_000L).coerceAtMost(cap)
                                player.seekTo(target)
                                hudText = "+10s"
                            } else {
                                if (player.playWhenReady) player.pause() else player.play()
                            }
                        }
                    } else {
                        null
                    },
                )
            }
            .then(
                if (!locked && (brightnessGestureEnabled || volumeGestureEnabled)) {
                    Modifier.pointerInput(brightnessGestureEnabled, volumeGestureEnabled, locked) {
                        var startX = 0f
                        detectVerticalDragGestures(
                            onDragStart = { startPos ->
                                startX = startPos.x
                                volumeAccum = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                            },
                            onVerticalDrag = { change, dragAmount ->
                                val delta = -dragAmount / 500f
                                if (startX < viewWidth * 0.5f) {
                                    if (!brightnessGestureEnabled) return@detectVerticalDragGestures
                                    change.consume()
                                    brightnessFrac = (brightnessFrac + delta).coerceIn(0.05f, 1.0f)
                                    activity?.window?.let { win ->
                                        val lp = win.attributes
                                        lp.screenBrightness = brightnessFrac
                                        win.attributes = lp
                                    }
                                    hudText = "Brightness ${(brightnessFrac * 100).toInt()}%"
                                } else {
                                    if (!volumeGestureEnabled) return@detectVerticalDragGestures
                                    change.consume()
                                    volumeAccum = (volumeAccum + delta * maxVolume).coerceIn(0f, maxVolume.toFloat())
                                    val targetVol = volumeAccum.toInt()
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                    hudText = "Volume ${(targetVol * 100 / maxVolume)}%"
                                }
                            },
                        )
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
            },
            update = { view ->
                if (view.player !== player) {
                    view.player = player
                }
                val targetResize = if (inPipMode) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectMode.entries[aspectIdx].resizeMode
                if (view.resizeMode != targetResize) {
                    view.resizeMode = targetResize
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (isBuffering) {
            CircularProgressIndicator(
                color = Palette.Accent,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        playbackError?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Palette.Surface.copy(alpha = 0.92f))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(msg, color = playerErr, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }

        if (!inPipMode) {
            hudText?.let { label ->
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                ) {
                    Text(label, color = playerFg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (!inPipMode && locked && showLockPrompt) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 18.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(1.dp, Palette.Accent, RoundedCornerShape(24.dp))
                    .clickable {
                        locked = false
                        showLockPrompt = false
                        controlsVisible = true
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Unlock, contentDescription = "Unlock", tint = Palette.Accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Unlock controls", color = playerFg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (!inPipMode && !locked && controlsVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.72f),
                                Color.Transparent,
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.80f),
                            ),
                        ),
                    ),
            ) {
                // Top bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(AppIcons.Back, contentDescription = "Back", tint = playerFg)
                    }
                    Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text(
                            currentVideo.name,
                            color = playerFg,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${currentIndex + 1} of ${playlist.size} · ${formatBytes(currentVideo.size)}",
                            color = playerMuted,
                            fontSize = 11.sp,
                        )
                    }
                    Text(
                        text = "${SPEEDS[speedIdx]}x",
                        color = if (speedIdx == 1) playerFg else Palette.Accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { speedIdx = (speedIdx + 1) % SPEEDS.size }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                    IconButton(onClick = { loopOne = !loopOne }, modifier = Modifier.size(38.dp)) {
                        Icon(AppIcons.Loop, contentDescription = "Loop", tint = if (loopOne) Palette.Accent else playerFg)
                    }
                    IconButton(onClick = { muted = !muted }, modifier = Modifier.size(38.dp)) {
                        Icon(if (muted) AppIcons.VolumeOff else AppIcons.VolumeUp, contentDescription = "Mute", tint = if (muted) playerErr else playerFg)
                    }
                    IconButton(onClick = { landscape = !landscape }, modifier = Modifier.size(38.dp)) {
                        Icon(AppIcons.Rotate, contentDescription = "Rotate", tint = if (landscape) Palette.Accent else playerFg)
                    }
                    IconButton(
                        onClick = {
                            locked = true
                            controlsVisible = false
                            showLockPrompt = true
                        },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(AppIcons.Lock, contentDescription = "Lock screen", tint = playerFg)
                    }
                }

                // Bottom bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    aspectIdx = (aspectIdx + 1) % AspectMode.entries.size
                                    hudText = AspectMode.entries[aspectIdx].label
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(AppIcons.Aspect, contentDescription = "Aspect ratio", tint = playerFg, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(AspectMode.entries[aspectIdx].label, color = playerFg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showTracksDialog = true }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(AppIcons.Tracks, contentDescription = "Tracks", tint = playerFg, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Tracks", color = playerFg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                        if (onRequestPip != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClick = onRequestPip)
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(AppIcons.Pip, contentDescription = "PiP", tint = playerFg, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("PiP", color = playerFg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        if (!offlineMode && currentVideo.localFilePath == null) {
                            val pct = downloadingPaths[currentVideo.path]
                            val saved = OfflineStore.isSaved(context, currentVideo.name)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = pct == null && !saved) { onDownloadVideo(currentVideo) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    AppIcons.Download,
                                    contentDescription = "Save offline",
                                    tint = if (saved) playerOk else Palette.Accent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = when {
                                        pct != null -> "$pct%"
                                        saved -> "Saved"
                                        else -> "Save offline"
                                    },
                                    color = if (saved) playerOk else playerFg,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onDeleteVideo(currentVideo) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(AppIcons.Trash, contentDescription = "Delete", tint = playerErr, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (offlineMode) "Remove" else "Delete on PC", color = playerErr, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    val dur = durationMs.coerceAtLeast(1L)
                    val cur = seekingPos?.toLong() ?: positionMs
                    Slider(
                        value = (cur.toFloat() / dur.toFloat()).coerceIn(0f, 1f),
                        onValueChange = { frac -> seekingPos = frac * dur },
                        onValueChangeFinished = {
                            seekingPos?.let { target ->
                                player.seekTo(target.toLong())
                                positionMs = target.toLong()
                            }
                            seekingPos = null
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = Palette.Accent,
                            activeTrackColor = Palette.Accent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                        ),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatDuration(cur), color = playerFg, fontSize = 12.sp)
                        Text(formatDuration(durationMs), color = playerMuted, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { if (currentIndex > 0) currentIndex-- },
                            enabled = currentIndex > 0,
                        ) {
                            Icon(AppIcons.SkipPrev, contentDescription = "Previous", tint = if (currentIndex > 0) playerFg else playerMuted, modifier = Modifier.size(28.dp))
                        }
                        IconButton(onClick = {
                            player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L))
                        }) {
                            Icon(AppIcons.Replay10, contentDescription = "Back 10s", tint = playerFg, modifier = Modifier.size(28.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(Palette.Accent)
                                .clickable { if (player.playWhenReady) player.pause() else player.play() },
                            contentAlignment = Alignment.Center,
                        ) {
                            val showPause = isPlaying || (playWhenReady && isBuffering)
                            Icon(
                                if (showPause) AppIcons.Pause else AppIcons.Play,
                                contentDescription = if (showPause) "Pause" else "Play",
                                tint = Palette.AccentDark,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        IconButton(onClick = {
                            val cap = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                            player.seekTo((player.currentPosition + 10_000L).coerceAtMost(cap))
                        }) {
                            Icon(AppIcons.Forward10, contentDescription = "Forward 10s", tint = playerFg, modifier = Modifier.size(28.dp))
                        }
                        IconButton(
                            onClick = { if (currentIndex < playlist.lastIndex) currentIndex++ },
                            enabled = currentIndex < playlist.lastIndex,
                        ) {
                            Icon(AppIcons.SkipNext, contentDescription = "Next", tint = if (currentIndex < playlist.lastIndex) playerFg else playerMuted, modifier = Modifier.size(28.dp))
                        }
                    }
                }
            }
        }

        if (showTracksDialog) {
            val vFmt = player.videoFormat
            val resText = if (vFmt != null && vFmt.width > 0 && vFmt.height > 0) "${vFmt.width}x${vFmt.height}" else "Unknown"
            val codecText = vFmt?.sampleMimeType?.substringAfter('/')?.uppercase() ?: "Auto"
            val audioGroups = currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            val textGroups = currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            val textDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)

            AlertDialog(
                onDismissRequest = { showTracksDialog = false },
                containerColor = Palette.Surface,
                titleContentColor = Palette.Text,
                textContentColor = Palette.Text,
                title = { Text("Media & Tracks", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Video: $resText · $codecText · ${formatBytes(currentVideo.size)}",
                            color = Palette.Muted,
                            fontSize = 12.sp,
                        )
                        if (audioGroups.isNotEmpty()) {
                            Text("AUDIO", color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            audioGroups.forEachIndexed { gIdx, grp ->
                                for (tIdx in 0 until grp.length) {
                                    val fmt = grp.getTrackFormat(tIdx)
                                    val selected = grp.isTrackSelected(tIdx)
                                    val label = fmt.label ?: fmt.language?.uppercase() ?: "Audio Track ${gIdx + 1}.${tIdx + 1}"
                                    Text(
                                        text = if (selected) "● $label" else "○ $label",
                                        color = if (selected) Palette.Accent else Palette.Text,
                                        fontSize = 13.sp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                                                    .addOverride(TrackSelectionOverride(grp.mediaTrackGroup, tIdx))
                                                    .build()
                                            }
                                            .padding(vertical = 6.dp, horizontal = 8.dp),
                                    )
                                }
                            }
                        }
                        Text("SUBTITLES", color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (textDisabled || textGroups.none { g -> (0 until g.length).any { g.isTrackSelected(it) } }) "● Off" else "○ Off",
                            color = if (textDisabled || textGroups.none { g -> (0 until g.length).any { g.isTrackSelected(it) } }) Palette.Accent else Palette.Text,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        .build()
                                }
                                .padding(vertical = 6.dp, horizontal = 8.dp),
                        )
                        textGroups.forEachIndexed { gIdx, grp ->
                            for (tIdx in 0 until grp.length) {
                                val fmt = grp.getTrackFormat(tIdx)
                                val selected = !textDisabled && grp.isTrackSelected(tIdx)
                                val label = fmt.label ?: fmt.language?.uppercase() ?: "Subtitles ${gIdx + 1}.${tIdx + 1}"
                                Text(
                                    text = if (selected) "● $label" else "○ $label",
                                    color = if (selected) Palette.Accent else Palette.Text,
                                    fontSize = 13.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                                .addOverride(TrackSelectionOverride(grp.mediaTrackGroup, tIdx))
                                                .build()
                                        }
                                        .padding(vertical = 6.dp, horizontal = 8.dp),
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showTracksDialog = false }) { Text("Done", color = Palette.Accent) }
                },
            )
        }
    }
}
