package com.glassfm.files.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Phase 1 look: plain dark "frosted" panels. The real Liquid Glass styling arrives in Phase 2. */
object Palette {
    val bgTop = Color(0xFF0A0F1F)
    val bgBottom = Color(0xFF161D3A)
    val surface = Color(0x14FFFFFF)
    val surfaceStrong = Color(0x24FFFFFF)
    val focusFill = Color(0x30FFFFFF)
    val stroke = Color(0x1AFFFFFF)
    val accent = Color(0xFF5AA9FF)
    val accentText = Color(0xFF06101F)
    val text = Color(0xFFEAF0FF)
    val subtext = Color(0xFF9AA6C7)
    val danger = Color(0xFFFF6B6B)
    val ok = Color(0xFF5BD98B)
    val warn = Color(0xFFFFC857)
    val dialog = Color(0xFF1A2142)
    val folder = Color(0xFFFFC857)
}

val LocalTv = staticCompositionLocalOf { false }

@Composable
fun AppTheme(tv: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTv provides tv) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Palette.bgTop, Palette.bgBottom)))
        ) {
            content()
        }
    }
}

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

/**
 * Base building block: a rounded panel that is focusable when it has [onClick] (touch + D-pad),
 * shows a clear focus ring for TV remotes, a pressed state, and a "selected" tint.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    tint: Color = Palette.surface,
    focusRequester: FocusRequester? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()

    val fill = when {
        !enabled -> tint.copy(alpha = tint.alpha * 0.4f)
        pressed -> Palette.accent.copy(alpha = 0.38f)
        focused -> Palette.focusFill
        selected -> Palette.accent.copy(alpha = 0.24f)
        else -> tint
    }
    val borderColor = when {
        focused -> Palette.accent
        selected -> Palette.accent.copy(alpha = 0.65f)
        else -> Palette.stroke
    }
    val borderWidth = if (focused) 2.5.dp else 1.dp

    var m = modifier
    if (focusRequester != null) m = m.focusRequester(focusRequester)
    m = m
        .clip(shape)
        .background(fill, shape)
        .border(borderWidth, borderColor, shape)
    if (onClick != null) {
        m = m.combinedClickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClick = onClick,
            onLongClick = onLongClick
        )
    }
    Box(modifier = m, content = content)
}

@Composable
fun GButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
    selected: Boolean = false,
    compact: Boolean = false,
    focusRequester: FocusRequester? = null
) {
    val tv = LocalTv.current
    val tint = when {
        primary -> Palette.accent.copy(alpha = 0.85f)
        danger -> Palette.danger.copy(alpha = 0.28f)
        else -> Palette.surfaceStrong
    }
    GlassSurface(
        modifier = modifier.heightIn(min = if (tv) 52.dp else 44.dp),
        shape = RoundedCornerShape(14.dp),
        onClick = onClick,
        enabled = enabled,
        selected = selected,
        tint = tint,
        focusRequester = focusRequester
    ) {
        Txt(
            text = label,
            size = 14.sp,
            weight = FontWeight.Medium,
            color = if (primary) Palette.accentText else Palette.text,
            align = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = if (compact) 8.dp else 16.dp, vertical = 10.dp)
        )
    }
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
        val stroke = Stroke(width = w * 0.10f, cap = StrokeCap.Round)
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
            drawPath(p, Palette.accentText, style = Stroke(width = w * 0.11f, cap = StrokeCap.Round))
        } else {
            drawCircle(Palette.subtext, radius = w / 2f - 1.5f, style = Stroke(width = 2f))
        }
    }
}

/** Icon colour by file type (cheap categorisation, enough for Phase 1). */
fun typeColor(ext: String): Color = when (ext) {
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "avif", "svg" -> Color(0xFF6BD6A5)
    "mp4", "mkv", "avi", "mov", "webm", "ts", "m4v", "3gp", "wmv" -> Color(0xFFFF8A65)
    "mp3", "flac", "wav", "ogg", "m4a", "aac", "opus" -> Color(0xFFB388FF)
    "zip", "rar", "7z", "tar", "gz", "xz", "bz2" -> Color(0xFFFFB74D)
    "apk", "xapk", "apks" -> Color(0xFF81C784)
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub" -> Color(0xFF64B5F6)
    else -> Palette.subtext
}
