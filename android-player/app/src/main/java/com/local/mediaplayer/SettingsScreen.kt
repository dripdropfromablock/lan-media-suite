package com.local.mediaplayer

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val PLAYBACK_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

data class AppPrefs(
    val themeLook: AppThemeLook = AppThemeLook.MIDNIGHT,
    val accentColor: AppAccentColor = AppAccentColor.SKY,
    val gridMode: Boolean = true,
    val volumeGestureEnabled: Boolean = false,
    val brightnessGestureEnabled: Boolean = true,
    val doubleTapSeekEnabled: Boolean = true,
    val autoPlayNext: Boolean = true,
    val defaultSpeedIndex: Int = 1,
    val preferSoftwareDefault: Boolean = false,
    val autoCheckUpdates: Boolean = true,
) {
    fun save(sp: SharedPreferences) {
        sp.edit()
            .putString("theme_look", themeLook.name)
            .putString("accent_color", accentColor.name)
            .putBoolean("grid_mode", gridMode)
            .putBoolean("volume_gesture", volumeGestureEnabled)
            .putBoolean("brightness_gesture", brightnessGestureEnabled)
            .putBoolean("double_tap_seek", doubleTapSeekEnabled)
            .putBoolean("auto_play_next", autoPlayNext)
            .putInt("default_speed_idx", defaultSpeedIndex.coerceIn(0, PLAYBACK_SPEEDS.lastIndex))
            .putBoolean("prefer_software_default", preferSoftwareDefault)
            .putBoolean("auto_check_updates", autoCheckUpdates)
            .apply()
    }

    companion object {
        fun load(sp: SharedPreferences): AppPrefs {
            val lookName = sp.getString("theme_look", AppThemeLook.MIDNIGHT.name)
            val accName = sp.getString("accent_color", AppAccentColor.SKY.name)
            return AppPrefs(
                themeLook = AppThemeLook.entries.firstOrNull { it.name == lookName } ?: AppThemeLook.MIDNIGHT,
                accentColor = AppAccentColor.entries.firstOrNull { it.name == accName } ?: AppAccentColor.SKY,
                gridMode = sp.getBoolean("grid_mode", true),
                volumeGestureEnabled = sp.getBoolean("volume_gesture", false),
                brightnessGestureEnabled = sp.getBoolean("brightness_gesture", true),
                doubleTapSeekEnabled = sp.getBoolean("double_tap_seek", true),
                autoPlayNext = sp.getBoolean("auto_play_next", true),
                defaultSpeedIndex = sp.getInt("default_speed_idx", 1).coerceIn(0, PLAYBACK_SPEEDS.lastIndex),
                preferSoftwareDefault = sp.getBoolean("prefer_software_default", false),
                autoCheckUpdates = sp.getBoolean("auto_check_updates", true),
            )
        }
    }
}

private val GroupShape = RoundedCornerShape(14.dp)

@Composable
fun SettingsScreen(
    prefs: AppPrefs,
    offlineCount: Int,
    updateState: UpdateState,
    onUpdatePrefs: (AppPrefs) -> Unit,
    onCheckUpdates: () -> Unit,
    onInstallUpdate: (AppUpdateInfo) -> Unit,
    onCancelUpdate: () -> Unit,
    onOpenInstallPermission: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current

    fun openUrl(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.Bg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Minimal top navigation bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(AppIcons.Back, contentDescription = "Back", tint = Palette.Text)
            }
            Spacer(Modifier.width(4.dp))
            Text(
                "Back",
                color = Palette.Accent,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.clickable(onClick = onClose).padding(vertical = 6.dp, horizontal = 4.dp),
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 28.dp),
        ) {
            // Evanna-style large page display title
            Text(
                text = "Settings",
                color = Palette.Text,
                fontSize = 32.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.6).sp,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp),
            )

            // APPEARANCE
            SettingsGroup(
                header = "Appearance",
                footer = "Choose between Midnight slate, OLED pure black, or crisp Light cards.",
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text("Theme", color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(10.dp))
                    SegmentedPillRow(
                        labels = AppThemeLook.entries.map { it.label },
                        selectedIndex = AppThemeLook.entries.indexOf(prefs.themeLook),
                        onSelect = { idx ->
                            onUpdatePrefs(prefs.copy(themeLook = AppThemeLook.entries[idx]))
                        },
                    )
                }
                RowDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Accent color", color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AppAccentColor.entries.forEach { acc ->
                            val swatch = if (Palette.IsDark) acc.darkSwatch else acc.lightSwatch
                            val ink = if (Palette.IsDark) acc.darkInk else acc.lightInk
                            val selected = prefs.accentColor == acc
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) Palette.Text else Palette.Border,
                                        shape = CircleShape,
                                    )
                                    .semantics { contentDescription = "${acc.label} accent" }
                                    .clickable { onUpdatePrefs(prefs.copy(accentColor = acc)) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(AppIcons.Check, contentDescription = null, tint = ink, modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                    }
                }
                RowDivider()
                SettingsRow(
                    icon = if (prefs.gridMode) AppIcons.Grid else AppIcons.ListView,
                    title = "Browser layout",
                    value = if (prefs.gridMode) "Grid" else "List",
                    onClick = { onUpdatePrefs(prefs.copy(gridMode = !prefs.gridMode)) },
                )
            }

            // PLAYER & GESTURES
            SettingsGroup(
                header = "Player & Gestures",
                footer = "Volume swipe gesture stays off by default so edge swipes do not raise playback volume unexpectedly.",
            ) {
                SettingsSwitchRow(
                    icon = AppIcons.VolumeUp,
                    title = "Volume swipe gesture",
                    subtitle = "Swipe right half vertically to change volume",
                    checked = prefs.volumeGestureEnabled,
                    onCheckedChange = { onUpdatePrefs(prefs.copy(volumeGestureEnabled = it)) },
                )
                RowDivider()
                SettingsSwitchRow(
                    icon = AppIcons.Sun,
                    title = "Brightness swipe gesture",
                    subtitle = "Swipe left half vertically to adjust screen brightness",
                    checked = prefs.brightnessGestureEnabled,
                    onCheckedChange = { onUpdatePrefs(prefs.copy(brightnessGestureEnabled = it)) },
                )
                RowDivider()
                SettingsSwitchRow(
                    icon = AppIcons.Forward10,
                    title = "Double-tap to seek (±10s)",
                    subtitle = "Double-tap edges to skip 10 seconds, center to pause",
                    checked = prefs.doubleTapSeekEnabled,
                    onCheckedChange = { onUpdatePrefs(prefs.copy(doubleTapSeekEnabled = it)) },
                )
                RowDivider()
                SettingsSwitchRow(
                    icon = AppIcons.SkipNext,
                    title = "Auto-play next video",
                    subtitle = "Advance through folder playlist when a video ends",
                    checked = prefs.autoPlayNext,
                    onCheckedChange = { onUpdatePrefs(prefs.copy(autoPlayNext = it)) },
                )
                RowDivider()
                SettingsRow(
                    icon = AppIcons.Play,
                    title = "Default playback speed",
                    value = "${PLAYBACK_SPEEDS[prefs.defaultSpeedIndex]}x",
                    onClick = {
                        val next = (prefs.defaultSpeedIndex + 1) % PLAYBACK_SPEEDS.size
                        onUpdatePrefs(prefs.copy(defaultSpeedIndex = next))
                    },
                )
                RowDivider()
                SettingsSwitchRow(
                    icon = AppIcons.File,
                    title = "Prefer software decoder",
                    subtitle = "Fallback mode for devices with hardware codec issues",
                    checked = prefs.preferSoftwareDefault,
                    onCheckedChange = { onUpdatePrefs(prefs.copy(preferSoftwareDefault = it)) },
                )
            }

            // UPDATES
            SettingsGroup(header = "Updates") {
                SettingsSwitchRow(
                    icon = AppIcons.Refresh,
                    title = "Check automatically",
                    subtitle = "Check GitHub releases when online",
                    checked = prefs.autoCheckUpdates,
                    onCheckedChange = { onUpdatePrefs(prefs.copy(autoCheckUpdates = it)) },
                )
                RowDivider()
                UpdateActionRow(
                    state = updateState,
                    onCheck = onCheckUpdates,
                    onInstall = onInstallUpdate,
                    onCancel = onCancelUpdate,
                    onOpenPermission = onOpenInstallPermission,
                )
            }

            // ABOUT
            SettingsGroup(header = "About") {
                SettingsRow(
                    icon = AppIcons.Info,
                    title = "Version",
                    value = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                )
                RowDivider()
                SettingsRow(
                    icon = AppIcons.Offline,
                    title = "Offline library",
                    value = "$offlineCount saved",
                )
                RowDivider()
                SettingsRow(
                    icon = AppIcons.Send,
                    title = "GitHub repository",
                    subtitle = "dripdropfromablock/lan-media-suite",
                    onClick = { openUrl(GITHUB_REPO_URL) },
                )
                RowDivider()
                SettingsRow(
                    icon = AppIcons.Download,
                    title = "All releases",
                    subtitle = "View desktop & Android downloads on GitHub",
                    onClick = { openUrl(GITHUB_RELEASES_WEB) },
                )
            }

            Text(
                text = "LAN Media ${BuildConfig.VERSION_NAME} · Built for local Wi-Fi playback\nZero telemetry · Zero cloud accounts",
                color = Palette.Muted,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 22.dp),
            )
        }
    }
}

@Composable
private fun UpdateActionRow(
    state: UpdateState,
    onCheck: () -> Unit,
    onInstall: (AppUpdateInfo) -> Unit,
    onCancel: () -> Unit,
    onOpenPermission: () -> Unit,
) {
    when (state) {
        is UpdateState.Idle -> SettingsRow(
            icon = AppIcons.Download,
            title = "Check for updates",
            subtitle = "Installed: ${BuildConfig.VERSION_NAME}",
            onClick = onCheck,
        )
        is UpdateState.Checking -> SettingsRow(
            icon = AppIcons.Download,
            title = "Checking GitHub...",
            subtitle = "Fetching latest release info",
            value = "...",
        )
        is UpdateState.UpToDate -> SettingsRow(
            icon = AppIcons.Check,
            title = "Up to date",
            subtitle = "Running latest ${BuildConfig.VERSION_NAME}",
            onClick = onCheck,
        )
        is UpdateState.CheckFailed -> SettingsRow(
            icon = AppIcons.Download,
            title = "Check failed",
            subtitle = state.message,
            value = "Retry",
            onClick = onCheck,
        )
        is UpdateState.Available -> SettingsRow(
            icon = AppIcons.Download,
            title = "Install ${state.info.tag}",
            subtitle = if (state.info.sizeBytes > 0) "${state.info.assetName} · ${formatBytes(state.info.sizeBytes)}" else state.info.assetName,
            badge = "NEW",
            onClick = { onInstall(state.info) },
        )
        is UpdateState.Downloading -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onCancel)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Downloading ${state.info.tag}" + (state.percent?.let { " · $it%" } ?: "..."),
                    color = Palette.Text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text("Cancel", color = Palette.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            if (state.percent != null) {
                LinearProgressIndicator(
                    progress = { state.percent / 100f },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = Palette.Accent,
                    trackColor = Palette.Border,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = Palette.Accent,
                    trackColor = Palette.Border,
                )
            }
        }
        is UpdateState.NeedsPermission -> SettingsRow(
            icon = AppIcons.Download,
            title = "Allow APK installs",
            subtitle = "Grant install permission for ${state.info.tag} in Android settings",
            value = "Allow",
            onClick = onOpenPermission,
        )
        is UpdateState.Installing -> SettingsRow(
            icon = AppIcons.Download,
            title = "Preparing installer...",
            subtitle = state.info.tag,
        )
        is UpdateState.InstallFailed -> SettingsRow(
            icon = AppIcons.Download,
            title = "Update error",
            subtitle = state.message,
            value = "Retry",
            onClick = { onInstall(state.info) },
        )
    }
}

@Composable
fun AppUpdateDialog(
    state: UpdateState,
    onInstall: (AppUpdateInfo) -> Unit,
    onDismissAvailable: () -> Unit,
    onCancel: () -> Unit,
    onOpenPermission: () -> Unit,
) {
    when (state) {
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            containerColor = Palette.Surface,
            titleContentColor = Palette.Text,
            textContentColor = Palette.Text,
            title = { Text("Updating LAN Media", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Downloading ${state.info.tag}" + (state.percent?.let { " · $it%" } ?: "..."),
                        color = Palette.Muted,
                        fontSize = 13.sp,
                    )
                    if (state.percent != null) {
                        LinearProgressIndicator(
                            progress = { state.percent / 100f },
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            color = Palette.Accent,
                            trackColor = Palette.Border,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            color = Palette.Accent,
                            trackColor = Palette.Border,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onCancel) { Text("Cancel", color = Palette.Muted) }
            },
        )
        is UpdateState.NeedsPermission -> AlertDialog(
            onDismissRequest = onCancel,
            containerColor = Palette.Surface,
            titleContentColor = Palette.Text,
            textContentColor = Palette.Text,
            title = { Text("Install Permission Needed", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "Allow LAN Media to install app updates in Android settings, then return here to finish installing ${state.info.tag}.",
                    color = Palette.Muted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = onOpenPermission,
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.AccentDark),
                ) { Text("Open Settings", fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = Palette.Muted) } },
        )
        is UpdateState.InstallFailed -> AlertDialog(
            onDismissRequest = onCancel,
            containerColor = Palette.Surface,
            titleContentColor = Palette.Text,
            textContentColor = Palette.Text,
            title = { Text("Update Failed", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text(state.message, color = Palette.Err, fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = { onInstall(state.info) },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.AccentDark),
                ) { Text("Retry", fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = onCancel) { Text("Close", color = Palette.Muted) } },
        )
        is UpdateState.Available -> AlertDialog(
            onDismissRequest = onDismissAvailable,
            containerColor = Palette.Surface,
            titleContentColor = Palette.Text,
            textContentColor = Palette.Text,
            title = { Text("Update ${state.info.tag} Available", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                val sz = if (state.info.sizeBytes > 0) " (${formatBytes(state.info.sizeBytes)})" else ""
                Text(
                    "Download and install ${state.info.assetName}$sz directly from GitHub?",
                    color = Palette.Muted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = { onInstall(state.info) },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.AccentDark),
                ) { Text("Update", fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = onDismissAvailable) { Text("Later", color = Palette.Muted) }
            },
        )
        else -> {}
    }
}

@Composable
private fun SettingsGroup(
    header: String? = null,
    footer: String? = null,
    content: @Composable () -> Unit,
) {
    if (header != null) {
        Text(
            text = header.uppercase(),
            color = Palette.Muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 22.dp, bottom = 8.dp),
        )
    } else {
        Spacer(Modifier.height(22.dp))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(GroupShape)
            .background(Palette.Surface)
            .then(
                if (Palette.IsDark) Modifier.border(0.5.dp, Palette.Border.copy(alpha = 0.55f), GroupShape)
                else Modifier,
            ),
    ) {
        content()
    }
    if (footer != null) {
        Text(
            text = footer,
            color = Palette.Muted,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
        )
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 52.dp),
        thickness = 0.5.dp,
        color = Palette.Border.copy(alpha = 0.65f),
    )
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    value: String? = null,
    badge: String? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = Palette.Text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = badge,
                        color = Palette.Accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(Palette.Accent.copy(alpha = 0.16f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = Palette.Muted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.width(8.dp))
            Text(value, color = Palette.Muted, fontSize = 14.sp)
        }
        if (onClick != null) {
            Spacer(Modifier.width(4.dp))
            Icon(AppIcons.ChevronRight, contentDescription = null, tint = Palette.Muted.copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = Palette.Muted, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
        EvannaSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Evanna-inspired Apple pill switch with iOS green active track and spring thumb slide. */
@Composable
fun EvannaSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pos by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 700f),
        label = "evannaSwitchPos",
    )
    val stretch by animateFloatAsState(
        targetValue = if (pressed) 1.16f else 1f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 900f),
        label = "evannaSwitchStretch",
    )
    val trackColor by animateColorAsState(
        targetValue = when {
            checked && Palette.IsDark -> Color(0xFF30D158)
            checked -> Color(0xFF34C759)
            Palette.IsDark -> Color(0xFF8E8E93).copy(alpha = 0.36f)
            else -> Color(0xFF8E8E93).copy(alpha = 0.24f)
        },
        label = "evannaSwitchTrack",
    )
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr

    Box(
        modifier = modifier
            .size(width = 50.dp, height = 30.dp)
            .clip(CircleShape)
            .background(trackColor)
            .toggleable(
                value = checked,
                onValueChange = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(it)
                },
                role = Role.Switch,
                interactionSource = interaction,
                indication = null,
            )
            .padding(2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val travelPx = with(androidx.compose.ui.platform.LocalDensity.current) { 20.dp.toPx() }
        Box(
            modifier = Modifier
                .size(26.dp)
                .graphicsLayer {
                    val dir = if (ltr) 1f else -1f
                    translationX = dir * pos * travelPx
                    scaleX = stretch
                    transformOrigin = TransformOrigin(if (pos < 0.5f) 0f else 1f, 0.5f)
                }
                .shadow(2.dp, CircleShape, clip = false)
                .background(Color.White, CircleShape),
        )
    }
}

@Composable
private fun SegmentedPillRow(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (Palette.IsDark) Palette.Card else Color(0xFFE5E5EA))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        labels.forEachIndexed { idx, label ->
            val active = idx == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) (if (Palette.IsDark) Palette.CardHover else Color.White) else Color.Transparent)
                    .clickable { onSelect(idx) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = if (active) Palette.Text else Palette.Muted,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
