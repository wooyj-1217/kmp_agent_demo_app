package com.yeobaek.memo.platform

import androidx.compose.runtime.Composable

@Composable
internal actual fun TokenPasteButton(enabled: Boolean, readText: suspend () -> String?, onPaste: (String?) -> Unit, onFailure: () -> Unit) =
    DefaultTokenPasteButton(enabled, readText, onPaste, onFailure)
