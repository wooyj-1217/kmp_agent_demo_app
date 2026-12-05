package com.yeobaek.memo.ui

import androidx.compose.ui.semantics.SemanticsPropertyReceiver

/** Supplies the editable value where the native accessibility bridge requires it. */
expect fun SemanticsPropertyReceiver.platformInputValue(value: String)
