package com.cfiles.app.ui.glass

import android.app.ActivityManager
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cfiles.app.ui.Palette
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight

/**
 * Glass quality. The user can switch it in Settings; the default is picked per device.
 *
 *  - Full: real backdrop blur (Android 12+) and lens refraction (Android 13+), live highlights.
 *  - Lite: frosted translucent panels, no backdrop sampling at all (cheap on any GPU).
 *  - Off : solid panels, no effects, no deformation animations (fastest).
 */
enum class GlassMode(val id: Int, val label: String, val blurb: String) {
    Full(0, "Full", "Blur + refraction + live highlights"),
    Lite(1, "Lite", "Frosted panels, no blur (fast)"),
    Off(2, "Off", "Solid panels (fastest)");

    companion object {
        fun fromId(id: Int): GlassMode? = entries.firstOrNull { it.id == id }
    }
}

object GlassSupport {
    /** Backdrop blur needs RenderEffect (Android 12 / API 31). */
    val blur: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** Lens refraction needs AGSL runtime shaders (Android 13 / API 33). */
    val refraction: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
}

/** "Full" on a device that cannot blur would only waste GPU time, so it quietly becomes "Lite". */
fun GlassMode.effective(): GlassMode =
    if (this == GlassMode.Full && !GlassSupport.blur) GlassMode.Lite else this

object GlassDefaults {
    fun isTv(context: Context): Boolean {
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        return ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    /** Phones with blur support start in Full; TVs, low-RAM devices and old Android start in Lite. */
    fun pick(context: Context): GlassMode {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = am?.isLowRamDevice == true
        return when {
            !GlassSupport.blur -> GlassMode.Lite
            lowRam -> GlassMode.Lite
            isTv(context) -> GlassMode.Lite
            else -> GlassMode.Full
        }
    }
}

/** What glass elements see through: the current quality and the surface they refract (null = none). */
@Immutable
class GlassEnv(val mode: GlassMode, val backdrop: Backdrop?) {
    val isFull: Boolean get() = mode == GlassMode.Full && backdrop != null

    fun withBackdrop(b: Backdrop?): GlassEnv = GlassEnv(mode, b)
}

val LocalGlass = staticCompositionLocalOf { GlassEnv(GlassMode.Off, null) }

/** Strength presets, from thin chrome to big sheets. */
enum class GlassLevel(
    val blur: Dp,
    val lensHeight: Dp,
    val lensAmount: Dp,
    val depth: Boolean,
    val plainHighlight: Boolean,
    val fullSurface: Color,
    val liteTop: Color,
    val liteBottom: Color
) {
    // Neutral greys on a pure black app: the "white exposure" is a light wash inside the glass so that
    // bars and buttons stay visible on top of black content (and on top of bright photos).
    Control(
        blur = 2.dp, lensHeight = 12.dp, lensAmount = 24.dp, depth = false, plainHighlight = false,
        fullSurface = Color.White.copy(alpha = 0.11f),
        liteTop = Color(0xFF2A2A2D), liteBottom = Color(0xFF1C1C1F)
    ),
    Bar(
        blur = 14.dp, lensHeight = 10.dp, lensAmount = 18.dp, depth = false, plainHighlight = false,
        fullSurface = Color.White.copy(alpha = 0.13f),
        liteTop = Color(0xFF2C2C30).copy(alpha = 0.97f), liteBottom = Color(0xFF202023).copy(alpha = 0.97f)
    ),
    Card(
        blur = 10.dp, lensHeight = 10.dp, lensAmount = 20.dp, depth = false, plainHighlight = false,
        fullSurface = Color.White.copy(alpha = 0.08f),
        liteTop = Color(0xFF1F1F22), liteBottom = Color(0xFF171719)
    ),
    Sheet(
        blur = 18.dp, lensHeight = 22.dp, lensAmount = 44.dp, depth = true, plainHighlight = true,
        fullSurface = Color(0xFF1C1C1E).copy(alpha = 0.62f),
        liteTop = Color(0xFF262629).copy(alpha = 0.985f), liteBottom = Color(0xFF1A1A1C).copy(alpha = 0.985f)
    )
}

/**
 * The one place that turns "a glass panel" into pixels, so every screen follows the quality setting.
 *
 * @param tint optional colour wash drawn over the glass, used as given (the caller chooses its alpha):
 *        near-opaque white for a primary button, a light wash for a selected one.
 * @param layerBlock scale / translation of the panel itself. Passed to the backdrop so that the blurred
 *        content stays aligned with the panel while it moves (sheets, dialogs, press effects).
 * @param exportedBackdrop makes this panel's own surface available to glass nested inside it.
 */
@Composable
fun Modifier.glassPanel(
    shape: Shape,
    level: GlassLevel = GlassLevel.Card,
    tint: Color = Color.Unspecified,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    exportedBackdrop: LayerBackdrop? = null
): Modifier {
    val env = LocalGlass.current
    val backdrop = env.backdrop
    return when {
        env.mode == GlassMode.Full && backdrop != null -> {
            val highlight: () -> Highlight? =
                if (level.plainHighlight) ({ Highlight.Plain }) else ({ Highlight.Default })
            this.drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(level.blur.toPx())
                    lens(level.lensHeight.toPx(), level.lensAmount.toPx(), depthEffect = level.depth)
                },
                highlight = highlight,
                layerBlock = layerBlock,
                exportedBackdrop = exportedBackdrop,
                onDrawSurface = {
                    drawRect(level.fullSurface)
                    if (tint.isSpecified) {
                        drawRect(tint)
                    }
                }
            )
        }

        env.mode == GlassMode.Lite -> {
            var m = this
            if (layerBlock != null) m = m.graphicsLayer(layerBlock)
            m = m.background(Brush.verticalGradient(listOf(level.liteTop, level.liteBottom)), shape)
            if (tint.isSpecified) m = m.background(tint, shape)
            m.border(
                0.75.dp,
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.06f))),
                shape
            )
        }

        else -> {
            var m = this
            if (layerBlock != null) m = m.graphicsLayer(layerBlock)
            m = m.background(Palette.panelSolid, shape)
            if (tint.isSpecified) m = m.background(tint, shape)
            m.border(1.dp, Palette.stroke, shape)
        }
    }
}

/**
 * Crisp D-pad focus indicator: soft white wash + a 2.5 dp white outline that is drawn *inside* the
 * bounds, so a parent's clip never cuts it. Touch users never see it (nothing is focused by touch).
 */
fun Modifier.focusRing(focused: Boolean, shape: Shape, width: Dp = 2.5.dp): Modifier =
    if (!focused) this else this.drawWithContent {
        drawContent()
        val w = width.toPx()
        val outline = shape.createOutline(size, layoutDirection, this)
        drawOutline(outline, Color.White.copy(alpha = 0.12f))
        inset(w / 2f) {
            val inner = shape.createOutline(this.size, layoutDirection, this)
            drawOutline(inner, Color.White, style = Stroke(w))
        }
    }
