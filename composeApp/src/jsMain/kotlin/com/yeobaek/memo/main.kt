package com.yeobaek.memo

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.yeobaek.memo.platform.webDependencies
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import org.jetbrains.skiko.wasm.onWasmReady
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import org.jetbrains.compose.resources.preloadFont
import org.jetbrains.compose.resources.ExperimentalResourceApi
import com.yeobaek.memo.resources.Res
import com.yeobaek.memo.resources.noto_color_emoji
import com.yeobaek.memo.resources.noto_sans_kr

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    onWasmReady {
        val dependencies = webDependencies()
        ComposeViewport(requireNotNull(document.getElementById("ComposeTarget")) as HTMLElement) {
            EmojiReady { App(dependencies) }
        }
    }
}

@OptIn(ExperimentalTextApi::class, ExperimentalResourceApi::class)
@Composable
private fun EmojiReady(content: @Composable () -> Unit) {
    val emoji by preloadFont(Res.font.noto_color_emoji)
    val korean by preloadFont(Res.font.noto_sans_kr)
    val resolver = LocalFontFamilyResolver.current
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(resolver, emoji, korean) {
        // Font(resource) initially returns an empty placeholder on web. Wait for real
        // resource fonts before registering fallback faces or measuring persisted notes.
        val loadedEmoji = emoji ?: return@LaunchedEffect
        val loadedKorean = korean ?: return@LaunchedEffect
        resolver.preload(FontFamily(loadedEmoji))
        resolver.preload(FontFamily(loadedKorean))
        ready = true
    }
    if (ready) content()
}
