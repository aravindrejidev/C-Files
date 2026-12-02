package com.cfiles.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.cfiles.app.Format
import com.cfiles.app.fs.Location
import com.cfiles.app.ui.glass.GlassDialog
import com.cfiles.app.ui.glass.GlassScrim
import com.cfiles.app.ui.glass.GlassSheet
import com.cfiles.app.ui.glass.GlassTextButton
import com.cfiles.app.ui.glass.OverlayTransition
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------------ host

/**
 * Every dialog and sheet of the app. Phone: Details is a draggable bottom sheet, short prompts are centered
 * glass dialogs. TV: everything is a centered dialog (sheets are a touch idiom).
 */
@Composable
fun OverlayHost(c: BrowserController, st: BrowserState) {
    val tv = LocalTv.current
    OverlayTransition(st.dialog) { d, progress ->
        val asSheet = !tv && d is DialogState.Details
        Box(Modifier.fillMaxSize()) {
            GlassScrim(progress, onDismiss = { c.dismissDialog() })
            if (asSheet) {
                GlassSheet(progress, onDismiss = { c.dismissDialog() }) { OverlayBody(c, d) }
            } else {
                GlassDialog(progress, maxWidth = 560.dp) { OverlayBody(c, d) }
            }
        }
    }
}

@Composable
private fun ColumnScope.OverlayBody(c: BrowserController, d: DialogState) {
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
            .background(Palette.surfaceHigh, shape)
            .border(1.dp, Palette.stroke, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        BasicTextField(
            value = tf,
            onValueChange = { tf = it },
            singleLine = true,
            textStyle = TextStyle(color = Palette.text, fontSize = 18.sp),
            cursorBrush = SolidColor(Color.White),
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
            d.hashing -> Txt("Computing BLAKE3...", color = Palette.subtext)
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
