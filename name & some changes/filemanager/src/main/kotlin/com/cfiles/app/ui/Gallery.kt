package com.cfiles.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.cfiles.app.media.GalleryStore
import com.cfiles.app.media.MediaFilter
import com.cfiles.app.media.MediaItem
import kotlinx.coroutines.delay

private const val THUMB_PX = 320

/**
 * Gallery tab: every photo and video on the device (MediaStore), newest first, as a square grid.
 * Tapping an item opens it in the user's own viewer / player.
 */
@Composable
fun GalleryContent(
    c: BrowserController,
    st: BrowserState,
    actions: HostActions,
    padding: PaddingValues,
    overlayOpen: Boolean
) {
    val tv = LocalTv.current
    val firstFocus = remember { FocusRequester() }

    // Re-read every time the tab opens, so new photos show up. The old list stays visible meanwhile.
    LaunchedEffect(st.hasMediaAccess) {
        if (st.hasMediaAccess) c.loadGallery()
    }
    LaunchedEffect(overlayOpen, st.hasMediaAccess) {
        if (tv && !overlayOpen) {
            delay(200)
            runCatching { firstFocus.requestFocus() }
        }
    }

    if (!st.hasMediaAccess) {
        EmptyState(
            title = "Allow access to photos and videos",
            subtitle = "The Gallery shows the photos and videos stored on this device. Nothing leaves your device.",
            icon = { GalleryIcon(size = 28.dp) },
            actionLabel = "Allow access",
            onAction = { actions.requestMediaAccess() },
            actionFocus = firstFocus,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        )
        return
    }

    val g = st.gallery
    val shown = remember(g.items, g.filter) {
        when (g.filter) {
            MediaFilter.All -> g.items
            MediaFilter.Photos -> g.items.filter { !it.isVideo }
            MediaFilter.Videos -> g.items.filter { it.isVideo }
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = if (tv) 170.dp else 104.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        item(key = "filter", span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.padding(bottom = 8.dp)) {
                Segmented(
                    options = MediaFilter.entries.map { it.label to it },
                    selected = g.filter,
                    onSelect = { c.setMediaFilter(it) },
                    modifier = Modifier.widthIn(max = 320.dp),
                    focusRequester = firstFocus
                )
            }
        }
        if (shown.isEmpty()) {
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    title = if (g.loading) "Loading..." else "No photos or videos",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 80.dp)
                )
            }
        } else {
            items(shown, key = { it.key }) { item ->
                Thumb(item, onClick = { actions.openUri(item.uri, item.mime) })
            }
        }
    }
}

@Composable
private fun Thumb(item: MediaItem, onClick: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState(GalleryStore.cached(item), item.key) {
        if (value == null) value = GalleryStore.thumbnail(context, item, THUMB_PX)
    }
    Tappable(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f),
        shape = RoundedCornerShape(6.dp),
        fill = Palette.surface,
        pressedFill = Palette.surfaceHigh
    ) {
        Box(Modifier.fillMaxSize()) {
            val b = bitmap
            if (b != null) {
                Image(
                    bitmap = b,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (item.isVideo) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    PlayIcon(size = 12.dp)
                }
            }
        }
    }
}
