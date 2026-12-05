package com.yeobaek.memo.ui

import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.stateDescription

actual fun SemanticsPropertyReceiver.platformInputValue(value: String) {
    stateDescription = value
}
