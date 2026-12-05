package com.yeobaek.memo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

@Composable
actual fun PlatformNavigation(editorId: String?, hasUnsavedInput: Boolean, onNavigate: (String?) -> Unit) {
    BackHandler(enabled = editorId != null) { onNavigate(null) }
}
