package com.yeobaek.memo.ui

import androidx.compose.runtime.Composable

@Composable
actual fun PlatformNavigation(editorId: String?, hasUnsavedInput: Boolean, onNavigate: (String?) -> Unit) {
    // This root Compose controller uses its shared, guarded "목록으로" action.
}
