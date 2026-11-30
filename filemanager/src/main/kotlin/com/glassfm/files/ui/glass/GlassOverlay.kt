package com.glassfm.files.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule

/**
 * Keeps [content] on screen while it animates out: when [target] becomes null the last value stays
 * composed until the exit spring has finished. [content] receives the entrance progress
 * (0 = hidden, ~1 = shown, may overshoot slightly) as a lambda so that reading it only invalidates
 * drawing, never composition.
 */
@Composable
fun <T : Any> OverlayTransition(
    target: T?,
    content: @Composable (value: T, progress: () -> Float) -> Unit
) {
    var shown by remember { mutableStateOf<T?>(null) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(target) {
        if (target != null) {
            shown = target
            progress.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 380f))
        } else if (shown != null) {
            progress.animateTo(0f, spring(dampingRatio = 1f, stiffness = 560f))
            shown = null
        }
    }
    val value = shown ?: return
    content(value) { progress.value }
}

/** Dark veil behind a sheet / dialog. Taps dismiss. Not focusable, so a TV remote never lands here. */
@Composable
fun GlassScrim(progress: () -> Float, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxSize()
            .drawBehind { drawRect(Color.Black.copy(alpha = 0.5f * progress().coerceIn(0f, 1f))) }
            .pointerInput(Unit) { detectTapGestures { onDismiss() } }
    )
}

/**
 * Phone bottom sheet: glass, springs up from the bottom, drag the grabber (or fling) down to close.
 * Inside the sheet, glass controls refract the sheet itself ([exportedBackdrop]).
 */
@Composable
fun GlassSheet(
    progress: () -> Float,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    var dragPx by remember { mutableFloatStateOf(0f) }
    var heightPx by remember { mutableFloatStateOf(0f) }
    val dragState = rememberDraggableState { delta -> dragPx = (dragPx + delta).coerceAtLeast(0f) }
    val sheetBackdrop = rememberLayerBackdrop()
    val env = LocalGlass.current
    val innerEnv = remember(env, sheetBackdrop) {
        if (env.isFull) env.withBackdrop(sheetBackdrop) else env
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val maxSheetHeight = maxHeight * 0.92f
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .glassPanel(
                    shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                    level = GlassLevel.Sheet,
                    layerBlock = {
                        translationY = (1f - progress()) * size.height + dragPx
                    },
                    exportedBackdrop = if (env.isFull) sheetBackdrop else null
                )
                .onSizeChanged { heightPx = it.height.toFloat() }
                .pointerInput(Unit) { detectTapGestures { } }
                .heightIn(max = maxSheetHeight)
                .navigationBarsPadding()
        ) {
            CompositionLocalProvider(LocalGlass provides innerEnv) {
                // Grabber: the only draggable zone, so scrolling the content never moves the sheet.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .draggable(
                            state = dragState,
                            orientation = Orientation.Vertical,
                            onDragStopped = { velocity ->
                                if (dragPx > heightPx * 0.25f || velocity > 1400f) {
                                    onDismiss()
                                } else {
                                    animate(
                                        initialValue = dragPx,
                                        targetValue = 0f,
                                        animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f)
                                    ) { v, _ -> dragPx = v }
                                }
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier
                            .size(40.dp, 5.dp)
                            .clip(Capsule())
                            .background(Color.White.copy(alpha = 0.45f))
                    )
                }
                Column(
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = content
                )
            }
        }
    }
}

/** Centered glass dialog (phone prompts / confirmations, and every panel on TV). Springs in with a slight overshoot. */
@Composable
fun GlassDialog(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 560.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val sheetBackdrop = rememberLayerBackdrop()
    val env = LocalGlass.current
    val innerEnv = remember(env, sheetBackdrop) {
        if (env.isFull) env.withBackdrop(sheetBackdrop) else env
    }
    Box(
        modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .glassPanel(
                    shape = RoundedCornerShape(32.dp),
                    level = GlassLevel.Sheet,
                    layerBlock = {
                        val p = progress()
                        val s = lerp(0.88f, 1f, p)
                        scaleX = s
                        scaleY = s
                        alpha = p.coerceIn(0f, 1f)
                    },
                    exportedBackdrop = if (env.isFull) sheetBackdrop else null
                )
                .pointerInput(Unit) { detectTapGestures { } }
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            CompositionLocalProvider(LocalGlass provides innerEnv) {
                content()
            }
        }
    }
}
