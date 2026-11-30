package com.glassfm.files.ui.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.glassfm.files.ui.Palette

/**
 * The wallpaper that every glass panel refracts: deep navy with a few soft colour blobs. Glass needs
 * colour variation behind it to look like glass. It is static on purpose: the backdrop is recorded once
 * and re-used, so a still background costs the GPU nothing while the UI is idle.
 *
 * "Off" mode paints a flat colour instead.
 */
@Composable
fun AuroraBackground(mode: GlassMode, modifier: Modifier = Modifier) {
    Box(
        modifier.drawBehind {
            if (mode == GlassMode.Off) {
                drawRect(Palette.bgBase)
            } else {
                drawRect(
                    Brush.verticalGradient(
                        listOf(Color(0xFF060A16), Color(0xFF0C1330), Color(0xFF080C1E))
                    )
                )
                val s = size.maxDimension
                blob(Offset(size.width * 0.12f, size.height * 0.10f), s * 0.52f, Color(0xFF2F6BFF), 0.60f)
                blob(Offset(size.width * 0.92f, size.height * 0.26f), s * 0.46f, Color(0xFF8A4DFF), 0.50f)
                blob(Offset(size.width * 0.20f, size.height * 0.62f), s * 0.42f, Color(0xFF14C8B8), 0.34f)
                blob(Offset(size.width * 0.86f, size.height * 0.86f), s * 0.50f, Color(0xFFFF4FA3), 0.34f)
                blob(Offset(size.width * 0.50f, size.height * 0.45f), s * 0.34f, Color(0xFF3FA9FF), 0.22f)
            }
        }
    )
}

private fun DrawScope.blob(center: Offset, radius: Float, color: Color, alpha: Float) {
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.copy(alpha = alpha), Color.Transparent),
            center = center,
            radius = radius
        ),
        radius = radius,
        center = center
    )
}
