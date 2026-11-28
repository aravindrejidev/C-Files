package com.glassfm.files.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.glassfm.files.Format
import com.glassfm.files.core.ConflictPolicy
import com.glassfm.files.core.JobStatus
import com.glassfm.files.core.NativeCore
import com.glassfm.files.core.SortKey
import com.glassfm.files.fs.Location
import com.glassfm.files.transfer.Notifications
import com.glassfm.files.transfer.TransferUi
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------------ transfers

/** Live progress of every copy / move job, with pause / resume / cancel. Sits above the action bar. */
@Composable
fun TransferOverlay(c: BrowserController) {
    val jobs by c.jobs.collectAsState()
    if (jobs.isEmpty()) return
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 280.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (j in jobs) TransferCard(j, c)
    }
}

@Composable
private fun TransferCard(j: TransferUi, c: BrowserController) {
    val statusColor = when (j.status) {
        JobStatus.Completed -> Palette.ok
        JobStatus.Failed, JobStatus.CompletedWithErrors -> Palette.danger
        JobStatus.WaitingDevice, JobStatus.Paused -> Palette.warn
        else -> Palette.subtext
    }
    GlassSurface(Modifier.fillMaxWidth(), tint = Palette.surfaceStrong) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Txt(j.title, size = 15.sp, weight = FontWeight.SemiBold)
            Txt(Notifications.statusLine(j), size = 13.sp, color = statusColor)
            if (!j.status.isTerminal) {
                UsageBar(j.fraction, color = if (j.status == JobStatus.Running) Palette.accent else Palette.warn)
            }
            if (j.status == JobStatus.Running && j.current.isNotEmpty()) {
                Txt("${j.current}   (${j.filesDone}/${j.filesTotal})", size = 12.sp, color = Palette.subtext)
            }
            if (j.message.isNotEmpty() && j.status != JobStatus.Running && j.status != JobStatus.Completed) {
                Txt(j.message, size = 12.sp, color = Palette.warn, maxLines = 2)
            }
            for (line in j.errors.takeLast(2)) {
                Txt(line, size = 12.sp, color = Palette.danger, maxLines = 2)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    j.status.isTerminal ->
                        GButton("Dismiss", onClick = { c.dismissJob(j.id) }, compact = true)

                    j.status == JobStatus.Paused -> {
                        GButton("Resume", onClick = { c.resumeJob(j.id) }, primary = true, compact = true)
                        GButton("Cancel", onClick = { c.cancelJob(j.id) }, danger = true, compact = true)
                    }

                    else -> {
                        GButton("Pause", onClick = { c.pauseJob(j.id) }, compact = true)
                        GButton("Cancel", onClick = { c.cancelJob(j.id) }, danger = true, compact = true)
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------ dialogs

@Composable
fun DialogHost(c: BrowserController, st: BrowserState) {
    when (val d = st.dialog) {
        null -> Unit
        DialogState.NewFolder -> PromptDialog(
            title = "New folder",
            initial = "",
            selectStem = false,
            confirmLabel = "Create",
            onConfirm = { c.createFolder(it) },
            onDismiss = { c.dismissDialog() }
        )

        is DialogState.Rename -> PromptDialog(
            title = "Rename",
            initial = d.entry.name,
            selectStem = !d.entry.isDir,
            confirmLabel = "Rename",
            onConfirm = { c.rename(d.entry, it) },
            onDismiss = { c.dismissDialog() }
        )

        is DialogState.Delete -> DialogFrame("Delete", onDismiss = { c.dismissDialog() }) {
            val n = d.entries.size
            val first = d.entries.first().name
            Txt(
                if (n == 1) "Delete '$first' permanently?" else "Delete $n items permanently?",
                maxLines = 4
            )
            Txt("This cannot be undone.", size = 13.sp, color = Palette.subtext)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GButton("Cancel", onClick = { c.dismissDialog() }, modifier = Modifier.weight(1f))
                GButton("Delete", onClick = { c.delete(d.entries) }, danger = true, modifier = Modifier.weight(1f))
            }
        }

        DialogState.Settings -> SettingsDialog(c, st)
        is DialogState.Details -> DetailsDialog(c, d)
    }
}

@Composable
private fun DialogFrame(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(Palette.dialog)
                    .border(1.dp, Palette.stroke, RoundedCornerShape(24.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Txt(title, size = 20.sp, weight = FontWeight.SemiBold)
                content()
            }
        }
    }
}

@Composable
private fun PromptDialog(
    title: String,
    initial: String,
    selectStem: Boolean,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val dot = initial.lastIndexOf('.')
    val end = if (selectStem && dot > 0) dot else initial.length
    var tf by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, end))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(150)
        runCatching { focus.requestFocus() }
    }
    val submit = { if (tf.text.isNotBlank()) onConfirm(tf.text.trim()) }

    DialogFrame(title, onDismiss) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.surfaceStrong)
                .border(1.dp, Palette.stroke, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            BasicTextField(
                value = tf,
                onValueChange = { tf = it },
                singleLine = true,
                textStyle = TextStyle(color = Palette.text, fontSize = 17.sp),
                cursorBrush = SolidColor(Palette.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GButton("Cancel", onClick = onDismiss, modifier = Modifier.weight(1f))
            GButton(
                confirmLabel,
                onClick = { submit() },
                primary = true,
                enabled = tf.text.isNotBlank(),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun <T> Choice(options: List<Pair<String, T>>, current: T, onPick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, value) in options) {
            GButton(
                label = label,
                onClick = { onPick(value) },
                modifier = Modifier.weight(1f),
                primary = value == current,
                compact = true
            )
        }
    }
}

@Composable
private fun SettingBlock(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Txt(label, size = 13.sp, color = Palette.subtext)
        content()
    }
}

@Composable
private fun SettingsDialog(c: BrowserController, st: BrowserState) {
    DialogFrame("Settings", onDismiss = { c.dismissDialog() }) {
        SettingBlock("Sort by") {
            Choice(SortKey.entries.map { it.label to it }, st.sort) { c.setSort(it) }
        }
        SettingBlock("Order") {
            Choice(listOf("Ascending" to true, "Descending" to false), st.ascending) { c.setAscending(it) }
        }
        SettingBlock("Hidden files") {
            Choice(listOf("Show" to true, "Hide" to false), st.showHidden) { c.setShowHidden(it) }
        }
        SettingBlock("Verify every copy with BLAKE3 (Move always verifies before deleting the source)") {
            Choice(listOf("On" to true, "Off" to false), st.verify) { c.setVerify(it) }
        }
        SettingBlock("Copy chunk size") {
            Choice(listOf(1, 4, 8, 16).map { "$it MiB" to it }, st.chunkMiB) { c.setChunkMiB(it) }
        }
        SettingBlock("If a file already exists") {
            Choice(ConflictPolicy.entries.map { it.label to it }, st.conflict) { c.setConflict(it) }
        }
        val engine = remember {
            if (!NativeCore.isAvailable) "Rust engine: NOT LOADED (${NativeCore.loadError?.message ?: "unknown"})"
            else "Rust engine: " + (runCatching { NativeCore.nativeVersion() }.getOrNull() ?: "loaded")
        }
        Txt(engine, size = 12.sp, color = Palette.subtext, maxLines = 3)
        GButton("Close", onClick = { c.dismissDialog() }, primary = true, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun DetailsDialog(c: BrowserController, d: DialogState.Details) {
    val e = d.entry
    val loc = e.location
    DialogFrame("Details", onDismiss = { c.dismissDialog() }) {
        Txt(e.name, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 3)
        KeyValue("Type", if (e.isDir) "Folder" else e.extension.uppercase().ifEmpty { "File" })
        if (!e.isDir) KeyValue("Size", "${Format.bytes(e.size)}  (${e.size} bytes)")
        KeyValue("Modified", Format.date(e.modifiedMs).ifEmpty { "-" })
        KeyValue(
            "Location",
            when (loc) {
                is Location.Fs -> loc.path
                is Location.Saf -> "SAF: " + loc.docId
            }
        )
        if (!e.isDir) {
            when {
                d.hashing -> Txt("Computing BLAKE3...", color = Palette.warn)
                d.hash != null -> KeyValue("BLAKE3", d.hash)
                d.hashError != null -> Txt(d.hashError, color = Palette.danger, maxLines = 3)
            }
            GButton(
                "Compute BLAKE3 checksum",
                onClick = { c.computeHash(e) },
                enabled = !d.hashing && loc is Location.Fs,
                modifier = Modifier.fillMaxWidth()
            )
        }
        GButton("Close", onClick = { c.dismissDialog() }, primary = true, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun KeyValue(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Txt(label, size = 13.sp, color = Palette.subtext, modifier = Modifier.width(78.dp))
        Txt(value, size = 13.sp, maxLines = 4, modifier = Modifier.weight(1f))
    }
}
