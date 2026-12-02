package com.cfiles.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cfiles.app.Format
import com.cfiles.app.fs.FileEntry
import com.cfiles.app.storage.RootKind
import com.cfiles.app.storage.StorageRoot
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------------ home

/** Home: the storage volumes (internal, USB, SD, granted SAF trees), as plain solid cards. */
@Composable
fun HomeContent(
    c: BrowserController,
    st: BrowserState,
    actions: HostActions,
    padding: PaddingValues,
    overlayOpen: Boolean
) {
    val tv = LocalTv.current
    val first = remember { FocusRequester() }
    LaunchedEffect(st.roots.isNotEmpty(), overlayOpen) {
        if (tv && !overlayOpen && st.roots.isNotEmpty()) {
            delay(180)
            runCatching { first.requestFocus() }
        }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 340.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!st.hasAccess) {
            item(key = "access", span = { GridItemSpan(maxLineSpan) }) { AccessBanner(actions) }
        }
        item(key = "storage-label", span = { GridItemSpan(maxLineSpan) }) { SectionLabel("Storage") }
        itemsIndexed(st.roots, key = { _, r -> r.id }) { i, r ->
            StorageCard(r, onClick = { c.openRoot(r) }, focusRequester = if (i == 0) first else null)
        }
        item(key = "add-saf", span = { GridItemSpan(maxLineSpan) }) { AddStorageRow(actions) }
        item(key = "hint", span = { GridItemSpan(maxLineSpan) }) {
            Txt(
                "USB drive not listed? Plug it in again - it appears here as soon as Android mounts it.",
                size = 12.sp,
                color = Palette.subtext,
                maxLines = 3,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun AccessBanner(actions: HostActions) {
    Panel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconTile { ShieldIcon(size = 24.dp) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Txt("Allow access to all files", size = 16.sp, weight = FontWeight.SemiBold)
                    Txt(
                        "Needed to browse, copy and move files on this device.",
                        size = 12.sp,
                        color = Palette.subtext,
                        maxLines = 3
                    )
                }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuietButton("Grant access", onClick = { actions.requestAllFilesAccess() }, primary = true)
                QuietButton("Use Android file picker", onClick = { actions.addSafStorage() })
            }
        }
    }
}

@Composable
private fun StorageCard(root: StorageRoot, onClick: () -> Unit, focusRequester: FocusRequester?) {
    val known = root.totalBytes > 0 && root.freeBytes >= 0
    val used = if (known) ((root.totalBytes - root.freeBytes).toFloat() / root.totalBytes).coerceIn(0f, 1f) else 0f
    Tappable(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        fill = Palette.surface,
        pressedFill = Palette.rowFillSelected,
        borderColor = Palette.hairline,
        focusRequester = focusRequester,
        padding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        IconTile(size = 48.dp, corner = 15.dp) {
            DriveIcon(size = 26.dp, usb = root.kind != RootKind.Internal)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Txt(root.label, size = 16.sp, weight = FontWeight.SemiBold)
            if (known) {
                Txt(
                    "${Format.bytes(root.totalBytes - root.freeBytes)} used of ${Format.bytes(root.totalBytes)}",
                    size = 12.sp,
                    color = Palette.subtext
                )
                Spacer(Modifier.height(5.dp))
                ThinProgress(used)
            } else {
                Txt(root.detail, size = 12.sp, color = Palette.subtext)
            }
        }
        ChevronRight()
    }
}

@Composable
private fun AddStorageRow(actions: HostActions) {
    Tappable(
        onClick = { actions.addSafStorage() },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        fill = Palette.surface,
        pressedFill = Palette.rowFillSelected,
        borderColor = Palette.hairline,
        padding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        IconTile(size = 48.dp, corner = 15.dp) { Txt("+", size = 24.sp, color = Palette.subtext) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt("Add storage", size = 16.sp, weight = FontWeight.SemiBold)
            Txt(
                "Use the Android file picker for a USB drive or SD card.",
                size = 12.sp,
                color = Palette.subtext,
                maxLines = 2
            )
        }
        ChevronRight()
    }
}

// ------------------------------------------------------------------------------------ browser

/**
 * The folder list. Remembers the scroll position per folder, and on TV keeps D-pad focus sensible:
 * on entering a folder it lands on the row you left from (or the first one), and after a dialog closes it
 * returns to the row you were on.
 */
@Composable
fun BrowserContent(
    c: BrowserController,
    st: BrowserState,
    padding: PaddingValues,
    overlayOpen: Boolean
) {
    val tv = LocalTv.current
    val loc = st.trail.lastOrNull() ?: return
    val key = loc.key

    val listState = remember(key) { LazyListState() }
    val requesters = remember(key) { HashMap<String, FocusRequester>() }
    val lastFocus = remember(key) { arrayOfNulls<String>(1) }

    // Remember where we were when leaving this folder; restore it when coming back.
    DisposableEffect(key) {
        onDispose {
            c.scrollMemory[key] = intArrayOf(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
    }
    LaunchedEffect(key, st.loading) {
        if (st.loading) return@LaunchedEffect
        val saved = c.scrollMemory.remove(key)
        if (saved != null) runCatching { listState.scrollToItem(saved[0], saved[1]) }
        if (tv && st.entries.isNotEmpty()) {
            delay(150)
            val idx = (saved?.get(0) ?: 0).coerceIn(0, st.entries.lastIndex)
            val target = st.entries[idx].key
            runCatching { requesters.getOrPut(target) { FocusRequester() }.requestFocus() }
        }
    }
    // TV: a dialog just closed - give focus back to the row that had it.
    LaunchedEffect(overlayOpen) {
        val k = lastFocus[0]
        if (tv && !overlayOpen && k != null && !st.loading) {
            delay(150)
            runCatching { requesters.getOrPut(k) { FocusRequester() }.requestFocus() }
        }
    }

    when {
        st.loading && st.entries.isEmpty() -> CenterMessage("Loading...", padding)
        st.error != null -> EmptyState(
            title = "Cannot open this folder",
            subtitle = st.error,
            actionLabel = "Try again",
            onAction = { c.reload() },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        )

        st.entries.isEmpty() -> Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!tv) ToolsRow(c, st)
            EmptyState(
                title = "This folder is empty",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )
        }

        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            // Phone: folder tools scroll away with the list (on TV they live in the top bar).
            if (!tv) item(key = "tools") { ToolsRow(c, st) }
            itemsIndexed(st.entries, key = { _, e -> e.key }) { _, e ->
                FileRow(
                    e = e,
                    selected = e.key in st.selected,
                    selecting = st.selecting,
                    compact = st.compactRows,
                    focusRequester = if (tv) requesters.getOrPut(e.key) { FocusRequester() } else null,
                    onFocused = { lastFocus[0] = e.key },
                    onClick = { if (c.state.selecting) c.toggle(e) else c.open(e) },
                    onLongClick = { c.toggle(e) }
                )
            }
        }
    }
}

@Composable
private fun ToolsRow(c: BrowserController, st: BrowserState) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        QuietButton("New folder", onClick = { c.showNewFolder() })
        QuietButton("Sort: ${st.sort.label}", onClick = { c.setSort(st.sort.next()) })
        QuietButton(if (st.ascending) "Ascending" else "Descending", onClick = { c.setAscending(!st.ascending) })
    }
}

@Composable
private fun CenterMessage(text: String, padding: PaddingValues) {
    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
        Txt(text, color = Palette.subtext, size = 16.sp, align = TextAlign.Center)
    }
}

/**
 * One file or folder. A flat, solid row (no glass, no per-row border), so long folders scroll at full speed
 * in every quality mode. Selected rows get a lighter fill and a white tick.
 */
@Composable
fun FileRow(
    e: FileEntry,
    selected: Boolean,
    selecting: Boolean,
    compact: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    subtitle: String = defaultSubtitle(e)
) {
    val tv = LocalTv.current
    val tile = if (compact) 38.dp else 46.dp
    Tappable(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        fill = if (selected) Palette.rowFillSelected else Color.Transparent,
        pressedFill = Palette.rowFillPressed,
        focusRequester = focusRequester,
        onFocused = if (tv) onFocused else null,
        padding = PaddingValues(horizontal = 10.dp, vertical = if (compact) 6.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (selecting) CheckBox(selected)
        if (e.isDir) {
            IconTile(size = tile) { FolderIcon(size = tile * 0.56f) }
        } else {
            FileBadge(e.extension, size = tile)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(e.name, size = 16.sp, color = if (e.isHidden) Palette.subtext else Palette.text)
            Txt(subtitle, size = 12.sp, color = Palette.subtext)
        }
    }
}

fun defaultSubtitle(e: FileEntry): String = buildString {
    append(if (e.isDir) "Folder" else Format.bytes(e.size))
    val d = Format.date(e.modifiedMs)
    if (d.isNotEmpty()) append("  -  ").append(d)
    if (e.isSymlink) append("  -  link")
}
