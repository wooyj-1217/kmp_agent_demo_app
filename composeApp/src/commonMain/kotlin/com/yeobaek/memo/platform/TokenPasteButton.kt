package com.yeobaek.memo.platform

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal expect fun TokenPasteButton(enabled: Boolean, readText: suspend () -> String?, onPaste: (String?) -> Unit, onFailure: () -> Unit)

@Composable
internal fun DefaultTokenPasteButton(enabled: Boolean, readText: suspend () -> String?, onPaste: (String?) -> Unit, onFailure: () -> Unit) {
    val scope = rememberCoroutineScope()
    TextButton(enabled = enabled, onClick = {
        scope.launch {
            try { onPaste(readText()) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Throwable) { onFailure() }
        }
    }) { Text("토큰 붙여넣기") }
}
