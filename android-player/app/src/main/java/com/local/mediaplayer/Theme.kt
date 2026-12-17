package com.local.mediaplayer

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object Palette {
    val Bg = Color(0xFF0F131A)
    val Surface = Color(0xFF171C26)
    val Card = Color(0xFF1E2533)
    val CardHover = Color(0xFF283245)
    val Border = Color(0xFF2D394F)
    val Text = Color(0xFFF1F5F9)
    val Muted = Color(0xFF94A3B8)
    val Accent = Color(0xFF38BDF8)
    val AccentDark = Color(0xFF0B111A)
    val Ok = Color(0xFF4ADE80)
    val Err = Color(0xFFFCA5A5)
}

private val AppColorScheme = darkColorScheme(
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

@Composable
fun LanMediaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColorScheme, content = content)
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
}
