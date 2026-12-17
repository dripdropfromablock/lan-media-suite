package com.local.mediaplayer

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

enum class AppThemeLook(val label: String, val isDark: Boolean) {
    MIDNIGHT("Midnight", true),
    OLED("OLED Dark", true),
    LIGHT("Light", false),
}

enum class AppAccentColor(
    val label: String,
    val darkSwatch: Color,
    val darkInk: Color,
    val lightSwatch: Color,
    val lightInk: Color,
) {
    SKY("Sky", Color(0xFF38BDF8), Color(0xFF0B111A), Color(0xFF0369A1), Color.White),
    EVANNA_BLUE("Blue", Color(0xFF3B82F6), Color.White, Color(0xFF0062D9), Color.White),
    CRIMSON("Crimson", Color(0xFFFF4F64), Color(0xFF0B111A), Color(0xFFD70022), Color.White),
    EMERALD("Emerald", Color(0xFF30D158), Color(0xFF06180B), Color(0xFF15803D), Color.White),
}

object Palette {
    var Bg by mutableStateOf(Color(0xFF0F131A))
    var Surface by mutableStateOf(Color(0xFF171C26))
    var Card by mutableStateOf(Color(0xFF1E2533))
    var CardHover by mutableStateOf(Color(0xFF283245))
    var Border by mutableStateOf(Color(0xFF2D394F))
    var Text by mutableStateOf(Color(0xFFF1F5F9))
    var Muted by mutableStateOf(Color(0xFF94A3B8))
    var Accent by mutableStateOf(Color(0xFF38BDF8))
    var AccentDark by mutableStateOf(Color(0xFF0B111A))
    var Ok by mutableStateOf(Color(0xFF4ADE80))
    var Err by mutableStateOf(Color(0xFFFCA5A5))
    var ErrInk by mutableStateOf(Color(0xFF0B111A))
    var IsDark by mutableStateOf(true)

    fun apply(look: AppThemeLook, accent: AppAccentColor) {
        IsDark = look.isDark
        when (look) {
            AppThemeLook.MIDNIGHT -> {
                Bg = Color(0xFF0F131A)
                Surface = Color(0xFF171C26)
                Card = Color(0xFF1E2533)
                CardHover = Color(0xFF283245)
                Border = Color(0xFF2D394F)
                Text = Color(0xFFF1F5F9)
                Muted = Color(0xFF94A3B8)
                Ok = Color(0xFF4ADE80)
                Err = Color(0xFFFCA5A5)
                ErrInk = Color(0xFF0B111A)
            }
            AppThemeLook.OLED -> {
                // Calibrated from Evanna AppleDark neutral surface ladder.
                Bg = Color.Black
                Surface = Color(0xFF0D0D0F)
                Card = Color(0xFF1C1C1E)
                CardHover = Color(0xFF2C2C2E)
                Border = Color(0xFF38383A)
                Text = Color.White
                Muted = Color(0xFFA1A1AA)
                Ok = Color(0xFF30D158)
                Err = Color(0xFFFF6961)
                ErrInk = Color(0xFF0B0B0D)
            }
            AppThemeLook.LIGHT -> {
                // Calibrated from Evanna Light grouped canvas (card white on #F2F2F7).
                Bg = Color(0xFFF2F2F7)
                Surface = Color.White
                Card = Color.White
                CardHover = Color(0xFFE5E5EA)
                Border = Color(0xFFD1D1D6)
                Text = Color.Black
                Muted = Color(0xFF636366)
                Ok = Color(0xFF15803D)
                Err = Color(0xFFDC2626)
                ErrInk = Color.White
            }
        }
        Accent = if (look.isDark) accent.darkSwatch else accent.lightSwatch
        AccentDark = if (look.isDark) accent.darkInk else accent.lightInk
    }
}

@Composable
fun LanMediaTheme(
    look: AppThemeLook = AppThemeLook.MIDNIGHT,
    accent: AppAccentColor = AppAccentColor.SKY,
    content: @Composable () -> Unit,
) {
    Palette.apply(look, accent)
    val scheme = if (look.isDark) {
        darkColorScheme(
            primary = Palette.Accent,
            onPrimary = Palette.AccentDark,
            secondary = Palette.Card,
            onSecondary = Palette.Text,
            background = Palette.Bg,
            onBackground = Palette.Text,
            surface = Palette.Surface,
            onSurface = Palette.Text,
            surfaceVariant = Palette.Card,
            onSurfaceVariant = Palette.Muted,
            error = Palette.Err,
        )
    } else {
        lightColorScheme(
            primary = Palette.Accent,
            onPrimary = Palette.AccentDark,
            secondary = Palette.Card,
            onSecondary = Palette.Text,
            background = Palette.Bg,
            onBackground = Palette.Text,
            surface = Palette.Surface,
            onSurface = Palette.Text,
            surfaceVariant = Palette.Card,
            onSurfaceVariant = Palette.Muted,
            error = Palette.Err,
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val barColor = Palette.Bg.toArgb()
            @Suppress("DEPRECATION")
            window.statusBarColor = barColor
            @Suppress("DEPRECATION")
            window.navigationBarColor = barColor
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !look.isDark
                isAppearanceLightNavigationBars = !look.isDark
            }
        }
    }

    MaterialTheme(colorScheme = scheme, content = content)
}

private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

private fun ImageVector.Builder.filled(d: String) {
    path(fill = SolidColor(Color.White)) { parsePath(d) }
}

private fun ImageVector.Builder.stroked(d: String, width: Float = 2f) {
    path(
        stroke = SolidColor(Color.White),
        strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ) { parsePath(d) }
}

private fun androidx.compose.ui.graphics.vector.PathBuilder.parsePath(d: String) {
    val tokens = Regex("[A-Za-z]|-?[0-9]+(?:\\.[0-9]+)?").findAll(d).map { it.value }.toList()
    var i = 0
    var cmd = ' '
    while (i < tokens.size) {
        val tok = tokens[i]
        if (tok.length == 1 && tok[0].isLetter()) {
            cmd = tok[0]
            i++
            if (cmd == 'Z' || cmd == 'z') {
                close()
            }
            continue
        }
        when (cmd) {
            'M' -> { moveTo(tokens[i].toFloat(), tokens[i + 1].toFloat()); i += 2; cmd = 'L' }
            'm' -> { moveToRelative(tokens[i].toFloat(), tokens[i + 1].toFloat()); i += 2; cmd = 'l' }
            'L' -> { lineTo(tokens[i].toFloat(), tokens[i + 1].toFloat()); i += 2 }
            'l' -> { lineToRelative(tokens[i].toFloat(), tokens[i + 1].toFloat()); i += 2 }
            'H' -> { horizontalLineTo(tokens[i].toFloat()); i++ }
            'h' -> { horizontalLineToRelative(tokens[i].toFloat()); i++ }
            'V' -> { verticalLineTo(tokens[i].toFloat()); i++ }
            'v' -> { verticalLineToRelative(tokens[i].toFloat()); i++ }
            'C' -> {
                curveTo(
                    tokens[i].toFloat(), tokens[i + 1].toFloat(),
                    tokens[i + 2].toFloat(), tokens[i + 3].toFloat(),
                    tokens[i + 4].toFloat(), tokens[i + 5].toFloat(),
                )
                i += 6
            }
            else -> i++
        }
    }
}

object AppIcons {
    val Play by lazy { icon("play") { filled("M 8 5 L 19 12 L 8 19 Z") } }
    val Pause by lazy { icon("pause") { filled("M 6 5 H 10 V 19 H 6 Z M 14 5 H 18 V 19 H 14 Z") } }
    val Folder by lazy { icon("folder") { stroked("M 3 6 H 9 L 11 8 H 21 V 18 H 3 Z") } }
    val Back by lazy { icon("back") { stroked("M 15 18 L 9 12 L 15 6") } }
    val Refresh by lazy { icon("refresh") { stroked("M 20 12 M 4 12 C 4 7.6 7.6 4 12 4 C 15.2 4 18 5.9 19.3 8.6 M 20 4 V 9 H 15 M 20 12 C 20 16.4 16.4 20 12 20 C 8.8 20 6 18.1 4.7 15.4 M 4 20 V 15 H 9") } }
    val Search by lazy { icon("search") { stroked("M 11 4 C 14.9 4 18 7.1 18 11 C 18 14.9 14.9 18 11 18 C 7.1 18 4 14.9 4 11 C 4 7.1 7.1 4 11 4 Z M 16 16 L 20 20") } }
    val Grid by lazy { icon("grid") { stroked("M 4 4 H 10 V 10 H 4 Z M 14 4 H 20 V 10 H 14 Z M 4 14 H 10 V 20 H 4 Z M 14 14 H 20 V 20 H 14 Z") } }
    val ListView by lazy { icon("list") { stroked("M 4 6 H 20 M 4 12 H 20 M 4 18 H 20") } }
    val Close by lazy { icon("close") { stroked("M 6 6 L 18 18 M 18 6 L 6 18") } }
    val Wifi by lazy { icon("wifi") { stroked("M 3 9 C 8 4.5 16 4.5 21 9 M 6.5 13 C 9.5 10.2 14.5 10.2 17.5 13 M 10 17 C 11.1 16 12.9 16 14 17 M 12 20 H 12.01") } }
    val SkipPrev by lazy { icon("prev") { filled("M 6 6 H 8 V 18 H 6 Z M 18 6 L 10 12 L 18 18 Z") } }
    val SkipNext by lazy { icon("next") { filled("M 16 6 H 18 V 18 H 16 Z M 6 6 L 14 12 L 6 18 Z") } }
    val Replay10 by lazy { icon("r10") { stroked("M 12 5 C 7.6 5 4 8.6 4 13 C 4 17.4 7.6 21 12 21 C 16.4 21 20 17.4 20 13 M 12 2 L 8 5 L 12 8") } }
    val Forward10 by lazy { icon("f10") { stroked("M 12 5 C 16.4 5 20 8.6 20 13 C 20 17.4 16.4 21 12 21 C 7.6 21 4 17.4 4 13 M 12 2 L 16 5 L 12 8") } }
    val VolumeUp by lazy { icon("vol") { stroked("M 4 10 H 8 L 13 6 V 18 L 8 14 H 4 Z M 16.5 8.5 C 17.8 9.8 17.8 14.2 16.5 15.5 M 19 6 C 21.5 8.8 21.5 15.2 19 18") } }
    val VolumeOff by lazy { icon("mute") { stroked("M 4 10 H 8 L 13 6 V 18 L 8 14 H 4 Z M 16 9 L 21 15 M 21 9 L 16 15") } }
    val Rotate by lazy { icon("rotate") { stroked("M 4 8 H 14 V 20 H 4 Z M 17 4 L 20 7 L 17 10 M 20 7 H 12") } }
    val Loop by lazy { icon("loop") { stroked("M 4 11 V 8 H 18 M 15 5 L 18 8 L 15 11 M 20 13 V 16 H 6 M 9 13 L 6 16 L 9 19") } }
    val Sun by lazy { icon("sun") { stroked("M 12 8 C 14.2 8 16 9.8 16 12 C 16 14.2 14.2 16 12 16 C 9.8 16 8 14.2 8 12 C 8 9.8 9.8 8 12 8 Z M 12 2 V 4 M 12 20 V 22 M 4 12 H 2 M 22 12 H 20 M 5.6 5.6 L 7 7 M 17 17 L 18.4 18.4 M 18.4 5.6 L 17 7 M 7 17 L 5.6 18.4") } }
    val File by lazy { icon("file") { stroked("M 6 3 H 14 L 18 7 V 21 H 6 Z M 14 3 V 7 H 18") } }
    val Qr by lazy { icon("qr") { stroked("M 4 8 V 4 H 8 M 16 4 H 20 V 8 M 20 16 V 20 H 16 M 8 20 H 4 V 16 M 8 8 H 10 V 10 H 8 Z M 14 8 H 16 V 10 H 14 Z M 8 14 H 10 V 16 H 8 Z M 14 14 H 16 V 16 H 14 Z") } }
    val Send by lazy { icon("send") { stroked("M 21 3 L 10 14 M 21 3 L 14 21 L 10 14 L 3 10 Z") } }
    val Download by lazy { icon("download") { stroked("M 12 4 V 15 M 7 11 L 12 16 L 17 11 M 5 20 H 19") } }
    val Trash by lazy { icon("trash") { stroked("M 4 7 H 20 M 10 11 V 17 M 14 11 V 17 M 6 7 L 7 20 H 17 L 18 7 M 9 7 V 4 H 15 V 7") } }
    val Sort by lazy { icon("sort") { stroked("M 4 6 H 20 M 4 12 H 15 M 4 18 H 10") } }
    val Offline by lazy { icon("offline") { stroked("M 7 3 H 17 V 21 H 7 Z M 11 18 H 13") } }
    val ChevronRight by lazy { icon("chevronRight") { stroked("M 9 6 L 15 12 L 9 18") } }
    val Check by lazy { icon("check") { stroked("M 5 13 L 10 18 L 19 7") } }
    val Info by lazy {
        icon("info") {
            stroked("M 12 3 C 17 3 21 7 21 12 C 21 17 17 21 12 21 C 7 21 3 17 3 12 C 3 7 7 3 12 3 Z M 12 11 V 16 M 12 8 H 12.01")
        }
    }
    val Settings by lazy {
        icon("settings") {
            stroked(
                "M 12 9 C 13.7 9 15 10.3 15 12 C 15 13.7 13.7 15 12 15 C 10.3 15 9 13.7 9 12 C 9 10.3 10.3 9 12 9 Z " +
                    "M 12 3 V 5 M 12 19 V 21 M 3 12 H 5 M 19 12 H 21 M 5.6 5.6 L 7.1 7.1 M 16.9 16.9 L 18.4 18.4 M 18.4 5.6 L 16.9 7.1 M 7.1 16.9 L 5.6 18.4",
            )
        }
    }
    val Lock by lazy { icon("lock") { stroked("M 5 11 H 19 V 21 H 5 Z M 8 11 V 7 C 8 4.8 9.8 3 12 3 C 14.2 3 16 4.8 16 7 V 11") } }
    val Unlock by lazy { icon("unlock") { stroked("M 5 11 H 19 V 21 H 5 Z M 8 11 V 7 C 8 4.8 9.8 3 12 3 C 14.2 3 16 4.8 16 7") } }
    val Edit by lazy { icon("edit") { stroked("M 12 20 H 21 M 16.5 3.5 L 20.5 7.5 L 7 21 H 3 V 17 Z") } }
    val Aspect by lazy { icon("aspect") { stroked("M 3 5 H 21 V 19 H 3 Z M 7 9 H 10 V 9 M 7 9 V 12 M 17 15 H 14 M 17 15 V 12") } }
    val Pip by lazy { icon("pip") { stroked("M 3 5 H 21 V 19 H 3 Z M 13 11 H 19 V 16 H 13 Z") } }
    val Tracks by lazy { icon("tracks") { stroked("M 3 6 H 21 V 18 H 3 Z M 7 10 H 11 M 7 14 H 13 M 15 10 H 17 M 15 14 H 17") } }
    val QueueList by lazy { icon("queue") { stroked("M 4 6 H 16 M 4 12 H 16 M 4 18 H 12 M 17 15 L 20 18 L 23 15 M 20 10 V 18") } }
    val SelectBox by lazy { icon("select") { stroked("M 5 3 H 19 C 20.1 3 21 3.9 21 5 V 19 C 21 20.1 20.1 21 19 21 H 5 C 3.9 21 3 20.1 3 19 V 5 C 3 3.9 3.9 3 5 3 Z M 8 12 L 11 15 L 16 9") } }
}
