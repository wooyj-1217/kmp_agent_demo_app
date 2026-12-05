package com.yeobaek.memo.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

// Keep Compose's semantics node identities stable while applying browser modal isolation.
// Removing/recreating the background semantics subtree corrupts the pinned web listener's maps.
@Composable
internal actual fun dialogBackgroundModifier(blocked: Boolean): Modifier {
    val focus = remember { FocusRequester() }
    LaunchedEffect(blocked) {
        if (blocked) focus.saveFocusedChild()
        else { withFrameNanos { }; focus.restoreFocusedChild() }
    }
    DisposableEffect(blocked) {
        val dispose: dynamic = if (blocked) js("""(function () {
            var roots = [document];
            function collect(root) { var elements = root.querySelectorAll('*');
                for (var i = 0; i < elements.length; i++) {
                    var element = elements[i];
                    if (element.shadowRoot) { roots.push(element.shadowRoot); collect(element.shadowRoot); }
                }
            }
            collect(document);
            function update() { for (var i = 0; i < roots.length; i++) {
                var background = roots[i].querySelector('#memo-dialog-background');
                if (background) {
                    if (!background.inert) background.inert = true;
                    if (background.getAttribute('aria-hidden') !== 'true') background.setAttribute('aria-hidden', 'true');
                }
            }}
            var observer = new MutationObserver(update);
            for (var i = 0; i < roots.length; i++) observer.observe(roots[i], {subtree:true, childList:true, attributes:true});
            update();
            return function () { observer.disconnect(); for (var i = 0; i < roots.length; i++) {
                var background = roots[i].querySelector('#memo-dialog-background');
                if (background) { background.inert = false; background.removeAttribute('aria-hidden'); }
            }};
        })()""") else null
        onDispose { if (dispose != null) dispose() }
    }
    return Modifier.focusRequester(focus).focusProperties {
        onEnter = { if (blocked) cancelFocusChange() }
    }.focusGroup().semantics { testTag = "memo-dialog-background" }
}

@Composable
internal actual fun MemoAlertDialog(onDismissRequest: () -> Unit, title: @Composable () -> Unit,
    text: @Composable () -> Unit, confirmButton: @Composable () -> Unit, dismissButton: @Composable () -> Unit) {
    val host = LocalInlineDialogHost.current
    val dismiss = rememberUpdatedState(onDismissRequest)
    val heading = rememberUpdatedState(title)
    val body = rememberUpdatedState(text)
    val confirm = rememberUpdatedState(confirmButton)
    val cancel = rememberUpdatedState(dismissButton)
    val entry = remember {
        InlineDialogEntry { active ->
            val focus = remember { FocusRequester() }
            val manager = LocalFocusManager.current
            LaunchedEffect(active) { if (active) focus.requestFocus() }
            Box(Modifier.fillMaxSize()
                .then(if (active) Modifier else Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false })
                .onPreviewKeyEvent {
                    if (!active || it.type != KeyEventType.KeyDown) false
                    else when (it.key) {
                        Key.Escape -> { dismiss.value(); true }
                        Key.Tab -> {
                            val direction = if (it.isShiftPressed) FocusDirection.Previous else FocusDirection.Next
                            if (!manager.moveFocus(direction)) { focus.requestFocus(); manager.moveFocus(direction) }
                            true
                        }
                        else -> false
                    }
                }, contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f))
                    .focusProperties { canFocus = false }.clickable { if (active) dismiss.value() }.clearAndSetSemantics {})
                Surface(Modifier.padding(24.dp).widthIn(max = 560.dp).fillMaxWidth()
                    .focusRequester(focus).focusable(active)
                    .semantics { paneTitle = "대화상자" }
                    .pointerInput(Unit) { detectTapGestures {} },
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surface, tonalElevation = 6.dp) {
                    Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        ProvideTextStyle(MaterialTheme.typography.headlineSmall) { heading.value() }
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) { body.value() }
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                            confirm.value()
                            cancel.value()
                        }
                    }
                }
            }
        }
    }
    DisposableEffect(host, entry) {
        host.entries.add(entry)
        onDispose { host.entries.remove(entry) }
    }
}
