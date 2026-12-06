package com.diptych.app.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp

/** Minimalist dual-pane Diptych mark matching the launcher icon: slate-white left pane + mint-teal right pane. */
@Composable
fun HingeMark(modifier: Modifier = Modifier) {
    Canvas(modifier.size(9.5.dp + 3.dp + 9.5.dp, 16.dp)) {
        val paneW = 9.5.dp.toPx()
        val paneH = 16.dp.toPx()
        val gap = 3.dp.toPx()
        val r = CornerRadius(2.2.dp.toPx())
        drawRoundRect(
            color = ShellColors.Ink,
            topLeft = Offset.Zero,
            size = Size(paneW, paneH),
            cornerRadius = r,
        )
        drawRoundRect(
            color = ShellColors.Brass,
            topLeft = Offset(paneW + gap, 0f),
            size = Size(paneW, paneH),
            cornerRadius = r,
        )
    }
}
