package com.glassfm.files.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Colours of the (dark) Liquid Glass theme. */
object Palette {
    val bgBase = Color(0xFF070B18)
    val panelSolid = Color(0xFF1A2142)
    val stroke = Color(0x2EFFFFFF)
    val rowFill = Color(0x14FFFFFF)
    val rowFillSelected = Color(0x3D3D9BFF)
    val accent = Color(0xFF2F8CFF)
    val accentText = Color(0xFF06101F)
    val text = Color(0xFFF4F7FF)
    val subtext = Color(0xFFB4BED8)
    val danger = Color(0xFFFF6B6B)
    val ok = Color(0xFF5BD98B)
    val warn = Color(0xFFFFC857)
    val folder = Color(0xFFFFC857)
}

val LocalTv = staticCompositionLocalOf { false }

@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 15.sp,
    color: Color = Palette.text,
    weight: FontWeight? = null,
    maxLines: Int = 1,
    align: TextAlign = TextAlign.Start
) {
    val tv = LocalTv.current
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = color,
            fontSize = if (tv) size * 1.12f else size,
            fontWeight = weight,
            textAlign = align
        ),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

// --------------------------------------------------------------------------- icons (drawn, no assets)

@Composable
fun FolderIcon(modifier: Modifier = Modifier, size: Dp = 36.dp, color: Color = Palette.folder) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val r = CornerRadius(w * 0.1f, w * 0.1f)
        drawRoundRect(color.copy(alpha = 0.75f), Offset(w * 0.06f, h * 0.18f), Size(w * 0.42f, h * 0.2f), r)
        drawRoundRect(color, Offset(w * 0.06f, h * 0.28f), Size(w * 0.88f, h * 0.56f), r)
    }
}

@Composable
fun FileIcon(modifier: Modifier = Modifier, size: Dp = 36.dp, color: Color = Palette.subtext) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val r = CornerRadius(w * 0.1f, w * 0.1f)
        drawRoundRect(color, Offset(w * 0.18f, h * 0.08f), Size(w * 0.64f, h * 0.84f), r)
        drawRoundRect(
            Color.White.copy(alpha = 0.35f), Offset(w * 0.28f, h * 0.55f), Size(w * 0.44f, h * 0.07f),
            CornerRadius(h * 0.03f, h * 0.03f)
        )
        drawRoundRect(
            Color.White.copy(alpha = 0.35f), Offset(w * 0.28f, h * 0.70f), Size(w * 0.30f, h * 0.07f),
            CornerRadius(h * 0.03f, h * 0.03f)
        )
    }
}

@Composable
fun DriveIcon(modifier: Modifier = Modifier, size: Dp = 40.dp, color: Color = Palette.accent, usb: Boolean = false) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        if (usb) {
            // a small flash-drive: body + connector
            drawRoundRect(color, Offset(w * 0.28f, h * 0.30f), Size(w * 0.44f, h * 0.62f), CornerRadius(w * 0.08f, w * 0.08f))
            drawRect(color.copy(alpha = 0.6f), Offset(w * 0.36f, h * 0.08f), Size(w * 0.28f, h * 0.24f))
            drawRect(Color.Black.copy(alpha = 0.35f), Offset(w * 0.42f, h * 0.12f), Size(w * 0.05f, h * 0.10f))
            drawRect(Color.Black.copy(alpha = 0.35f), Offset(w * 0.53f, h * 0.12f), Size(w * 0.05f, h * 0.10f))
        } else {
            drawRoundRect(color, Offset(w * 0.12f, h * 0.22f), Size(w * 0.76f, h * 0.56f), CornerRadius(w * 0.1f, w * 0.1f))
            drawCircle(Color.Black.copy(alpha = 0.35f), radius = w * 0.045f, center = Offset(w * 0.78f, h * 0.64f))
            drawRoundRect(
                Color.Black.copy(alpha = 0.25f), Offset(w * 0.2f, h * 0.62f), Size(w * 0.36f, h * 0.05f),
                CornerRadius(h * 0.02f, h * 0.02f)
            )
        }
    }
}

@Composable
fun BackArrow(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(width = w * 0.10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val p = Path().apply {
            moveTo(w * 0.62f, h * 0.18f)
            lineTo(w * 0.30f, h * 0.50f)
            lineTo(w * 0.62f, h * 0.82f)
        }
        drawPath(p, color, style = stroke)
    }
}

@Composable
fun CheckBox(checked: Boolean, modifier: Modifier = Modifier, size: Dp = 24.dp) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        if (checked) {
            drawCircle(Palette.accent, radius = w / 2f)
            val p = Path().apply {
                moveTo(w * 0.26f, h * 0.52f)
                lineTo(w * 0.44f, h * 0.68f)
                lineTo(w * 0.75f, h * 0.33f)
            }
            drawPath(p, Color.White, style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            drawCircle(Palette.subtext, radius = w / 2f - 1.5f, style = Stroke(width = 2f))
        }
    }
}

/** Two opposite arrows: "transfers". */
@Composable
fun TransferIcon(modifier: Modifier = Modifier, size: Dp = 26.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.09f
        val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // down arrow (left)
        drawLine(color, Offset(w * 0.32f, h * 0.18f), Offset(w * 0.32f, h * 0.82f), sw, StrokeCap.Round)
        drawPath(
            Path().apply {
                moveTo(w * 0.18f, h * 0.66f); lineTo(w * 0.32f, h * 0.82f); lineTo(w * 0.46f, h * 0.66f)
            },
            color, style = st
        )
        // up arrow (right)
        drawLine(color, Offset(w * 0.68f, h * 0.18f), Offset(w * 0.68f, h * 0.82f), sw, StrokeCap.Round)
        drawPath(
            Path().apply {
                moveTo(w * 0.54f, h * 0.34f); lineTo(w * 0.68f, h * 0.18f); lineTo(w * 0.82f, h * 0.34f)
            },
            color, style = st
        )
    }
}

/** A gear: ring + eight teeth. */
@Composable
fun GearIcon(modifier: Modifier = Modifier, size: Dp = 26.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension
        val c = center
        for (i in 0 until 8) {
            rotate(degrees = i * 45f, pivot = c) {
                drawRoundRect(
                    color,
                    Offset(c.x - r * 0.07f, c.y - r * 0.46f),
                    Size(r * 0.14f, r * 0.20f),
                    CornerRadius(r * 0.03f, r * 0.03f)
                )
            }
        }
        drawCircle(color, radius = r * 0.27f, center = c, style = Stroke(width = r * 0.12f))
    }
}

/** Small circular progress ring (0..1). */
@Composable
fun ProgressRing(
    fraction: Float,
    modifier: Modifier = Modifier,
    size: Dp = 26.dp,
    color: Color = Palette.accent,
    track: Color = Color.White.copy(alpha = 0.22f)
) {
    Canvas(modifier.size(size)) {
        val sw = this.size.minDimension * 0.14f
        val d = this.size.minDimension - sw
        val tl = Offset(sw / 2f, sw / 2f)
        drawArc(track, 0f, 360f, false, tl, Size(d, d), style = Stroke(width = sw))
        drawArc(
            color, -90f, 360f * fraction.coerceIn(0f, 1f), false, tl, Size(d, d),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
    }
}

/** Icon colour by file type (cheap categorisation, enough for now). */
fun typeColor(ext: String): Color = when (ext) {
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "avif", "svg" -> Color(0xFF6BD6A5)
    "mp4", "mkv", "avi", "mov", "webm", "ts", "m4v", "3gp", "wmv" -> Color(0xFFFF8A65)
    "mp3", "flac", "wav", "ogg", "m4a", "aac", "opus" -> Color(0xFFB388FF)
    "zip", "rar", "7z", "tar", "gz", "xz", "bz2" -> Color(0xFFFFB74D)
    "apk", "xapk", "apks" -> Color(0xFF81C784)
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub" -> Color(0xFF64B5F6)
    else -> Palette.subtext
}
