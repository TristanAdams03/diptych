package com.diptych.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics

/** Keeps visited tab subtrees alive without measuring/drawing inactive tabs. */
@Composable
fun KeepAliveTabSlot(active: Boolean, content: @Composable () -> Unit) {
    val mod = if (active) {
        Modifier.fillMaxSize()
    } else {
        Modifier.fillMaxSize().clearAndSetSemantics {}.layout { _, _ -> layout(0, 0) {} }
    }
    Box(mod) { content() }
}
