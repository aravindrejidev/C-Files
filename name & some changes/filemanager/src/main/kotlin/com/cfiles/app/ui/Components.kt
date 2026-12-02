package com.cfiles.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cfiles.app.ui.glass.GlassIconButton
import com.cfiles.app.ui.glass.GlassToggle
import com.cfiles.app.ui.glass.focusRing

// Small building blocks shared by Home, Settings, Search and Gallery. Everything here is solid (no
// backdrop sampling) and monochrome: glass is kept for the navigation pill, top buttons, sheets and toasts.

/**
 * A clickable row with the app's press feedback and D-pad focus ring. Used for list rows, settings rows,
 * segments and buttons, so all of them behave the same with touch, keyboard and remote.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Tappable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    fill: Color = Color.Transparent,
    pressedFill: Color = Palette.rowFillPressed,
    borderColor: Color = Color.Transparent,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(12.dp),
    content: @Composable RowScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .then(if (onFocused != null) Modifier.onFocusChanged { if (it.isFocused) onFocused() } else Modifier)
            .clip(shape)
            .background(if (pressed && enabled) pressedFill else fill, shape)
            .then(if (borderColor != Color.Transparent) Modifier.border(1.dp, borderColor, shape) else Modifier)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .focusRing(focused, shape)
            .padding(padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = horizontalArrangement,
        content = content
    )
}

/** Rounded solid group: Settings sections, storage cards. Rows inside are separated by [PanelDivider]. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.surface, shape)
            .border(1.dp, Palette.hairline, shape),
        content = content
    )
}

@Composable
fun PanelDivider(indent: Dp = 66.dp) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = indent)
            .height(1.dp)
            .background(Palette.hairline)
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Txt(
        text.uppercase(),
        size = 12.sp,
        weight = FontWeight.SemiBold,
        color = Palette.subtext,
        modifier = modifier.padding(start = 6.dp, top = 10.dp, bottom = 2.dp)
    )
}

/** Small solid pill button (progress strip, empty states). The one glass-free button of the app. */
@Composable
fun QuietButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null
) {
    val tv = LocalTv.current
    Tappable(
        onClick = onClick,
        modifier = modifier
            .height(if (tv) 44.dp else 38.dp)
            .alpha(if (enabled) 1f else 0.4f),
        shape = RoundedCornerShape(percent = 50),
        fill = if (primary) Color.White else Palette.surfaceHigh,
        pressedFill = if (primary) Color(0xFFD1D1D6) else Palette.track,
        borderColor = if (primary) Color.Transparent else Palette.hairline,
        enabled = enabled,
        focusRequester = focusRequester,
        padding = PaddingValues(horizontal = 18.dp),
        horizontalArrangement = Arrangement.Center
    ) {
        Txt(
            label,
            size = 14.sp,
            weight = FontWeight.Medium,
            color = when {
                primary -> Palette.onAccent
                danger -> Palette.danger
                else -> Palette.text
            }
        )
    }
}

/** Segmented control: one row of mutually exclusive choices (quality, sort key, chunk size ...). */
@Composable
fun <T> Segmented(
    options: List<Pair<String, T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null
) {
    val tv = LocalTv.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.track, shape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for ((label, value) in options) {
            val isSelected = value == selected
            Tappable(
                onClick = { onSelect(value) },
                modifier = Modifier
                    .weight(1f)
                    .height(if (tv) 44.dp else 36.dp),
                shape = RoundedCornerShape(10.dp),
                fill = if (isSelected) Palette.segmentSelected else Color.Transparent,
                pressedFill = if (isSelected) Palette.segmentSelected else Palette.surfaceHigh,
                focusRequester = if (isSelected) focusRequester else null,
                horizontalArrangement = Arrangement.Center
            ) {
                Txt(
                    label,
                    size = 13.sp,
                    weight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isSelected) Palette.text else Palette.subtext,
                    align = TextAlign.Center
                )
            }
        }
    }
}

/** Title row of a full-screen page: round glass back button, title, optional actions on the right. */
@Composable
fun PageHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backFocus: FocusRequester? = null,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GlassIconButton(onClick = onBack, focusRequester = backFocus) { BackArrow() }
        Txt(title, size = 22.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
private fun RowScope.ToggleBody(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit, display: Boolean) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Txt(title, size = 16.sp)
        if (hint != null) Txt(hint, size = 12.sp, color = Palette.subtext, maxLines = 3)
    }
    GlassToggle(selected = { checked }, onSelect = onChange, interactive = !display)
}

/**
 * Title + switch. On touch the liquid switch itself is draggable / tappable; on TV the whole row is the
 * focusable, clickable target and the switch only mirrors the state.
 */
@Composable
fun ToggleRow(
    title: String,
    hint: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null
) {
    val tv = LocalTv.current
    val pad = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    if (tv) {
        Tappable(
            onClick = { onChange(!checked) },
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            focusRequester = focusRequester,
            padding = pad,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ToggleBody(title, hint, checked, onChange, display = true)
        }
    } else {
        Row(
            modifier
                .fillMaxWidth()
                .padding(pad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ToggleBody(title, hint, checked, onChange, display = false)
        }
    }
}

/** Thin white progress bar on a dark track. The fill chases the real value with a spring. */
@Composable
fun ThinProgress(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    val f by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 1f, stiffness = 300f),
        label = "progress"
    )
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(Palette.track)
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(f)
                .clip(shape)
                .background(Color.White)
        )
    }
}

/** Centered "nothing here" / "permission needed" block. */
@Composable
fun EmptyState(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionFocus: FocusRequester? = null
) {
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            IconTile(size = 64.dp, corner = 20.dp) { icon() }
            Spacer(Modifier.height(16.dp))
        }
        Txt(title, size = 17.sp, weight = FontWeight.SemiBold, align = TextAlign.Center, maxLines = 2)
        if (subtitle != null) {
            Spacer(Modifier.height(6.dp))
            Txt(
                subtitle,
                size = 13.sp,
                color = Palette.subtext,
                align = TextAlign.Center,
                maxLines = 5,
                modifier = Modifier.widthIn(max = 320.dp)
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(18.dp))
            QuietButton(actionLabel, onClick = onAction, primary = true, focusRequester = actionFocus)
        }
    }
}

/** Plays a short fade + slide when a full-screen page enters the composition. */
@Composable
fun ScreenEnter(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = visible,
        modifier = modifier,
        enter = fadeIn(tween(160)) + slideInVertically(tween(220)) { it / 14 },
        exit = ExitTransition.None
    ) {
        content()
    }
}

/**
 * Safe-area padding of a full-screen page: system bars on phones, the 48 x 27 dp TV overscan margin on TV.
 */
@Composable
fun Modifier.pageInsets(): Modifier =
    if (LocalTv.current) {
        this.padding(horizontal = 48.dp, vertical = 27.dp)
    } else {
        this.statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)
    }
