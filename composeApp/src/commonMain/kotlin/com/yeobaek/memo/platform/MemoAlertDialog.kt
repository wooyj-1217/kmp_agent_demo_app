package com.yeobaek.memo.platform

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

// Web dialogs share the viewport's semantics owner. Native platforms retain Material dialogs.
internal class InlineDialogHostState {
    val entries = mutableStateListOf<InlineDialogEntry>()
}
internal class InlineDialogEntry(val content: @Composable (Boolean) -> Unit)
internal val LocalInlineDialogHost = staticCompositionLocalOf<InlineDialogHostState> {
    error("Dialog host is required")
}

@Composable
internal expect fun dialogBackgroundModifier(blocked: Boolean): Modifier

@Composable
internal expect fun MemoAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
)

@Composable
internal fun InlineDialogHost() {
    val host = LocalInlineDialogHost.current
    host.entries.forEach { entry -> key(entry) { entry.content(entry === host.entries.lastOrNull()) } }
}
