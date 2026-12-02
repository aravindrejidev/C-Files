package com.cfiles.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cfiles.app.Format
import com.cfiles.app.fs.FileEntry
import com.cfiles.app.fs.FileSearch
import com.cfiles.app.fs.Location
import com.cfiles.app.ui.glass.GlassIconButton
import kotlinx.coroutines.delay
import java.io.File

/**
 * Full-screen search. Searches by name, in the folder you came from (or everywhere on device storage when
 * opened from Home / Gallery). Tap a folder to open it, tap a file for its details, long-press to jump to
 * the folder that holds it.
 */
@Composable
fun SearchScreen(c: BrowserController, st: BrowserState, s: SearchState) {
    val focus = remember { FocusRequester() }
    var tf by remember { mutableStateOf(TextFieldValue(s.query)) }
    LaunchedEffect(Unit) {
        delay(220)
        runCatching { focus.requestFocus() }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bgBase)
            .pageInsets()
            .imePadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GlassIconButton(onClick = { c.closeSearch() }) { BackArrow() }
            SearchField(
                value = tf,
                onChange = {
                    tf = it
                    c.setSearchQuery(it.text)
                },
                onClear = {
                    tf = TextFieldValue("")
                    c.setSearchQuery("")
                },
                focus = focus,
                modifier = Modifier.weight(1f)
            )
        }
        Txt(
            "Searching in ${s.scopeName}",
            size = 12.sp,
            color = Palette.subtext,
            modifier = Modifier.padding(start = 6.dp, bottom = 2.dp)
        )
        if (s.note != null) {
            Txt(s.note, size = 12.sp, color = Palette.faint, maxLines = 3, modifier = Modifier.padding(start = 6.dp, bottom = 4.dp))
        }

        val q = s.query.trim()
        when {
            q.isEmpty() -> EmptyState(
                title = "Search by name",
                subtitle = "Type part of a file or folder name.",
                icon = { SearchIcon(size = 28.dp, color = Palette.subtext) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )

            s.results.isEmpty() && s.running -> EmptyState(
                title = "Searching...",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )

            s.results.isEmpty() -> EmptyState(
                title = "No results",
                subtitle = "Nothing named \"$q\" in ${s.scopeName}.",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )

            else -> ResultList(c, st, s)
        }
    }
}

@Composable
private fun SearchField(
    value: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    onClear: () -> Unit,
    focus: FocusRequester,
    modifier: Modifier = Modifier
) {
    val tv = LocalTv.current
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier
            .height(if (tv) 52.dp else 44.dp)
            .clip(shape)
            .background(Palette.surfaceHigh, shape)
            .border(1.dp, Palette.hairline, shape)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SearchIcon(size = 18.dp, color = Palette.subtext)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.text.isEmpty()) {
                Txt("Search files and folders", size = 16.sp, color = Palette.faint)
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = Palette.text, fontSize = 16.sp),
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onChange(value) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
            )
        }
        if (value.text.isNotEmpty()) {
            Tappable(
                onClick = onClear,
                modifier = Modifier.height(34.dp),
                shape = RoundedCornerShape(percent = 50),
                pressedFill = Palette.track,
                padding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                Txt("Clear", size = 13.sp, color = Palette.subtext)
            }
        }
    }
}

@Composable
private fun ResultList(c: BrowserController, st: BrowserState, s: SearchState) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        item(key = "count") {
            val n = s.results.size
            val text = buildString {
                append(n).append(if (n == 1) " result" else " results")
                if (s.capped) append(" - showing the first ").append(FileSearch.LIMIT)
                if (s.running) append(" - still searching...")
            }
            Txt(text, size = 12.sp, color = Palette.subtext, modifier = Modifier.padding(start = 6.dp, top = 4.dp, bottom = 6.dp))
        }
        itemsIndexed(s.results, key = { _, e -> e.key }) { _, e ->
            FileRow(
                e = e,
                selected = false,
                selecting = false,
                compact = st.compactRows,
                focusRequester = null,
                onFocused = {},
                onClick = { c.openSearchResult(e) },
                onLongClick = { c.revealSearchResult(e) },
                subtitle = resultSubtitle(e)
            )
        }
    }
}

/** "Download/Movies  -  1.2 GB": where it lives, plus the size for files. */
private fun resultSubtitle(e: FileEntry): String {
    val path = (e.location as? Location.Fs)?.path ?: return ""
    val parent = File(path).parent ?: ""
    return if (e.isDir) parent else parent + "  -  " + Format.bytes(e.size)
}
