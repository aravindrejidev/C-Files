package com.cfiles.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.cfiles.app.core.JobStatus
import com.cfiles.app.fs.Location
import com.cfiles.app.transfer.Notifications
import com.cfiles.app.ui.glass.AppBackground
import com.cfiles.app.ui.glass.GlassButton
import com.cfiles.app.ui.glass.GlassContainer
import com.cfiles.app.ui.glass.GlassEnv
import com.cfiles.app.ui.glass.GlassIconButton
import com.cfiles.app.ui.glass.GlassLevel
import com.cfiles.app.ui.glass.GlassMode
import com.cfiles.app.ui.glass.GlassTab
import com.cfiles.app.ui.glass.GlassTabs
import com.cfiles.app.ui.glass.GlassTextButton
import com.cfiles.app.ui.glass.LocalGlass
import com.cfiles.app.ui.glass.effective
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

private const val TV_RAIL_WIDTH_DP = 232
private const val TV_SAFE_H_DP = 48
private const val TV_SAFE_V_DP = 27

// Bottom navigation: a small pill in the middle, wide enough for two icon + label tabs.
private const val NAV_PILL_WIDTH_DP = 212
private const val NAV_PILL_HEIGHT_DP = 58

private fun pathLabel(trail: List<Location>): String {
    val last = trail.lastOrNull() ?: return ""
    return when (last) {
        is Location.Fs -> last.path
        is Location.Saf -> trail.joinToString(" / ") { it.displayName }
    }
}

// ------------------------------------------------------------------------------------ root

/**
 * C-Files shell, one codebase for phone and TV.
 *
 * Layers, bottom to top:
 *  1. pure black background (its own backdrop: toggles and buttons on the full-screen pages refract it)
 *  2. the content: Home (storage), a folder, or the Gallery - recorded into a second backdrop
 *  3. chrome floating over the content: top bar with Search / Settings, the small Home | Gallery pill,
 *     the selection action bar and the progress strip (TV: a left rail instead of the pill)
 *  4. full-screen pages: Settings and Search
 *  5. dialogs and sheets with a scrim, and the toast
 */
@Composable
fun FileManagerRoot(controller: BrowserController, actions: HostActions, tv: Boolean) {
    val st = controller.state

    // Back: dialog -> search -> settings -> selection -> gallery tab -> up a folder -> not handled (close).
    BackHandler(enabled = controller.canGoBack) { controller.onBack() }

    val mode = st.glassMode.effective()
    val full = mode == GlassMode.Full
    val bgBackdrop = rememberLayerBackdrop()
    val contentBackdrop = rememberLayerBackdrop()
    val chromeEnv = remember(mode, contentBackdrop) { GlassEnv(mode, if (full) contentBackdrop else null) }
    val inlineEnv = remember(mode, bgBackdrop) { GlassEnv(mode, if (full) bgBackdrop else null) }
    val overlayOpen = st.dialog != null
    val pageOpen = st.settings != null || st.search != null
    val showBar = st.inFolder && (st.selecting || st.clipboard != null)

    // Only the yes/no is read here, so progress updates (10 per second) do not recompose the whole screen.
    val jobsState = controller.jobs.collectAsState()
    val hasActive by remember { derivedStateOf { jobsState.value.any { !it.status.isTerminal } } }

    val density = LocalDensity.current
    // Heights of the floating chrome, measured after the first layout. Until then use a sensible guess so
    // the list does not jump on the first frame.
    val statusTop = WindowInsets.statusBars.getTop(density)
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    var topPx by remember { mutableIntStateOf(statusTop + with(density) { 66.dp.roundToPx() }) }
    var bottomPx by remember { mutableIntStateOf(navBottom + with(density) { 82.dp.roundToPx() }) }
    val topDp = with(density) { topPx.toDp() }
    val bottomTarget: Dp = if (tv && !showBar && !hasActive) TV_SAFE_V_DP.dp else with(density) { bottomPx.toDp() }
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
        PaddingValues(start = 16.dp, end = 16.dp, top = topDp + 4.dp, bottom = bottomDp + 12.dp)
    }

    CompositionLocalProvider(LocalTv provides tv, LocalGlass provides chromeEnv) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Palette.bgBase)
                .onPreviewKeyEvent { e ->
                    // TV remote "Menu" key: open / close Settings.
                    if (e.type == KeyEventType.KeyUp && e.key == Key.Menu) {
                        if (controller.state.dialog == null) {
                            if (controller.state.settings == null) controller.openSettings() else controller.closeSettings()
                        }
                        true
                    } else {
                        false
                    }
                }
        ) {
            // Everything below the pages: not focusable while a page, dialog or sheet is open.
            Box(Modifier.fillMaxSize().focusProperties { canFocus = !overlayOpen && !pageOpen }) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(if (full) Modifier.layerBackdrop(contentBackdrop) else Modifier)
                ) {
                    AppBackground(
                        Modifier
                            .fillMaxSize()
                            .then(if (full) Modifier.layerBackdrop(bgBackdrop) else Modifier)
                    )
                    CompositionLocalProvider(LocalGlass provides inlineEnv) {
                        val blocked = overlayOpen || pageOpen
                        when {
                            st.dest == Dest.Gallery -> GalleryContent(controller, st, actions, pad, blocked)
                            st.trail.isEmpty() -> HomeContent(controller, st, actions, pad, blocked)
                            else -> BrowserContent(controller, st, pad, blocked)
                        }
                    }
                }

                // Black fade under the top bar so rows do not run through the title while scrolling.
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(topDp + 14.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black,
                                0.72f to Color.Black,
                                1f to Color.Transparent
                            )
                        )
                )

                if (tv) {
                    TvChrome(controller, st, showBar, { topPx = it }, { bottomPx = it })
                } else {
                    PhoneChrome(controller, st, showBar, { topPx = it }, { bottomPx = it })
                }
            }

            if (st.settings != null) {
                PageHost(inlineEnv, overlayOpen) { SettingsScreen(controller, st, actions) }
            }
            val search = st.search
            if (search != null) {
                PageHost(inlineEnv, overlayOpen) { SearchScreen(controller, st, search) }
            }

            OverlayHost(controller, st)

            CompositionLocalProvider(LocalGlass provides (if (pageOpen) inlineEnv else chromeEnv)) {
                ToastHost(
                    st.message,
                    Modifier
                        .align(Alignment.BottomCenter)
                        .then(
                            if (pageOpen) Modifier.navigationBarsPadding().padding(bottom = 24.dp)
                            else Modifier.padding(bottom = bottomDp + 4.dp)
                        )
                )
            }
        }
    }
}

/** A full-screen page (Settings, Search): fades in, blocks the screens below, stays focusable for its own controls. */
@Composable
private fun PageHost(env: GlassEnv, overlayOpen: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGlass provides env) {
        ScreenEnter(Modifier.fillMaxSize().focusProperties { canFocus = !overlayOpen }) { content() }
    }
}

// ------------------------------------------------------------------------------------ shared pieces

@Composable
private fun DestIcon(d: Dest, size: Dp = 22.dp) {
    when (d) {
        Dest.Home -> HomeIcon(size = size)
        Dest.Gallery -> GalleryIcon(size = size)
    }
}

@Composable
private fun TitleBlock(st: BrowserState, modifier: Modifier = Modifier) {
    val cur = st.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Txt(cur?.displayName ?: "C-Files", size = 18.sp, weight = FontWeight.SemiBold)
        Txt(pathLabel(st.trail), size = 11.sp, color = Palette.subtext)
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
    GlassContainer(modifier.fillMaxWidth(), shape = RoundedCornerShape(percent = 50), level = GlassLevel.Bar) {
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

/**
 * Running copies and moves, inline above the navigation pill (there is no separate screen for them).
 * Shows nothing when idle. One bar for everything that is running; Pause / Resume and Cancel apply to all.
 */
@Composable
private fun ProgressStrip(c: BrowserController, modifier: Modifier = Modifier) {
    val jobs by c.jobs.collectAsState()
    val active = jobs.filter { !it.status.isTerminal }
    if (active.isEmpty()) return

    val single = active.size == 1
    val first = active.first()
    val fraction = if (single) first.fraction else active.map { it.fraction }.average().toFloat()
    val allPaused = active.all { it.status == JobStatus.Paused }
    val title = if (single) first.title else "${active.size} operations"
    val status = if (single) Notifications.statusLine(first) else "${(fraction * 100).toInt()}% done"
    val shape = RoundedCornerShape(22.dp)

    Column(
        modifier
            .widthIn(max = 560.dp)
            .clip(shape)
            .background(Palette.surface, shape)
            .border(1.dp, Palette.stroke, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(title, size = 14.sp, weight = FontWeight.SemiBold)
                Txt(status, size = 12.sp, color = Palette.subtext)
            }
            QuietButton(
                if (allPaused) "Resume" else "Pause",
                onClick = { if (allPaused) c.resumeAll() else c.pauseAll() }
            )
            QuietButton("Cancel", onClick = { c.cancelAll() }, danger = true)
        }
        ThinProgress(fraction)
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
            shape = RoundedCornerShape(22.dp),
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
    onTop: (Int) -> Unit,
    onBottom: (Int) -> Unit
) {
    // Top bar. Home / Gallery: big title, Search and Settings on the right. In a folder: back, title,
    // Search, Select.
    Row(
        Modifier
            .align(Alignment.TopCenter)
            .onSizeChanged { onTop(it.height) }
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (st.inFolder) {
            GlassIconButton(onClick = { c.onBack() }) { BackArrow() }
            TitleBlock(st, Modifier.weight(1f))
            GlassIconButton(onClick = { c.openSearch() }) { SearchIcon() }
            GlassTextButton(
                label = if (st.selecting) "Done" else "Select",
                onClick = { if (st.selecting) c.clearSelection() else c.beginSelect() },
                selected = st.selecting,
                compact = true
            )
        } else {
            Txt(
                if (st.dest == Dest.Gallery) "Gallery" else "C-Files",
                size = 28.sp,
                weight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp)
            )
            GlassIconButton(onClick = { c.openSearch() }) { SearchIcon() }
            GlassIconButton(onClick = { c.openSettings() }) { GearIcon() }
        }
    }

    // Bottom: progress strip, selection / paste bar, and the Home | Gallery pill.
    Column(
        Modifier
            .align(Alignment.BottomCenter)
            .onSizeChanged { onBottom(it.height) }
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ProgressStrip(c, Modifier.fillMaxWidth())
        AnimatedVisibility(
            visible = showBar,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            ActionPill(c, st)
        }
        GlassTabs(
            selectedTabIndex = { c.state.dest.ordinal },
            onTabSelected = { c.setDest(Dest.entries[it]) },
            tabsCount = Dest.entries.size,
            modifier = Modifier.width(NAV_PILL_WIDTH_DP.dp),
            barHeight = NAV_PILL_HEIGHT_DP.dp
        ) {
            for (d in Dest.entries) {
                GlassTab(onClick = { c.tapDest(d) }) {
                    DestIcon(d)
                    Txt(d.label, size = 10.sp, weight = FontWeight.Medium)
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------ TV

@Composable
private fun BoxScope.TvChrome(
    c: BrowserController,
    st: BrowserState,
    showBar: Boolean,
    onTop: (Int) -> Unit,
    onBottom: (Int) -> Unit
) {
    // Left rail: Home, Gallery, then Search and Settings.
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
                "C-Files",
                size = 22.sp,
                weight = FontWeight.Bold,
                modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 10.dp)
            )
            for (d in Dest.entries) {
                RailButton(
                    label = d.label,
                    selected = st.dest == d,
                    onClick = { c.tapDest(d) }
                ) { DestIcon(d, 24.dp) }
            }
            Box(Modifier.weight(1f))
            RailButton(label = "Search", selected = false, onClick = { c.openSearch() }) { SearchIcon(size = 24.dp) }
            RailButton(label = "Settings", selected = false, onClick = { c.openSettings() }) { GearIcon(size = 24.dp) }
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
        if (st.inFolder) {
            GlassIconButton(onClick = { c.onBack() }) { BackArrow() }
            TitleBlock(st, Modifier.weight(1f))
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
        } else {
            Txt(
                if (st.dest == Dest.Gallery) "Gallery" else "Home",
                size = 26.sp,
                weight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
            )
        }
    }

    // Bottom: progress strip and the selection / paste bar.
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .onSizeChanged { onBottom(it.height) }
            .padding(
                start = (TV_SAFE_H_DP + TV_RAIL_WIDTH_DP + 24).dp,
                end = TV_SAFE_H_DP.dp,
                top = 8.dp,
                bottom = TV_SAFE_V_DP.dp
            )
            .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ProgressStrip(c, Modifier.fillMaxWidth())
        if (showBar) ActionPill(c, st)
    }
}

@Composable
private fun RailButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    GlassButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        selected = selected,
        shape = RoundedCornerShape(22.dp),
        height = 56.dp,
        horizontalPadding = 16.dp
    ) {
        icon()
        Txt(label, size = 16.sp, weight = FontWeight.Medium, modifier = Modifier.weight(1f))
    }
}
