package com.glassfm.files.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassfm.files.Format
import com.glassfm.files.core.ConflictPolicy
import com.glassfm.files.core.JobStatus
import com.glassfm.files.core.NativeCore
import com.glassfm.files.core.SortKey
import com.glassfm.files.fs.Location
import com.glassfm.files.transfer.Notifications
import com.glassfm.files.transfer.TransferUi
import com.glassfm.files.ui.glass.GlassDialog
import com.glassfm.files.ui.glass.GlassMode
import com.glassfm.files.ui.glass.GlassScrim
import com.glassfm.files.ui.glass.GlassSheet
import com.glassfm.files.ui.glass.GlassSupport
import com.glassfm.files.ui.glass.GlassTextButton
import com.glassfm.files.ui.glass.GlassToggle
import com.glassfm.files.ui.glass.OverlayTransition
import com.glassfm.files.ui.glass.focusRing
import com.kyant.shapes.Capsule
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------------ host

/**
 * Every dialog and sheet of the app. Phone: Settings / Transfers / Details are draggable bottom sheets,
 * short prompts are centered glass dialogs. TV: everything is a centered dialog (sheets are a touch idiom).
 */
@Composable
fun OverlayHost(c: BrowserController, st: BrowserState) {
    val tv = LocalTv.current
    OverlayTransition(st.dialog) { d, progress ->
        val asSheet = !tv && (d is DialogState.Settings || d is DialogState.Transfers || d is DialogState.Details)
        val wide = tv && (d is DialogState.Settings || d is DialogState.Transfers)
        Box(Modifier.fillMaxSize()) {
            GlassScrim(progress, onDismiss = { c.dismissDialog() })
            if (asSheet) {
                GlassSheet(progress, onDismiss = { c.dismissDialog() }) { OverlayBody(c, st, d) }
            } else {
                GlassDialog(progress, maxWidth = if (wide) 780.dp else 560.dp) { OverlayBody(c, st, d) }
            }
        }
    }
}

@Composable
private fun ColumnScope.OverlayBody(c: BrowserController, st: BrowserState, d: DialogState) {
    when (d) {
        DialogState.NewFolder -> PromptBody(
            title = "New folder",
            initial = "",
            selectStem = false,
            confirmLabel = "Create",
            onConfirm = { c.createFolder(it) },
            onDismiss = { c.dismissDialog() }
        )

        is DialogState.Rename -> PromptBody(
            title = "Rename",
            initial = d.entry.name,
            selectStem = !d.entry.isDir,
            confirmLabel = "Rename",
            onConfirm = { c.rename(d.entry, it) },
            onDismiss = { c.dismissDialog() }
        )

        is DialogState.Delete -> DeleteBody(c, d)
        DialogState.Settings -> SettingsBody(c, st)
        DialogState.Transfers -> TransfersBody(c)
        is DialogState.Details -> DetailsBody(c, d)
    }
}

/** On TV, put D-pad focus on the safest control of a freshly opened overlay. */
@Composable
private fun rememberTvAutoFocus(): FocusRequester {
    val tv = LocalTv.current
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (tv) {
            delay(220)
            runCatching { fr.requestFocus() }
        }
    }
    return fr
}

@Composable
private fun Title(text: String) {
    Txt(text, size = 22.sp, weight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
}

// ------------------------------------------------------------------------------------ prompt / delete

@Composable
private fun ColumnScope.PromptBody(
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
        delay(250)
        runCatching { focus.requestFocus() }
    }
    val submit = { if (tf.text.isNotBlank()) onConfirm(tf.text.trim()) }

    Title(title)
    val shape = RoundedCornerShape(18.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.22f), shape)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        BasicTextField(
            value = tf,
            onValueChange = { tf = it },
            singleLine = true,
            textStyle = TextStyle(color = Palette.text, fontSize = 18.sp),
            cursorBrush = SolidColor(Palette.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus)
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassTextButton("Cancel", onClick = onDismiss, modifier = Modifier.weight(1f))
        GlassTextButton(
            confirmLabel,
            onClick = { submit() },
            primary = true,
            enabled = tf.text.isNotBlank(),
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ColumnScope.DeleteBody(c: BrowserController, d: DialogState.Delete) {
    val safe = rememberTvAutoFocus()
    val n = d.entries.size
    val first = d.entries.first().name
    Title("Delete")
    Txt(
        if (n == 1) "Delete '$first' permanently?" else "Delete $n items permanently?",
        maxLines = 4,
        size = 16.sp
    )
    Txt("This cannot be undone.", size = 13.sp, color = Palette.subtext)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassTextButton("Cancel", onClick = { c.dismissDialog() }, modifier = Modifier.weight(1f), focusRequester = safe)
        GlassTextButton("Delete", onClick = { c.delete(d.entries) }, danger = true, modifier = Modifier.weight(1f))
    }
}

// ------------------------------------------------------------------------------------ transfers

@Composable
private fun ColumnScope.TransfersBody(c: BrowserController) {
    val jobs by c.jobs.collectAsState()
    val close = rememberTvAutoFocus()
    Title("Transfers")
    if (jobs.isEmpty()) {
        Txt(
            "No transfers yet. Copy or move files and they will show up here, with pause, resume and retry.",
            size = 14.sp,
            color = Palette.subtext,
            maxLines = 4
        )
        GlassTextButton("Close", onClick = { c.dismissDialog() }, primary = true, modifier = Modifier.fillMaxWidth(), focusRequester = close)
    } else {
        for ((i, j) in jobs.withIndex()) {
            TransferCard(j, c, firstFocus = if (i == 0) close else null)
        }
        GlassTextButton("Close", onClick = { c.dismissDialog() }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun TransferCard(j: TransferUi, c: BrowserController, firstFocus: FocusRequester?) {
    val statusColor = when (j.status) {
        JobStatus.Completed -> Palette.ok
        JobStatus.Failed, JobStatus.CompletedWithErrors -> Palette.danger
        JobStatus.WaitingDevice, JobStatus.Paused -> Palette.warn
        else -> Palette.subtext
    }
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Txt(j.title, size = 16.sp, weight = FontWeight.SemiBold)
        Txt(Notifications.statusLine(j), size = 13.sp, color = statusColor, maxLines = 2)
        if (!j.status.isTerminal) {
            GlassProgress(
                j.fraction,
                color = if (j.status == JobStatus.Running) Palette.accent else Palette.warn
            )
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
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                j.status.isTerminal ->
                    GlassTextButton("Dismiss", onClick = { c.dismissJob(j.id) }, compact = true, focusRequester = firstFocus)

                j.status == JobStatus.Paused -> {
                    GlassTextButton("Resume", onClick = { c.resumeJob(j.id) }, primary = true, compact = true, focusRequester = firstFocus)
                    GlassTextButton("Cancel", onClick = { c.cancelJob(j.id) }, danger = true, compact = true)
                }

                else -> {
                    GlassTextButton("Pause", onClick = { c.pauseJob(j.id) }, compact = true, focusRequester = firstFocus)
                    GlassTextButton("Cancel", onClick = { c.cancelJob(j.id) }, danger = true, compact = true)
                }
            }
        }
    }
}

/** Progress bar whose fill chases the real value with a spring (transfers report ~10x per second). */
@Composable
fun GlassProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
    color: Color = Palette.accent,
    height: Dp = 8.dp
) {
    val f by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 1f, stiffness = 300f),
        label = "progress"
    )
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(Capsule())
            .background(Color.White.copy(alpha = 0.16f))
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(f)
                .clip(Capsule())
                .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.80f), color)))
        )
    }
}

// ------------------------------------------------------------------------------------ settings

@Composable
private fun <T> Choice(
    options: List<Pair<String, T>>,
    current: T,
    focusRequester: FocusRequester? = null,
    onPick: (T) -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, value) in options) {
            val isCurrent = value == current
            GlassTextButton(
                label = label,
                onClick = { onPick(value) },
                modifier = Modifier.weight(1f),
                primary = isCurrent,
                compact = true,
                focusRequester = if (isCurrent) focusRequester else null
            )
        }
    }
}

@Composable
private fun SettingBlock(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt(label, size = 13.sp, color = Palette.subtext, maxLines = 2)
        content()
    }
}

/**
 * Label + switch. On touch the liquid switch itself is draggable / tappable; on TV the whole row is the
 * focusable, clickable target and the switch only mirrors the state.
 */
@Composable
private fun ToggleRow(label: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val tv = LocalTv.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (tv) {
                    Modifier
                        .clip(shape)
                        .clickable(interactionSource = interaction, indication = null) { onChange(!checked) }
                        .focusRing(focused, shape)
                } else {
                    Modifier
                }
            )
            .padding(horizontal = if (tv) 14.dp else 0.dp, vertical = if (tv) 10.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(label, size = 16.sp)
            if (hint != null) Txt(hint, size = 12.sp, color = Palette.subtext, maxLines = 3)
        }
        GlassToggle(selected = { checked }, onSelect = onChange, interactive = !tv)
    }
}

@Composable
private fun ColumnScope.SettingsBody(c: BrowserController, st: BrowserState) {
    val first = rememberTvAutoFocus()
    Title("Settings")

    SettingBlock("Glass quality") {
        Choice(GlassMode.entries.map { it.label to it }, st.glassMode, first) { c.setGlassMode(it) }
        Txt(st.glassMode.blurb, size = 12.sp, color = Palette.subtext)
        val caps = when {
            GlassSupport.refraction -> "This device: blur and refraction supported."
            GlassSupport.blur -> "This device: blur supported, refraction needs Android 13."
            else -> "This device: Android 12+ is needed for blur, so Full runs as Lite."
        }
        Txt(caps, size = 12.sp, color = Palette.subtext, maxLines = 2)
    }
    ToggleRow("Show hidden files", null, st.showHidden) { c.setShowHidden(it) }
    SettingBlock("Sort by") {
        Choice(SortKey.entries.map { it.label to it }, st.sort) { c.setSort(it) }
    }
    SettingBlock("Order") {
        Choice(listOf("Ascending" to true, "Descending" to false), st.ascending) { c.setAscending(it) }
    }
    ToggleRow(
        "Verify every copy",
        "BLAKE3 check after each copy. Move always verifies before it deletes the source.",
        st.verify
    ) { c.setVerify(it) }
    SettingBlock("Copy chunk size (MiB)") {
        Choice(listOf(1, 4, 8, 16).map { "$it" to it }, st.chunkMiB) { c.setChunkMiB(it) }
    }
    SettingBlock("If a file already exists") {
        Choice(ConflictPolicy.entries.map { it.label to it }, st.conflict) { c.setConflict(it) }
    }
    val engine = remember {
        if (!NativeCore.isAvailable) "Rust engine: NOT LOADED (${NativeCore.loadError?.message ?: "unknown"})"
        else "Rust engine: " + (runCatching { NativeCore.nativeVersion() }.getOrNull() ?: "loaded")
    }
    Txt(engine, size = 12.sp, color = Palette.subtext, maxLines = 3)
    GlassTextButton("Close", onClick = { c.dismissDialog() }, primary = true, modifier = Modifier.fillMaxWidth())
}

// ------------------------------------------------------------------------------------ details

@Composable
private fun ColumnScope.DetailsBody(c: BrowserController, d: DialogState.Details) {
    val close = rememberTvAutoFocus()
    val e = d.entry
    val loc = e.location
    Title("Details")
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
        GlassTextButton(
            "Compute BLAKE3 checksum",
            onClick = { c.computeHash(e) },
            enabled = !d.hashing && loc is Location.Fs,
            modifier = Modifier.fillMaxWidth()
        )
    }
    GlassTextButton("Close", onClick = { c.dismissDialog() }, primary = true, modifier = Modifier.fillMaxWidth(), focusRequester = close)
}

@Composable
private fun KeyValue(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Txt(label, size = 13.sp, color = Palette.subtext, modifier = Modifier.width(78.dp))
        Txt(value, size = 13.sp, maxLines = 4, modifier = Modifier.weight(1f))
    }
}
