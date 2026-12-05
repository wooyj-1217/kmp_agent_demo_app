package com.yeobaek.memo.platform

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import com.yeobaek.memo.IosPasteCallback
import com.yeobaek.memo.IosPasteProvider
import kotlinx.cinterop.ExperimentalForeignApi

internal val LocalIosPasteProvider = staticCompositionLocalOf<IosPasteProvider> { error("iOS paste provider is required") }

@OptIn(ExperimentalForeignApi::class, ExperimentalComposeUiApi::class)
@Composable
internal actual fun TokenPasteButton(enabled: Boolean, readText: suspend () -> String?, onPaste: (String?) -> Unit, onFailure: () -> Unit) {
    val provider = LocalIosPasteProvider.current
    val pasted = rememberUpdatedState(onPaste)
    val failed = rememberUpdatedState(onFailure)
    UIKitView(
        factory = { provider.makePasteControl(object : IosPasteCallback {
            override fun onPaste(text: String?) {
                if (text == null) failed.value() else pasted.value(text)
            }
        }) },
        modifier = Modifier.fillMaxWidth().height(48.dp),
        properties = UIKitInteropProperties(
            interactionMode = UIKitInteropInteractionMode.NonCooperative,
            isNativeAccessibilityEnabled = true,
        ),
        update = { provider.setPasteControlEnabled(it, enabled) },
    )
}
