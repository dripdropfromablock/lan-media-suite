package com.local.mediaplayer

import android.os.SystemClock
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
fun FloatingVideoPreview(
    video: MediaFile,
    mediaUrl: String,
    scrubFraction: Float?,
    showAtTop: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var preferSoftware by remember(mediaUrl) { mutableStateOf(sessionPreferSoftware) }
    var failed by remember(mediaUrl) { mutableStateOf(false) }
    val currentScrub by rememberUpdatedState(scrubFraction)
    val player = remember(preferSoftware) {
        buildExoPlayer(context, preferSoftware).apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            playWhenReady = true
            setSeekParameters(SeekParameters.CLOSEST_SYNC)
        }
    }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var jumpedInitial by remember(mediaUrl) { mutableStateOf(false) }
    var videoRatio by remember(mediaUrl) { mutableFloatStateOf(16f / 9f) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoRatio = (videoSize.width.toFloat() / videoSize.height.toFloat()).coerceIn(0.6f, 2.2f)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!preferSoftware && isDecoderError(error)) {
                    sessionPreferSoftware = true
                    preferSoftware = true
                } else {
                    failed = true
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(mediaUrl, preferSoftware) {
        jumpedInitial = false
        failed = false
        player.setMediaItem(MediaItem.fromUri(mediaUrl))
        player.prepare()
        player.play()
        var lastSeekTargetMs = -1L
        var lastSeekAtMs = 0L
        while (true) {
            durationMs = player.duration.coerceAtLeast(0L)
            val scrub = currentScrub
            val now = SystemClock.elapsedRealtime()
            if (scrub != null && durationMs > 0L) {
                val target = (durationMs * scrub.coerceIn(0f, 1f)).toLong()
                positionMs = target
                val diff = kotlin.math.abs(target - lastSeekTargetMs)
                if ((lastSeekTargetMs < 0L || diff >= 300L) && now - lastSeekAtMs >= 260L) {
                    player.seekTo(target)
                    lastSeekTargetMs = target
                    lastSeekAtMs = now
                }
            } else {
                if (!jumpedInitial && durationMs > 4000L) {
                    val target = (durationMs * 0.1f).toLong()
                    player.seekTo(target)
                    lastSeekTargetMs = target
                    lastSeekAtMs = now
                    jumpedInitial = true
                }
                positionMs = player.currentPosition.coerceAtLeast(0L)
            }
            delay(100)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 20.dp, vertical = 28.dp),
        contentAlignment = if (showAtTop) Alignment.TopCenter else Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.5.dp, Palette.Accent, RoundedCornerShape(12.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                contentAlignment = Alignment.Center,
            ) {
                key(preferSoftware) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                this.player = player
                            }
                        },
                        update = { view ->
                            if (view.player !== player) {
                                view.player = player
                            }
                        },
                        modifier = Modifier.aspectRatio(videoRatio),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    val timeText = when {
                        failed -> "Preview unavailable"
                        durationMs > 0 -> "${formatDuration(positionMs)} / ${formatDuration(durationMs)}"
                        else -> "Loading preview..."
                    }
                    Text(timeText, color = if (failed) Color(0xFFFCA5A5) else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }

            val progress = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = Palette.Accent,
                trackColor = Palette.Card,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                    .background(Palette.Surface)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = video.name,
                    color = Palette.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Slide left/right to scrub · Lift finger to close",
                        color = Palette.Muted,
                        fontSize = 11.sp,
                    )
                    Text(
                        text = formatBytes(video.size),
                        color = Palette.Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}
