package com.glassfm.files.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassfm.files.Format
import com.glassfm.files.fs.FileEntry
import com.glassfm.files.fs.Location
import com.glassfm.files.storage.RootKind
import com.glassfm.files.storage.StorageRoot
import kotlinx.coroutines.delay

/**
 * Phase 1 shell: functional, keyboard/D-pad navigable, plain dark styling.
 * Phase 2 replaces the visuals with the Liquid Glass components and a dedicated TV layout.
 */
@Composable
fun FileManagerRoot(controller: BrowserController, actions: HostActions, tv: Boolean) {
    val st = controller.state

    // Back: leave selection -> go up a folder -> Home -> (not handled) close the app.
    BackHandler(enabled = controller.canGoBack) { controller.onBack() }

    AppTheme(tv) {
        Box(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = if (tv) 40.dp else 0.dp, vertical = if (tv) 20.dp else 0.dp)
        ) {
            Column(Modifier.fillMaxSize()) {
                TopBar(controller, st)
                if (!st.hasAccess) AccessBanner(actions)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (st.trail.isEmpty()) HomeScreen(controller, st, actions)
                    else BrowserScreen(controller, st)
                }
                TransferOverlay(controller)
                if (st.trail.isNotEmpty()) ActionBar(controller, st)
            }
            ToastHost(st.message, Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp))
        }
        DialogHost(controller, st)
    }
}

// ------------------------------------------------------------------------------------ top bar

@Composable
private fun TopBar(c: BrowserController, st: BrowserState) {
    val tv = LocalTv.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (c.canGoBack) {
            GlassSurface(
                modifier = Modifier.size(if (tv) 52.dp else 44.dp),
                shape = RoundedCornerShape(14.dp),
                onClick = { c.onBack() },
                tint = Palette.surfaceStrong
            ) {
                BackArrow(Modifier.align(Alignment.Center))
            }
        }
        Column(Modifier.weight(1f)) {
            val cur = st.current
            Txt(cur?.displayName ?: "Glass Files", size = 20.sp, weight = FontWeight.SemiBold)
            Txt(
                text = if (cur == null) "Choose a storage" else pathLabel(st.trail),
                size = 12.sp,
                color = Palette.subtext
            )
        }
        if (st.trail.isNotEmpty()) {
            GButton(
                label = if (st.selecting) "Done" else "Select",
                onClick = { if (st.selecting) c.clearSelection() else c.beginSelect() },
                compact = true
            )
        }
        GButton("Settings", onClick = { c.showSettings() }, compact = true)
    }
}

private fun pathLabel(trail: List<Location>): String {
    val last = trail.lastOrNull() ?: return ""
    return when (last) {
        is Location.Fs -> last.path
        is Location.Saf -> trail.joinToString(" / ") { it.displayName }
    }
}

@Composable
private fun AccessBanner(actions: HostActions) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        tint = Palette.warn.copy(alpha = 0.16f)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Txt(
                "Allow access to all files to browse, copy and move files on this device.",
                maxLines = 3,
                color = Palette.text
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GButton("Grant access", onClick = { actions.requestAllFilesAccess() }, primary = true, compact = true)
                GButton("Use Android file picker", onClick = { actions.addSafStorage() }, compact = true)
            }
        }
    }
}

// ------------------------------------------------------------------------------------ home

@Composable
private fun HomeScreen(c: BrowserController, st: BrowserState, actions: HostActions) {
    val tv = LocalTv.current
    val first = remember { FocusRequester() }
    LaunchedEffect(st.roots.isNotEmpty()) {
        if (tv && st.roots.isNotEmpty()) {
            delay(150)
            runCatching { first.requestFocus() }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(st.roots, key = { _, r -> r.id }) { i, r ->
            StorageCard(r, onClick = { c.openRoot(r) }, focusRequester = if (i == 0) first else null)
        }
        item(key = "add-saf") {
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                onClick = { actions.addSafStorage() }
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Txt("Add storage (Android file picker)", size = 16.sp, weight = FontWeight.SemiBold)
                    Txt(
                        "Use this to give the app access to a USB drive or SD card when direct access is blocked.",
                        size = 12.sp,
                        color = Palette.subtext,
                        maxLines = 3
                    )
                }
            }
        }
        item(key = "hint") {
            Txt(
                "USB drive not listed? Plug it in again - it appears here as soon as Android mounts it.",
                size = 12.sp,
                color = Palette.subtext,
                maxLines = 3,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

@Composable
private fun StorageCard(root: StorageRoot, onClick: () -> Unit, focusRequester: FocusRequester?) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        focusRequester = focusRequester
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            DriveIcon(
                size = 46.dp,
                usb = root.kind != RootKind.Internal,
                color = if (root.kind == RootKind.Internal) Palette.accent else Palette.ok
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Txt(root.label, size = 17.sp, weight = FontWeight.SemiBold)
                Txt(root.detail, size = 12.sp, color = Palette.subtext)
                if (root.totalBytes > 0 && root.freeBytes >= 0) {
                    val used = ((root.totalBytes - root.freeBytes).toFloat() / root.totalBytes).coerceIn(0f, 1f)
                    Spacer(Modifier.height(4.dp))
                    UsageBar(used)
                    Txt(
                        "${Format.bytes(root.freeBytes)} free of ${Format.bytes(root.totalBytes)}",
                        size = 12.sp,
                        color = Palette.subtext
                    )
                }
            }
        }
    }
}

@Composable
fun UsageBar(fraction: Float, modifier: Modifier = Modifier, color: Color = Palette.accent) {
    Box(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Palette.stroke)
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(color)
        )
    }
}

// ------------------------------------------------------------------------------------ browser

@Composable
private fun BrowserScreen(c: BrowserController, st: BrowserState) {
    val tv = LocalTv.current
    val loc = st.trail.last()
    val key = loc.key

    val listState = remember(key) { LazyListState() }
    val firstRow = remember(key) { FocusRequester() }

    // Remember where we were when leaving this folder; restore it when coming back.
    DisposableEffect(key) {
        onDispose {
            c.scrollMemory[key] = intArrayOf(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
    }
    LaunchedEffect(key, st.loading) {
        if (!st.loading) {
            c.scrollMemory.remove(key)?.let { saved ->
                runCatching { listState.scrollToItem(saved[0], saved[1]) }
            }
        }
    }
    // TV: put D-pad focus on the first row as soon as the folder is shown.
    LaunchedEffect(key, st.loading) {
        if (tv && !st.loading && st.entries.isNotEmpty()) {
            delay(120)
            runCatching { firstRow.requestFocus() }
        }
    }

    when {
        st.loading && st.entries.isEmpty() -> CenterMessage("Loading...")
        st.error != null -> Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Txt(st.error, color = Palette.danger, maxLines = 4, align = TextAlign.Center, modifier = Modifier.padding(24.dp))
            GButton("Try again", onClick = { c.reload() }, primary = true)
        }

        st.entries.isEmpty() -> CenterMessage("This folder is empty")
        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(st.entries, key = { _, e -> e.key }) { index, e ->
                FileRow(
                    e = e,
                    selected = e.key in st.selected,
                    selecting = st.selecting,
                    focusRequester = if (index == 0) firstRow else null,
                    onClick = { if (c.state.selecting) c.toggle(e) else c.open(e) },
                    onLongClick = { c.toggle(e) }
                )
            }
        }
    }
}

@Composable
private fun CenterMessage(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Txt(text, color = Palette.subtext, size = 16.sp)
    }
}

@Composable
private fun FileRow(
    e: FileEntry,
    selected: Boolean,
    selecting: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val tv = LocalTv.current
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        onClick = onClick,
        onLongClick = onLongClick,
        selected = selected,
        tint = Color.Transparent,
        focusRequester = focusRequester
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = if (tv) 12.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selecting) CheckBox(selected)
            if (e.isDir) FolderIcon() else FileIcon(color = typeColor(e.extension))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(e.name, size = 16.sp, color = if (e.isHidden) Palette.subtext else Palette.text)
                Txt(subtitle(e), size = 12.sp, color = Palette.subtext)
            }
        }
    }
}

private fun subtitle(e: FileEntry): String = buildString {
    append(if (e.isDir) "Folder" else Format.bytes(e.size))
    val d = Format.date(e.modifiedMs)
    if (d.isNotEmpty()) append("  -  ").append(d)
    if (e.isSymlink) append("  -  link")
}

// ------------------------------------------------------------------------------------ action bar

@Composable
private fun ActionBar(c: BrowserController, st: BrowserState) {
    val scroll = rememberScrollState()
    val sel = st.selected.size
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        tint = Palette.surfaceStrong
    ) {
        Row(
            Modifier
                .horizontalScroll(scroll)
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            st.clipboard?.let { cb ->
                val verb = if (cb.kind.id == 1) "move" else "copy"
                GButton("Paste here (${cb.entries.size}, $verb)", onClick = { c.paste() }, primary = true, compact = true)
                GButton("Clear", onClick = { c.clearClipboard() }, compact = true)
            }
            if (st.selecting) {
                Txt("$sel selected", size = 13.sp, color = Palette.subtext, modifier = Modifier.padding(horizontal = 6.dp))
                GButton("Copy", onClick = { c.copySelected() }, enabled = sel > 0, compact = true)
                GButton("Move", onClick = { c.moveSelected() }, enabled = sel > 0, compact = true)
                GButton("Rename", onClick = { c.showRename() }, enabled = sel == 1, compact = true)
                GButton("Delete", onClick = { c.showDelete() }, enabled = sel > 0, danger = true, compact = true)
                GButton("Details", onClick = { c.showDetails() }, enabled = sel == 1, compact = true)
                GButton("Select all", onClick = { c.selectAll() }, compact = true)
                GButton("Cancel", onClick = { c.clearSelection() }, compact = true)
            } else {
                GButton("New folder", onClick = { c.showNewFolder() }, compact = true)
                GButton("Select", onClick = { c.beginSelect() }, compact = true)
                GButton("Sort: ${st.sort.label}", onClick = { c.setSort(st.sort.next()) }, compact = true)
                GButton(
                    if (st.ascending) "Ascending" else "Descending",
                    onClick = { c.setAscending(!st.ascending) },
                    compact = true
                )
            }
        }
    }
}

@Composable
private fun ToastHost(message: String?, modifier: Modifier) {
    if (message == null) return
    GlassSurface(
        modifier = modifier.padding(horizontal = 24.dp),
        shape = RoundedCornerShape(16.dp),
        tint = Color(0xF21A2142)
    ) {
        Txt(
            message,
            maxLines = 3,
            size = 14.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}
