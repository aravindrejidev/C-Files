package com.cfiles.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cfiles.app.core.ConflictPolicy
import com.cfiles.app.core.NativeCore
import com.cfiles.app.core.SortKey
import com.cfiles.app.ui.glass.GlassMode
import com.cfiles.app.ui.glass.GlassSupport
import kotlinx.coroutines.delay

/**
 * Settings: a short list of sections; each section opens its own page. Nothing is shown all at once.
 *
 *   Appearance      glass quality, row size
 *   Browsing        hidden files, folders first, sort
 *   File operations verify copies, chunk size, name conflicts
 *   Permissions     files, photos & videos, notifications
 *   About           version, engine, libraries
 */
@Composable
fun SettingsScreen(c: BrowserController, st: BrowserState, actions: HostActions) {
    val page = st.settings?.page
    val tv = LocalTv.current
    val first = remember(page) { FocusRequester() }
    LaunchedEffect(page) {
        if (tv) {
            delay(220)
            runCatching { first.requestFocus() }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bgBase)
            .pageInsets()
    ) {
        PageHeader(
            title = page?.title ?: "Settings",
            onBack = { c.onBack() },
            modifier = Modifier.padding(top = 8.dp, bottom = 12.dp)
        )
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (page) {
                    null -> Hub(c, st, first)
                    SettingsPage.Appearance -> AppearancePage(c, st, first)
                    SettingsPage.Browsing -> BrowsingPage(c, st, first)
                    SettingsPage.FileOps -> FileOpsPage(c, st, first)
                    SettingsPage.Permissions -> PermissionsPage(st, actions, first)
                    SettingsPage.About -> AboutPage()
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------ hub

@Composable
private fun ColumnScope.Hub(c: BrowserController, st: BrowserState, first: FocusRequester) {
    val allGranted = st.hasAccess && st.hasMediaAccess && st.hasNotifications

    SectionLabel("General")
    Panel {
        NavRow(
            icon = { AppearanceIcon() },
            title = "Appearance",
            subtitle = "Glass " + st.glassMode.label.lowercase() + ", " + (if (st.compactRows) "compact" else "comfortable") + " rows",
            onClick = { c.openSettingsPage(SettingsPage.Appearance) },
            focusRequester = first
        )
        PanelDivider()
        NavRow(
            icon = { FolderIcon(size = 22.dp, color = Palette.text) },
            title = "Browsing",
            subtitle = "Sorted by " + st.sort.label.lowercase() + ", hidden files " + (if (st.showHidden) "shown" else "hidden"),
            onClick = { c.openSettingsPage(SettingsPage.Browsing) }
        )
        PanelDivider()
        NavRow(
            icon = { CopyIcon() },
            title = "File operations",
            subtitle = (if (st.verify) "Verify copies" else "No verification") + ", " + st.conflict.label.lowercase() + " on conflict",
            onClick = { c.openSettingsPage(SettingsPage.FileOps) }
        )
    }

    SectionLabel("System")
    Panel {
        NavRow(
            icon = { ShieldIcon() },
            title = "Permissions",
            subtitle = if (allGranted) "Everything allowed" else "Some access is missing",
            onClick = { c.openSettingsPage(SettingsPage.Permissions) }
        )
        PanelDivider()
        NavRow(
            icon = { InfoIcon() },
            title = "About",
            subtitle = "C-Files " + appVersion(),
            onClick = { c.openSettingsPage(SettingsPage.About) }
        )
    }
}

@Composable
private fun NavRow(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null
) {
    Tappable(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        focusRequester = focusRequester,
        padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        IconTile(size = 40.dp, corner = 12.dp) { icon() }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(title, size = 16.sp)
            Txt(subtitle, size = 12.sp, color = Palette.subtext)
        }
        ChevronRight()
    }
}

// ------------------------------------------------------------------------------------ pages

@Composable
private fun ColumnScope.AppearancePage(c: BrowserController, st: BrowserState, first: FocusRequester) {
    SectionLabel("Glass")
    Panel {
        Block("Glass quality") {
            Segmented(
                options = GlassMode.entries.map { it.label to it },
                selected = st.glassMode,
                onSelect = { c.setGlassMode(it) },
                focusRequester = first
            )
            Hint(st.glassMode.blurb)
            val caps = when {
                GlassSupport.refraction -> "This device supports blur and refraction."
                GlassSupport.blur -> "This device supports blur. Refraction needs Android 13."
                else -> "Blur needs Android 12, so Full runs as Lite on this device."
            }
            Hint(caps)
        }
    }
    SectionLabel("Lists")
    Panel {
        Block("Row size") {
            Segmented(
                options = listOf("Comfortable" to false, "Compact" to true),
                selected = st.compactRows,
                onSelect = { c.setCompactRows(it) }
            )
            Hint("Compact fits more files on the screen.")
        }
    }
}

@Composable
private fun ColumnScope.BrowsingPage(c: BrowserController, st: BrowserState, first: FocusRequester) {
    SectionLabel("Files")
    Panel {
        ToggleRow(
            title = "Show hidden files",
            hint = "Files and folders whose name starts with a dot.",
            checked = st.showHidden,
            onChange = { c.setShowHidden(it) },
            focusRequester = first
        )
        PanelDivider(indent = 16.dp)
        ToggleRow(
            title = "Folders first",
            hint = "Keep folders above files when sorting.",
            checked = st.foldersFirst,
            onChange = { c.setFoldersFirst(it) }
        )
    }
    SectionLabel("Sorting")
    Panel {
        Block("Sort by") {
            Segmented(
                options = SortKey.entries.map { it.label to it },
                selected = st.sort,
                onSelect = { c.setSort(it) }
            )
        }
        PanelDivider(indent = 16.dp)
        Block("Order") {
            Segmented(
                options = listOf("Ascending" to true, "Descending" to false),
                selected = st.ascending,
                onSelect = { c.setAscending(it) }
            )
        }
    }
}

@Composable
private fun ColumnScope.FileOpsPage(c: BrowserController, st: BrowserState, first: FocusRequester) {
    SectionLabel("Safety")
    Panel {
        ToggleRow(
            title = "Verify every copy",
            hint = "BLAKE3 check after each copy. A move always verifies before the original is deleted.",
            checked = st.verify,
            onChange = { c.setVerify(it) },
            focusRequester = first
        )
    }
    SectionLabel("Behaviour")
    Panel {
        Block("If a file already exists") {
            Segmented(
                options = ConflictPolicy.entries.map { it.label to it },
                selected = st.conflict,
                onSelect = { c.setConflict(it) }
            )
        }
        PanelDivider(indent = 16.dp)
        Block("Copy chunk size") {
            Segmented(
                options = listOf(1, 4, 8, 16).map { "$it MiB" to it },
                selected = st.chunkMiB,
                onSelect = { c.setChunkMiB(it) }
            )
            Hint("Bigger chunks are faster on USB drives, smaller ones use less memory.")
        }
    }
}

@Composable
private fun ColumnScope.PermissionsPage(st: BrowserState, actions: HostActions, first: FocusRequester) {
    SectionLabel("Files")
    Panel {
        PermissionRow(
            title = "All files access",
            detail = "Browse, copy and move files on this device.",
            granted = st.hasAccess,
            action = "Allow",
            onAction = { actions.requestAllFilesAccess() },
            focusRequester = first
        )
        PanelDivider(indent = 16.dp)
        PermissionRow(
            title = "USB drive or SD card",
            detail = "Pick a drive with the Android file picker.",
            granted = false,
            action = "Add",
            onAction = { actions.addSafStorage() }
        )
    }
    SectionLabel("Gallery")
    Panel {
        PermissionRow(
            title = "Photos and videos",
            detail = "Needed for the Gallery tab.",
            granted = st.hasMediaAccess,
            action = "Allow",
            onAction = { actions.requestMediaAccess() }
        )
    }
    SectionLabel("Notifications")
    Panel {
        PermissionRow(
            title = "Progress notifications",
            detail = "Shows long copies and moves while the app is in the background.",
            granted = st.hasNotifications,
            action = "Allow",
            onAction = { actions.requestNotifications() }
        )
    }
    Hint("If a button does nothing, Android has blocked the question. Open the app settings and allow it there.")
    QuietButton("Open app settings", onClick = { actions.openAppSettings() })
}

@Composable
private fun ColumnScope.AboutPage() {
    SectionLabel("App")
    Panel {
        InfoRow("Name", "C-Files")
        PanelDivider(indent = 16.dp)
        InfoRow("Version", appVersion())
        PanelDivider(indent = 16.dp)
        val engine = remember {
            if (!NativeCore.isAvailable) {
                "Not loaded (" + (NativeCore.loadError?.message ?: "unknown") + ")"
            } else {
                runCatching { NativeCore.nativeVersion() }.getOrNull() ?: "Loaded"
            }
        }
        InfoRow("Engine", engine)
    }
    SectionLabel("Built with")
    Panel {
        InfoRow("Core", "Rust, with BLAKE3 checksums")
        PanelDivider(indent = 16.dp)
        InfoRow("Glass", "AndroidLiquidGlass (Apache-2.0)")
    }
}

// ------------------------------------------------------------------------------------ parts

/** A titled control inside a [Panel]. */
@Composable
private fun Block(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Txt(title, size = 16.sp)
        content()
    }
}

@Composable
private fun Hint(text: String) {
    Txt(text, size = 12.sp, color = Palette.subtext, maxLines = 3)
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Txt(label, size = 15.sp, modifier = Modifier.width(96.dp))
        Txt(value, size = 14.sp, color = Palette.subtext, maxLines = 3, align = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PermissionRow(
    title: String,
    detail: String,
    granted: Boolean,
    action: String,
    onAction: () -> Unit,
    focusRequester: FocusRequester? = null
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(title, size = 16.sp)
            Txt(detail, size = 12.sp, color = Palette.subtext, maxLines = 3)
        }
        if (granted) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CheckMark(size = 18.dp, color = Palette.subtext)
                Txt("Allowed", size = 13.sp, color = Palette.subtext, weight = FontWeight.Medium)
            }
        } else {
            QuietButton(action, onClick = onAction, primary = true, focusRequester = focusRequester)
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun appVersion(): String {
    val context = LocalContext.current
    return remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
    }
}
