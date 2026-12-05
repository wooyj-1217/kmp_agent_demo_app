package com.yeobaek.memo.ui

import androidx.compose.runtime.Composable

@Composable
expect fun PlatformNavigation(editorId: String?, hasUnsavedInput: Boolean, onNavigate: (String?) -> Unit)
