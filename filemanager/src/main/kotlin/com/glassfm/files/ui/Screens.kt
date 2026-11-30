package com.glassfm.files.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassfm.files.fs.Location
import com.glassfm.files.transfer.Notifications
import com.glassfm.files.ui.glass.AuroraBackground
import com.glassfm.files.ui.glass.GlassButton
import com.glassfm.files.ui.glass.GlassContainer
import com.glassfm.files.ui.glass.GlassEnv
import com.glassfm.files.ui.glass.GlassIconButton
import com.glassfm.files.ui.glass.GlassLevel
import com.glassfm.files.ui.glass.GlassMode
import com.glassfm.files.ui.glass.GlassTab
import com.glassfm.files.ui.glass.GlassTabs
import com.glassfm.files.ui.glass.GlassTextButton
import com.glassfm.files.ui.glass.LocalGlass
import com.glassfm.files.ui.glass.effective
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule

/** Top-level destinations (phone: floating tab bar, TV: side rail). */
enum class Dest(val label: String) {
    Storage("Storage"),
    Files("Files"),
    Transfers("Transfers"),
    Settings("Settings")
}

private fun destOf(st: BrowserState): Dest = when (st.dialog) {
    DialogState.Transfers -> Dest.Transfers
    DialogState.Settings -> Dest.Settings
    else -> if (st.trail.isEmpty()) Dest.Storage else Dest.Files
}

/** Idempotent: the liquid tab bar may report the same selection more than once. */
private fun BrowserController.go(d: Dest) {
    val sheetOpen = state.dialog == DialogState.Transfers || state.dialog == DialogState.Settings
    when (d) {
        Dest.Storage -> {
            if (sheetOpen) dismissDialog()
            if (state.trail.isNotEmpty()) goHome()
        }

        Dest.Files -> {
            if (sheetOpen) dismissDialog()
            if (state.trail.isEmpty()) state.roots.firstOrNull()?.let { openRoot(it) }
        }

        Dest.Transfers -> if (state.dialog != DialogState.Transfers) showTransfers()
        Dest.Settings -> if (state.dialog != DialogState.Settings) showSettings()
    }
}

private fun pathLabel(trail: List<Location>): String {
    val last = trail.lastOrNull() ?: return ""
    return when (last) {
        is Location.Fs -> last.path
        is Location.Saf -> trail.joinToString(" / ") { it.displayName }
    }
}

private const val TV_RAIL_WIDTH_DP = 252
private const val TV_SAFE_H_DP = 48
private const val TV_SAFE_V_DP = 27

// ------------------------------------------------------------------------------------ root

/**
 * Liquid Glass shell, one codebase for phone and TV.
 *
 * Layers, bottom to top:
 *  1. aurora wallpaper (its own backdrop: cards that sit inside the list refract it)
 *  2. the list (Home / folder), recorded together with the wallpaper into a second backdrop
 *  3. glass chrome floating over the list (phone: top bar + tab bar + action pill, TV: rail + bars) -
 *     it refracts layer 2, so content visibly blurs and bends underneath it while scrolling
 *  4. sheets / dialogs with a scrim
 */
@Composable
fun FileManagerRoot(controller: BrowserController, actions: HostActions, tv: Boolean) {
    val st = controller.state

    // Back: dialog -> leave selection -> go up a folder -> Home -> (not handled) close the app.
    BackHandler(enabled = controller.canGoBack) { controller.onBack() }

    val mode = st.glassMode.effective()
    val full = mode == GlassMode.Full
    val bgBackdrop = rememberLayerBackdrop()
    val contentBackdrop = rememberLayerBackdrop()
    val chromeEnv = remember(mode, contentBackdrop) { GlassEnv(mode, if (full) contentBackdrop else null) }
    val inlineEnv = remember(mode, bgBackdrop) { GlassEnv(mode, if (full) bgBackdrop else null) }
    val overlayOpen = st.dialog != null
    val showBar = st.trail.isNotEmpty() && (st.selecting || st.clipboard != null)

    val density = LocalDensity.current
    // Heights of the floating chrome, measured after the first layout. Until then use a sensible guess so
    // the list does not jump on the first frame.
    val statusTop = WindowInsets.statusBars.getTop(density)
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    var topPx by remember { mutableIntStateOf(statusTop + with(density) { 68.dp.roundToPx() }) }
    var bottomPx by remember { mutableIntStateOf(navBottom + with(density) { 84.dp.roundToPx() }) }
    val topDp = with(density) { topPx.toDp() }
    val bottomTarget: Dp = if (tv && !showBar) TV_SAFE_V_DP.dp else with(density) { bottomPx.toDp() }
    val bottomDp by animateDpAsState(
        targetValue = bottomTarget,
        animationSpec = spring(dampingRatio = 1f, stiffness = 400f),
        label = "bottomInset"
    )
    val pad = if (tv) {
        PaddingValues(
            start = (TV_SAFE_H_DP + TV_RAIL_WIDTH_DP + 24).dp,
            end = TV_SAFE_H_DP.dp,
            top = topDp + 4.dp,
            bottom = bottomDp + 12.dp
        )
    } else {
        PaddingValues(start = 14.dp, end = 14.dp, top = topDp + 6.dp, bottom = bottomDp + 12.dp)
    }

    CompositionLocalProvider(LocalTv provides tv, LocalGlass provides chromeEnv) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Palette.bgBase)
                .onPreviewKeyEvent { e ->
                    // TV remote "Menu" key: open / close Settings.
                    if (e.type == KeyEventType.KeyUp && e.key == Key.Menu) {
                        when (controller.state.dialog) {
                            null -> controller.showSettings()
                            DialogState.Settings -> controller.dismissDialog()
                            else -> Unit
                        }
                        true
                    } else {
                        false
                    }
                }
        ) {
            // Everything below the overlay layer: not focusable while a dialog / sheet is open.
            Box(Modifier.fillMaxSize().focusProperties { canFocus = !overlayOpen }) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(if (full) Modifier.layerBackdrop(contentBackdrop) else Modifier)
                ) {
                    AuroraBackground(
                        mode,
                        Modifier
                            .fillMaxSize()
                            .then(if (full) Modifier.layerBackdrop(bgBackdrop) else Modifier)
                    )
                    CompositionLocalProvider(LocalGlass provides inlineEnv) {
                        if (st.trail.isEmpty()) {
                            HomeContent(controller, st, actions, pad, overlayOpen)
                        } else {
                            BrowserContent(controller, st, pad, overlayOpen)
                        }
                    }
                }

                if (tv) {
                    TvChrome(controller, st, showBar, bottomDp, { topPx = it }, { bottomPx = it })
                } else {
                    PhoneChrome(controller, st, showBar, bottomDp, { topPx = it }, { bottomPx = it })
                }
            }
            OverlayHost(controller, st)
        }
    }
}

// ------------------------------------------------------------------------------------ shared pieces

@Composable
private fun TitlePill(st: BrowserState, modifier: Modifier = Modifier) {
    val cur = st.current
    GlassContainer(modifier, shape = Capsule(), level = GlassLevel.Bar) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Txt(cur?.displayName ?: "Glass Files", size = 18.sp, weight = FontWeight.SemiBold)
            Txt(
                text = if (cur == null) "Choose a storage" else pathLabel(st.trail),
                size = 11.sp,
                color = Palette.subtext
            )
        }
    }
}

@Composable
private fun DestIcon(d: Dest) {
    when (d) {
        Dest.Storage -> DriveIcon(size = 26.dp, color = Palette.text)
        Dest.Files -> FolderIcon(size = 26.dp, color = Palette.text)
        Dest.Transfers -> TransferIcon(size = 26.dp, color = Palette.text)
        Dest.Settings -> GearIcon(size = 26.dp, color = Palette.text)
    }
}

private class TransferSummary(val total: Int, val fraction: Float, val label: String)

@Composable
private fun transferSummary(c: BrowserController): TransferSummary {
    val jobs by c.jobs.collectAsState()
    return remember(jobs) {
        val active = jobs.filter { !it.status.isTerminal }
        val done = active.sumOf { it.bytesDone }
        val total = active.sumOf { it.bytesTotal }
        val fraction = if (total > 0L) (done.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
        val label = when {
            jobs.isEmpty() -> ""
            active.isEmpty() -> "Transfers finished - tap to review"
            active.size == 1 -> Notifications.statusLine(active[0])
            else -> "${active.size} transfers - ${(fraction * 100).toInt()}%"
        }
        TransferSummary(jobs.size, if (active.isEmpty()) 1f else fraction, label)
    }
}

/** Copy / Move / Paste / ... Everything that acts on the selection or the clipboard. */
@Composable
private fun ActionButtons(c: BrowserController, st: BrowserState) {
    val sel = st.selected.size
    st.clipboard?.let { cb ->
        val verb = if (cb.kind.id == 1) "move" else "copy"
        GlassTextButton("Paste here (${cb.entries.size}, $verb)", onClick = { c.paste() }, primary = true, compact = true)
        GlassTextButton("Clear", onClick = { c.clearClipboard() }, compact = true)
    }
    if (st.selecting) {
        Txt("$sel selected", size = 13.sp, color = Palette.subtext, modifier = Modifier.padding(horizontal = 6.dp))
        GlassTextButton("Copy", onClick = { c.copySelected() }, enabled = sel > 0, compact = true)
        GlassTextButton("Move", onClick = { c.moveSelected() }, enabled = sel > 0, compact = true)
        GlassTextButton("Rename", onClick = { c.showRename() }, enabled = sel == 1, compact = true)
        GlassTextButton("Delete", onClick = { c.showDelete() }, enabled = sel > 0, danger = true, compact = true)
        GlassTextButton("Details", onClick = { c.showDetails() }, enabled = sel == 1, compact = true)
        GlassTextButton("Select all", onClick = { c.selectAll() }, compact = true)
        GlassTextButton("Cancel", onClick = { c.clearSelection() }, compact = true)
    }
}

@Composable
private fun ActionPill(c: BrowserController, st: BrowserState, modifier: Modifier = Modifier) {
    GlassContainer(modifier.fillMaxWidth(), shape = Capsule(), level = GlassLevel.Bar) {
        Row(
            Modifier
                .horizontalScroll(rememberScrollState())
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ActionButtons(c, st)
        }
    }
}

@Composable
private fun ToastHost(message: String?, modifier: Modifier) {
    // Keep the last text while the toast fades out.
    val last = remember { arrayOf("") }
    if (message != null) last[0] = message
    AnimatedVisibility(
        visible = message != null,
        modifier = modifier,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 }
    ) {
        GlassContainer(
            Modifier
                .padding(horizontal = 24.dp)
                .widthIn(max = 560.dp),
            shape = RoundedCornerShape(24.dp),
            level = GlassLevel.Bar
        ) {
            Txt(
                last[0],
                maxLines = 3,
                size = 14.sp,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
            )
        }
    }
}

// ------------------------------------------------------------------------------------ phone

@Composable
private fun BoxScope.PhoneChrome(
    c: BrowserController,
    st: BrowserState,
    showBar: Boolean,
    bottomDp: Dp,
    onTop: (Int) -> Unit,
    onBottom: (Int) -> Unit
) {
    val summary = transferSummary(c)

    // Top: back / title / select, three separate glass pieces.
    Row(
        Modifier
            .align(Alignment.TopCenter)
            .onSizeChanged { onTop(it.height) }
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (st.selecting || st.trail.isNotEmpty()) {
            GlassIconButton(onClick = { c.onBack() }) { BackArrow() }
        }
        TitlePill(st, Modifier.weight(1f))
        if (st.trail.isNotEmpty()) {
            GlassTextButton(
                label = if (st.selecting) "Done" else "Select",
                onClick = { if (st.selecting) c.clearSelection() else c.beginSelect() },
                selected = st.selecting,
                compact = true
            )
        }
    }

    // Bottom: transfer pill, action pill, tab bar.
    Column(
        Modifier
            .align(Alignment.BottomCenter)
            .onSizeChanged { onBottom(it.height) }
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (summary.total > 0 && st.dialog != DialogState.Transfers) {
            GlassButton(
                onClick = { c.showTransfers() },
                modifier = Modifier.fillMaxWidth(),
                level = GlassLevel.Bar,
                height = 48.dp
            ) {
                ProgressRing(summary.fraction, size = 24.dp)
                Txt(summary.label, size = 14.sp)
            }
        }
        AnimatedVisibility(
            visible = showBar,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            ActionPill(c, st)
        }
        GlassTabs(
            selectedTabIndex = { destOf(c.state).ordinal },
            onTabSelected = { c.go(Dest.entries[it]) },
            tabsCount = Dest.entries.size,
            modifier = Modifier.fillMaxWidth()
        ) {
            for (d in Dest.entries) {
                GlassTab(onClick = { c.go(d) }) {
                    DestIcon(d)
                    Txt(d.label, size = 11.sp, weight = FontWeight.Medium)
                }
            }
        }
    }

    ToastHost(st.message, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomDp + 4.dp))
}

// ------------------------------------------------------------------------------------ TV

@Composable
private fun BoxScope.TvChrome(
    c: BrowserController,
    st: BrowserState,
    showBar: Boolean,
    bottomDp: Dp,
    onTop: (Int) -> Unit,
    onBottom: (Int) -> Unit
) {
    val summary = transferSummary(c)
    val current = destOf(st)

    // Left rail
    GlassContainer(
        Modifier
            .align(Alignment.CenterStart)
            .padding(start = TV_SAFE_H_DP.dp, top = TV_SAFE_V_DP.dp, bottom = TV_SAFE_V_DP.dp)
            .width(TV_RAIL_WIDTH_DP.dp)
            .fillMaxHeight(),
        shape = RoundedCornerShape(32.dp),
        level = GlassLevel.Bar
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Txt(
                "Glass Files",
                size = 20.sp,
                weight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 10.dp)
            )
            for (d in Dest.entries) {
                GlassButton(
                    onClick = { c.go(d) },
                    modifier = Modifier.fillMaxWidth(),
                    selected = current == d,
                    shape = RoundedCornerShape(22.dp),
                    height = 56.dp,
                    horizontalPadding = 16.dp
                ) {
                    DestIcon(d)
                    Txt(d.label, size = 16.sp, weight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    if (d == Dest.Transfers && summary.total > 0) {
                        ProgressRing(summary.fraction, size = 22.dp)
                    }
                }
            }
        }
    }

    // Top bar
    Row(
        Modifier
            .align(Alignment.TopStart)
            .onSizeChanged { onTop(it.height) }
            .padding(
                start = (TV_SAFE_H_DP + TV_RAIL_WIDTH_DP + 24).dp,
                end = TV_SAFE_H_DP.dp,
                top = TV_SAFE_V_DP.dp,
                bottom = 8.dp
            )
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (st.selecting || st.trail.isNotEmpty()) {
            GlassIconButton(onClick = { c.onBack() }) { BackArrow() }
        }
        TitlePill(st, Modifier.weight(1f))
        if (st.trail.isNotEmpty()) {
            GlassTextButton(
                label = if (st.selecting) "Done" else "Select",
                onClick = { if (st.selecting) c.clearSelection() else c.beginSelect() },
                selected = st.selecting,
                compact = true
            )
            GlassTextButton("New folder", onClick = { c.showNewFolder() }, compact = true)
            GlassTextButton("Sort: ${st.sort.label}", onClick = { c.setSort(st.sort.next()) }, compact = true)
            GlassTextButton(
                if (st.ascending) "Ascending" else "Descending",
                onClick = { c.setAscending(!st.ascending) },
                compact = true
            )
        }
    }

    // Bottom action bar: only while something is selected or waiting to be pasted.
    if (showBar) {
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .onSizeChanged { onBottom(it.height) }
                .padding(
                    start = (TV_SAFE_H_DP + TV_RAIL_WIDTH_DP + 24).dp,
                    end = TV_SAFE_H_DP.dp,
                    top = 8.dp,
                    bottom = TV_SAFE_V_DP.dp
                )
                .fillMaxWidth()
        ) {
            ActionPill(c, st)
        }
    }

    ToastHost(st.message, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomDp + 4.dp))
}
