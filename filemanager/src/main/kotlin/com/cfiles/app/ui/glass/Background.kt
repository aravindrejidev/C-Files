package com.cfiles.app.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.cfiles.app.ui.Palette

/**
 * The app canvas: pure black. It is a separate composable only so that the glass layers have one clearly
 * defined "wallpaper" to sit on (and so that it can be recorded as a backdrop in Full mode).
 */
@Composable
fun AppBackground(modifier: Modifier = Modifier) {
    Box(modifier.background(Palette.bgBase))
}
