package com.glassfm.files.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassfm.files.Format
import com.glassfm.files.fs.FileEntry
import com.glassfm.files.storage.RootKind
import com.glassfm.files.storage.StorageRoot
import com.glassfm.files.ui.glass.GlassCard
import com.glassfm.files.ui.glass.GlassContainer
import com.glassfm.files.ui.glass.GlassLevel
import com.glassfm.files.ui.glass.GlassTextButton
import com.glassfm.files.ui.glass.focusRing
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------------ home

/** Storage picker: one glass card per volume (internal, USB, SD, granted SAF trees). */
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
        columns = GridCells.Adaptive(minSize = 320.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!st.hasAccess) {
            item(key = "access", span = { GridItemSpan(maxLineSpan) }) { AccessBanner(actions) }
        }
        itemsIndexed(st.roots, key = { _, r -> r.id }) { i, r ->
            StorageCard(r, onClick = { c.openRoot(r) }, focusRequester = if (i == 0) first else null)
        }
        item(key = "add-saf", span = { GridItemSpan(maxLineSpan) }) {
            GlassCard(onClick = { actions.addSafStorage() }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
        item(key = "hint", span = { GridItemSpan(maxLineSpan) }) {
            Txt(
                "USB drive not listed? Plug it in again - it appears here as soon as Android mounts it.",
                size = 12.sp,
                color = Palette.subtext,
                maxLines = 3,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }
    }
}

@Composable
private fun AccessBanner(actions: HostActions) {
    GlassContainer(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        level = GlassLevel.Card,
        tint = Palette.warn.copy(alpha = 0.35f)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Txt(
                "Allow access to all files to browse, copy and move files on this device.",
                maxLines = 3
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassTextButton("Grant access", onClick = { actions.requestAllFilesAccess() }, primary = true, compact = true)
                GlassTextButton("Use Android file picker", onClick = { actions.addSafStorage() }, compact = true)
            }
        }
    }
}

@Composable
private fun StorageCard(root: StorageRoot, onClick: () -> Unit, focusRequester: FocusRequester?) {
    GlassCard(onClick = onClick, modifier = Modifier.fillMaxWidth(), focusRequester = focusRequester) {
        Row(
            Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            DriveIcon(
                size = 48.dp,
                usb = root.kind != RootKind.Internal,
                color = if (root.kind == RootKind.Internal) Palette.accent else Palette.ok
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Txt(root.label, size = 18.sp, weight = FontWeight.SemiBold)
                Txt(root.detail, size = 12.sp, color = Palette.subtext)
                if (root.totalBytes > 0 && root.freeBytes >= 0) {
                    val used = ((root.totalBytes - root.freeBytes).toFloat() / root.totalBytes).coerceIn(0f, 1f)
                    Spacer(Modifier.height(6.dp))
                    GlassProgress(used, height = 6.dp)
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
        st.error != null -> Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Txt(st.error, color = Palette.danger, maxLines = 4, align = TextAlign.Center, modifier = Modifier.padding(24.dp))
            GlassTextButton("Try again", onClick = { c.reload() }, primary = true)
        }

        st.entries.isEmpty() -> Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!tv) ToolsRow(c, st)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Txt("This folder is empty", color = Palette.subtext, size = 16.sp)
            }
        }

        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Phone: folder tools scroll away with the list (on TV they live in the top bar).
            if (!tv) item(key = "tools") { ToolsRow(c, st) }
            itemsIndexed(st.entries, key = { _, e -> e.key }) { _, e ->
                FileRow(
                    e = e,
                    selected = e.key in st.selected,
                    selecting = st.selecting,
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
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        GlassTextButton("New folder", onClick = { c.showNewFolder() }, compact = true)
        GlassTextButton("Sort: ${st.sort.label}", onClick = { c.setSort(st.sort.next()) }, compact = true)
        GlassTextButton(
            if (st.ascending) "Ascending" else "Descending",
            onClick = { c.setAscending(!st.ascending) },
            compact = true
        )
    }
}

@Composable
private fun CenterMessage(text: String, padding: PaddingValues) {
    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
        Txt(text, color = Palette.subtext, size = 16.sp)
    }
}

/**
 * One file or folder. Deliberately NOT a backdrop-glass element (hundreds of them would each sample and
 * blur the background); it is a light translucent row, so long folders scroll at full speed even in
 * "Full" quality. The glass lives in the bars, buttons and sheets around the list.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    e: FileEntry,
    selected: Boolean,
    selecting: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val tv = LocalTv.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(20.dp)
    val fill = when {
        selected -> Palette.rowFillSelected
        pressed -> Color.White.copy(alpha = 0.18f)
        else -> Palette.rowFill
    }
    val borderColor = if (selected) Palette.accent.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.10f)

    Row(
        Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .then(if (tv) Modifier.onFocusChanged { if (it.isFocused) onFocused() } else Modifier)
            .clip(shape)
            .background(fill, shape)
            .border(1.dp, borderColor, shape)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .focusRing(focused, shape)
            .padding(horizontal = 14.dp, vertical = if (tv) 13.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (selecting) CheckBox(selected)
        if (e.isDir) FolderIcon() else FileIcon(color = typeColor(e.extension))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(e.name, size = 16.sp, color = if (e.isHidden) Palette.subtext else Palette.text)
            Txt(subtitle(e), size = 12.sp, color = Palette.subtext)
        }
    }
}

private fun subtitle(e: FileEntry): String = buildString {
    append(if (e.isDir) "Folder" else Format.bytes(e.size))
    val d = Format.date(e.modifiedMs)
    if (d.isNotEmpty()) append("  -  ").append(d)
    if (e.isSymlink) append("  -  link")
}
