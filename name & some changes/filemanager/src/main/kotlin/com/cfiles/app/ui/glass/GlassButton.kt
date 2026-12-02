package com.cfiles.app.ui.glass

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.lerp
import com.cfiles.app.ui.LocalTv
import com.cfiles.app.ui.Palette
import com.cfiles.app.ui.Txt
import com.kyant.shapes.Capsule
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Liquid Glass button (port of the reference LiquidButton) with:
 *  - the rubber-band "squish" + moving highlight when pressed or dragged (Full / Lite, touch),
 *  - a crisp white focus ring + gentle scale-up for D-pad / keyboard focus (always),
 *  - graceful fallback to frosted / solid panels through [glassPanel].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    selected: Boolean = false,
    shape: Shape = Capsule(),
    level: GlassLevel = GlassLevel.Control,
    focusRequester: FocusRequester? = null,
    onLongClick: (() -> Unit)? = null,
    height: Dp = Dp.Unspecified,
    minWidth: Dp = 0.dp,
    horizontalPadding: Dp = 16.dp,
    content: @Composable RowScope.() -> Unit
) {
    val env = LocalGlass.current
    val tv = LocalTv.current
    val scope = rememberCoroutineScope()
    val highlight = remember(scope) { InteractiveHighlight(animationScope = scope) }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focusScale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 380f),
        label = "focusScale"
    )

    val interactive = env.mode != GlassMode.Off && !tv && enabled
    val effectiveTint = when {
        tint.isSpecified -> tint
        selected -> Color.White.copy(alpha = 0.18f)
        else -> Color.Unspecified
    }
    val h = if (height.isSpecified) height else if (tv) 52.dp else 44.dp

    val layerBlock: GraphicsLayerScope.() -> Unit = {
        val fs = focusScale
        if (interactive) {
            val width = size.width
            val heightPx = size.height

            val progress = highlight.pressProgress
            val scale = lerp(1f, 1f + 4f.dp.toPx() / heightPx, progress)

            val maxOffset = size.minDimension
            val initialDerivative = 0.05f
            val offset = highlight.offset
            translationX = maxOffset * tanh(initialDerivative * offset.x / maxOffset)
            translationY = maxOffset * tanh(initialDerivative * offset.y / maxOffset)

            val maxDragScale = 4f.dp.toPx() / heightPx
            val offsetAngle = atan2(offset.y, offset.x)
            scaleX = fs * (scale +
                maxDragScale * abs(cos(offsetAngle) * offset.x / size.maxDimension) *
                (width / heightPx).fastCoerceAtMost(1f))
            scaleY = fs * (scale +
                maxDragScale * abs(sin(offsetAngle) * offset.y / size.maxDimension) *
                (heightPx / width).fastCoerceAtMost(1f))
        } else {
            scaleX = fs
            scaleY = fs
        }
    }

    Row(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .alpha(if (enabled) 1f else 0.42f)
            .glassPanel(shape, level, effectiveTint, layerBlock)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .then(
                if (interactive) Modifier.then(highlight.modifier).then(highlight.gestureModifier)
                else if (pressed) Modifier.background(Color.White.copy(alpha = 0.14f), shape)
                else Modifier
            )
            .focusRing(focused, shape)
            .height(h)
            .defaultMinSize(minWidth = minWidth)
            .padding(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/**
 * Text button. [primary] = white pill with black text (the one call-to-action of a dialog),
 * [danger] = red text on neutral glass, [selected] = highlighted choice.
 */
@Composable
fun GlassTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
    selected: Boolean = false,
    focusRequester: FocusRequester? = null,
    onLongClick: (() -> Unit)? = null,
    compact: Boolean = false
) {
    val tint = if (primary) Color.White.copy(alpha = 0.95f) else Color.Unspecified
    val labelColor = when {
        primary -> Palette.onAccent
        danger -> Palette.danger
        else -> Palette.text
    }
    GlassButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        tint = tint,
        selected = selected,
        focusRequester = focusRequester,
        onLongClick = onLongClick,
        horizontalPadding = if (compact) 12.dp else 18.dp
    ) {
        Txt(
            text = label,
            size = 15.sp,
            weight = FontWeight.Medium,
            color = labelColor,
            maxLines = 1
        )
    }
}

/** Round glass button that holds one icon. */
@Composable
fun GlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    selected: Boolean = false,
    focusRequester: FocusRequester? = null,
    icon: @Composable () -> Unit
) {
    val tv = LocalTv.current
    val size = if (tv) 52.dp else 44.dp
    GlassButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        tint = tint,
        selected = selected,
        focusRequester = focusRequester,
        height = size,
        minWidth = size,
        horizontalPadding = 0.dp
    ) {
        icon()
    }
}
