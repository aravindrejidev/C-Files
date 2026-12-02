package com.cfiles.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/**
 * C-Files palette: pure black canvas, neutral greys, white as the only "accent".
 * Red is reserved for destructive actions and errors.
 */
object Palette {
    val bgBase = Color.Black

    /** Cards and grouped lists. */
    val surface = Color(0xFF101012)

    /** Icon tiles, inputs, raised chips. */
    val surfaceHigh = Color(0xFF1C1C1E)

    /** Dialog / glass fallback panel. */
    val panelSolid = Color(0xFF1C1C1E)

    val hairline = Color(0x1FFFFFFF)
    val stroke = Color(0x29FFFFFF)
    val track = Color(0xFF2C2C2E)

    /** Selected segment of a segmented control. */
    val segmentSelected = Color(0xFF48484A)

    val rowFill = Color(0xFF0C0C0D)
    val rowFillPressed = Color(0xFF1A1A1C)
    val rowFillSelected = Color(0xFF232326)

    val accent = Color.White
    val onAccent = Color.Black

    val text = Color(0xFFF5F5F7)
    val subtext = Color(0xFF8E8E93)
    val faint = Color(0xFF636366)
    val danger = Color(0xFFFF453A)

    /** Folder glyph. */
    val folder = Color(0xFFE5E5EA)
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

// --------------------------------------------------------------------------- tiles

/** Rounded square that holds an icon or a file-type badge. */
@Composable
fun IconTile(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    corner: Dp = 14.dp,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Palette.surfaceHigh, shape)
            .border(1.dp, Palette.hairline, shape),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/** Three-letter file-type label inside a tile (no colour coding: the extension says it all). */
@Composable
fun FileBadge(ext: String, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    IconTile(modifier, size) {
        if (ext.isEmpty()) {
            FileIcon(size = size * 0.52f)
        } else {
            val label = ext.take(4).uppercase()
            Txt(label, size = if (label.length > 3) 9.sp else 11.sp, color = Palette.subtext, weight = FontWeight.SemiBold)
        }
    }
}

// --------------------------------------------------------------------------- icons (drawn, no assets)

@Composable
fun FolderIcon(modifier: Modifier = Modifier, size: Dp = 26.dp, color: Color = Palette.folder) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val r = CornerRadius(w * 0.1f, w * 0.1f)
        drawRoundRect(color.copy(alpha = 0.62f), Offset(w * 0.08f, h * 0.16f), Size(w * 0.40f, h * 0.24f), r)
        drawRoundRect(color, Offset(w * 0.08f, h * 0.28f), Size(w * 0.84f, h * 0.58f), r)
    }
}

@Composable
fun FileIcon(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Palette.subtext) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.08f
        val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val body = Path().apply {
            moveTo(w * 0.22f, h * 0.10f)
            lineTo(w * 0.60f, h * 0.10f)
            lineTo(w * 0.80f, h * 0.30f)
            lineTo(w * 0.80f, h * 0.90f)
            lineTo(w * 0.22f, h * 0.90f)
            close()
        }
        drawPath(body, color, style = st)
        drawLine(color, Offset(w * 0.60f, h * 0.10f), Offset(w * 0.60f, h * 0.30f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.60f, h * 0.30f), Offset(w * 0.80f, h * 0.30f), sw, StrokeCap.Round)
    }
}

/** Internal storage (phone outline) or a removable drive (USB stick). */
@Composable
fun DriveIcon(modifier: Modifier = Modifier, size: Dp = 28.dp, color: Color = Palette.text, usb: Boolean = false) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.07f
        val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (usb) {
            drawRoundRect(color, Offset(w * 0.30f, h * 0.36f), Size(w * 0.40f, h * 0.54f), CornerRadius(w * 0.08f, w * 0.08f), style = st)
            drawRect(color, Offset(w * 0.38f, h * 0.10f), Size(w * 0.24f, h * 0.26f), style = st)
            drawCircle(color, radius = w * 0.03f, center = Offset(w * 0.45f, h * 0.20f))
            drawCircle(color, radius = w * 0.03f, center = Offset(w * 0.55f, h * 0.20f))
        } else {
            drawRoundRect(color, Offset(w * 0.12f, h * 0.26f), Size(w * 0.76f, h * 0.48f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawLine(color, Offset(w * 0.24f, h * 0.60f), Offset(w * 0.46f, h * 0.60f), sw, StrokeCap.Round)
            drawCircle(color, radius = w * 0.035f, center = Offset(w * 0.74f, h * 0.60f))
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
fun ChevronRight(modifier: Modifier = Modifier, size: Dp = 18.dp, color: Color = Palette.faint) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.36f, h * 0.20f)
            lineTo(w * 0.66f, h * 0.50f)
            lineTo(w * 0.36f, h * 0.80f)
        }
        drawPath(p, color, style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun CheckMark(modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.20f, h * 0.54f)
            lineTo(w * 0.42f, h * 0.74f)
            lineTo(w * 0.82f, h * 0.28f)
        }
        drawPath(p, color, style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Selection circle: white disc with a black tick when checked. */
@Composable
fun CheckBox(checked: Boolean, modifier: Modifier = Modifier, size: Dp = 24.dp) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        if (checked) {
            drawCircle(Color.White, radius = w / 2f)
            val p = Path().apply {
                moveTo(w * 0.27f, h * 0.52f)
                lineTo(w * 0.44f, h * 0.68f)
                lineTo(w * 0.74f, h * 0.34f)
            }
            drawPath(p, Color.Black, style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            drawCircle(Palette.faint, radius = w / 2f - 1.5f, style = Stroke(width = 2f))
        }
    }
}

@Composable
fun SearchIcon(modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.10f
        drawCircle(color, radius = w * 0.27f, center = Offset(w * 0.44f, w * 0.44f), style = Stroke(width = sw))
        drawLine(color, Offset(w * 0.65f, w * 0.65f), Offset(w * 0.86f, w * 0.86f), sw, StrokeCap.Round)
    }
}

/** A gear: ring + eight teeth. */
@Composable
fun GearIcon(modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension
        val c = center
        for (i in 0 until 8) {
            rotate(degrees = i * 45f, pivot = c) {
                drawRoundRect(
                    color,
                    Offset(c.x - r * 0.07f, c.y - r * 0.47f),
                    Size(r * 0.14f, r * 0.20f),
                    CornerRadius(r * 0.03f, r * 0.03f)
                )
            }
        }
        drawCircle(color, radius = r * 0.27f, center = c, style = Stroke(width = r * 0.12f))
    }
}

@Composable
fun HomeIcon(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val st = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val roof = Path().apply {
            moveTo(w * 0.10f, h * 0.48f)
            lineTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.90f, h * 0.48f)
        }
        drawPath(roof, color, style = st)
        val body = Path().apply {
            moveTo(w * 0.22f, h * 0.42f)
            lineTo(w * 0.22f, h * 0.84f)
            lineTo(w * 0.78f, h * 0.84f)
            lineTo(w * 0.78f, h * 0.42f)
        }
        drawPath(body, color, style = st)
        drawLine(color, Offset(w * 0.42f, h * 0.84f), Offset(w * 0.42f, h * 0.60f), w * 0.085f, StrokeCap.Round)
        drawLine(color, Offset(w * 0.58f, h * 0.84f), Offset(w * 0.58f, h * 0.60f), w * 0.085f, StrokeCap.Round)
        drawLine(color, Offset(w * 0.42f, h * 0.60f), Offset(w * 0.58f, h * 0.60f), w * 0.085f, StrokeCap.Round)
    }
}

@Composable
fun GalleryIcon(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.085f
        val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(color, Offset(w * 0.12f, h * 0.18f), Size(w * 0.76f, h * 0.64f), CornerRadius(w * 0.12f, w * 0.12f), style = st)
        drawCircle(color, radius = w * 0.065f, center = Offset(w * 0.34f, h * 0.40f))
        val hills = Path().apply {
            moveTo(w * 0.14f, h * 0.74f)
            lineTo(w * 0.40f, h * 0.52f)
            lineTo(w * 0.58f, h * 0.68f)
            lineTo(w * 0.70f, h * 0.58f)
            lineTo(w * 0.86f, h * 0.72f)
        }
        drawPath(hills, color, style = st)
    }
}

@Composable
fun PlayIcon(modifier: Modifier = Modifier, size: Dp = 18.dp, color: Color = Color.White) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.28f, h * 0.18f)
            lineTo(w * 0.82f, h * 0.50f)
            lineTo(w * 0.28f, h * 0.82f)
            close()
        }
        drawPath(p, color)
    }
}

/** Appearance: a circle that is half filled. */
@Composable
fun AppearanceIcon(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.085f
        val d = w * 0.70f
        val tl = Offset((w - d) / 2f, (w - d) / 2f)
        drawCircle(color, radius = d / 2f, center = Offset(w / 2f, w / 2f), style = Stroke(width = sw))
        drawArc(color, -90f, 180f, true, tl, Size(d, d))
    }
}

/** File operations: two overlapping sheets. */
@Composable
fun CopyIcon(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.085f
        val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(color, Offset(w * 0.36f, w * 0.12f), Size(w * 0.50f, w * 0.52f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
        drawRoundRect(color.copy(alpha = 0.55f), Offset(w * 0.14f, w * 0.34f), Size(w * 0.50f, w * 0.52f), CornerRadius(w * 0.10f, w * 0.10f))
    }
}

/** Permissions: a shield. */
@Composable
fun ShieldIcon(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.50f, h * 0.10f)
            lineTo(w * 0.84f, h * 0.24f)
            lineTo(w * 0.84f, h * 0.50f)
            quadraticBezierTo(w * 0.84f, h * 0.76f, w * 0.50f, h * 0.90f)
            quadraticBezierTo(w * 0.16f, h * 0.76f, w * 0.16f, h * 0.50f)
            lineTo(w * 0.16f, h * 0.24f)
            close()
        }
        drawPath(p, color, style = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val tick = Path().apply {
            moveTo(w * 0.36f, h * 0.50f)
            lineTo(w * 0.47f, h * 0.61f)
            lineTo(w * 0.66f, h * 0.40f)
        }
        drawPath(tick, color, style = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun InfoIcon(modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = Palette.text) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val sw = w * 0.085f
        drawCircle(color, radius = w * 0.36f, center = Offset(w / 2f, w / 2f), style = Stroke(width = sw))
        drawCircle(color, radius = w * 0.045f, center = Offset(w * 0.5f, w * 0.31f))
        drawLine(color, Offset(w * 0.5f, w * 0.45f), Offset(w * 0.5f, w * 0.69f), sw, StrokeCap.Round)
    }
}

/** Small circular progress ring (0..1). */
@Composable
fun ProgressRing(
    fraction: Float,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    color: Color = Color.White,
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
