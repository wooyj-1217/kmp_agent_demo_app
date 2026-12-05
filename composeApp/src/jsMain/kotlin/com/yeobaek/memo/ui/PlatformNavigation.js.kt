package com.yeobaek.memo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlinx.browser.window
import org.w3c.dom.events.Event

@Composable
actual fun PlatformNavigation(editorId: String?, hasUnsavedInput: Boolean, onNavigate: (String?) -> Unit) {
    DisposableEffect(editorId, hasUnsavedInput) {
        fun location(id: String?) = window.location.pathname + window.location.search + if (id == null) "" else "#note/$id"
        val wanted = if (editorId == null) "" else "#note/$editorId"
        if (window.location.hash != wanted) {
            if (editorId == null) window.history.replaceState(null, "", location(null))
            else window.history.pushState(null, "", location(editorId))
        }
        val beforeUnload: (Event) -> Unit = { event ->
            if (hasUnsavedInput) {
                event.preventDefault()
                event.asDynamic().returnValue = ""
            }
        }
        val popState: (Event) -> Unit = {
            val hash = window.location.hash
            val next = hash.takeIf { it.startsWith("#note/") }?.removePrefix("#note/")?.takeIf { it.isNotBlank() }
            if (next != editorId) {
                if (hasUnsavedInput) window.history.pushState(null, "", location(editorId))
                onNavigate(next)
            }
        }
        window.addEventListener("beforeunload", beforeUnload)
        window.addEventListener("popstate", popState)
        onDispose {
            window.removeEventListener("beforeunload", beforeUnload)
            window.removeEventListener("popstate", popState)
        }
    }
}
