package com.glassfm.files.ui.glass

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

/**
 * A glass panel that may contain other glass (buttons, toggles). It publishes its own surface to its
 * children, so a button inside the panel refracts the panel instead of showing the sharp UI behind it.
 */
@Composable
fun GlassContainer(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    level: GlassLevel = GlassLevel.Bar,
    tint: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit
) {
    val env = LocalGlass.current
    val exported = rememberLayerBackdrop()
    val inner = remember(env, exported) { if (env.isFull) env.withBackdrop(exported) else env }
    Box(
        modifier.glassPanel(
            shape = shape,
            level = level,
            tint = tint,
            exportedBackdrop = if (env.isFull) exported else null
        )
    ) {
        CompositionLocalProvider(LocalGlass provides inner) {
            content()
        }
    }
}

/**
 * A big tappable glass card (storage volumes): springy press, D-pad focus ring + gentle scale-up.
 */
@Composable
fun GlassCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    focusRequester: FocusRequester? = null,
    tint: Color = Color.Unspecified,
    content: @Composable BoxScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else if (focused) 1.04f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 420f),
        label = "cardScale"
    )
    Box(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .glassPanel(
                shape = shape,
                level = GlassLevel.Card,
                tint = tint,
                layerBlock = {
                    scaleX = scale
                    scaleY = scale
                }
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .focusRing(focused, shape),
        content = content
    )
}
