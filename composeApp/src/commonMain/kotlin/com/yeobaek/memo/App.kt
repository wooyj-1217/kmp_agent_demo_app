package com.yeobaek.memo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yeobaek.memo.model.displayTitle
import com.yeobaek.memo.model.searchNotes
import com.yeobaek.memo.ui.*
import com.yeobaek.memo.resources.Res
import com.yeobaek.memo.resources.noto_sans_kr
import org.jetbrains.compose.resources.Font
import com.yeobaek.memo.platform.TokenPasteButton
import com.yeobaek.memo.platform.MemoAlertDialog
import com.yeobaek.memo.platform.InlineDialogHost
import com.yeobaek.memo.platform.InlineDialogHostState
import com.yeobaek.memo.platform.LocalInlineDialogHost
import com.yeobaek.memo.platform.dialogBackgroundModifier
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel

private val Ink = Color(0xFF17212B)
private val Muted = Color(0xFF52606D)
private val Accent = Color(0xFF2459C4)
private val PageBackground = Color(0xFFF5F6F8)

private fun memoTypography(family: FontFamily): Typography = Typography().let { base ->
    base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = family),
        displayMedium = base.displayMedium.copy(fontFamily = family),
        displaySmall = base.displaySmall.copy(fontFamily = family),
        headlineLarge = base.headlineLarge.copy(fontFamily = family),
        headlineMedium = base.headlineMedium.copy(fontFamily = family),
        headlineSmall = base.headlineSmall.copy(fontFamily = family),
        titleLarge = base.titleLarge.copy(fontFamily = family),
        titleMedium = base.titleMedium.copy(fontFamily = family),
        titleSmall = base.titleSmall.copy(fontFamily = family),
        bodyLarge = base.bodyLarge.copy(fontFamily = family),
        bodyMedium = base.bodyMedium.copy(fontFamily = family),
        bodySmall = base.bodySmall.copy(fontFamily = family),
        labelLarge = base.labelLarge.copy(fontFamily = family),
        labelMedium = base.labelMedium.copy(fontFamily = family),
        labelSmall = base.labelSmall.copy(fontFamily = family),
    )
}

@Composable
fun App(dependencies: AppDependencies) {
    val scope = rememberCoroutineScope()
    val model = remember(dependencies) { AppModel(dependencies, scope) }
    val state by model.state.collectAsState()
    val keepEditingFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    LaunchedEffect(state.query) { listState.requestScrollToItem(0) }
    LaunchedEffect(state.editor?.id) {
        if (state.editor != null && state.snapshot.notes[state.editor?.id] == null) listState.requestScrollToItem(0)
    }
    LaunchedEffect(model) { model.open() }
    DisposableEffect(dependencies) {
        onDispose {
            scope.coroutineContext[Job]?.invokeOnCompletion { dependencies.dispose() }
            scope.cancel()
        }
    }
    PlatformNavigation(state.editor?.id, state.editor?.dirty == true || state.deleting) { model.navigate(it) }
    val family = FontFamily(Font(Res.font.noto_sans_kr))
    val typography = remember(family) { memoTypography(family) }
    val dialogHost = remember { InlineDialogHostState() }
    MaterialTheme(typography = typography, colorScheme = lightColorScheme(primary = Accent, background = PageBackground, surface = Color.White, onSurface = Ink, error = Color(0xFFB42318))) {
        CompositionLocalProvider(LocalInlineDialogHost provides dialogHost) {
        Box(Modifier.fillMaxSize()) {
        Surface(Modifier.fillMaxSize().then(dialogBackgroundModifier(dialogHost.entries.isNotEmpty())), color = PageBackground) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("여백", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { model.showConnection(true) }, enabled = !state.loading) {
                        Text(if (state.syncPhase == SyncPhase.SYNCING) "동기화 중…" else "작업공간 연결")
                    }
                }
                when {
                    state.loading -> Column(Modifier.padding(32.dp)) { CircularProgressIndicator(); Text("기기의 메모를 여는 중입니다", Modifier.padding(top = 16.dp)) }
                    state.loadError != null -> Column(Modifier.padding(24.dp)) {
                        Text(state.loadError!!, color = MaterialTheme.colorScheme.error)
                        Button(onClick = model::open, modifier = Modifier.padding(top = 16.dp)) { Text("다시 열기") }
                    }
                    else -> BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val wide = maxWidth >= 840.dp
                        if (wide) Row(Modifier.fillMaxSize()) {
                            MemoList(state, model, listState, Modifier.width(320.dp).fillMaxHeight())
                            VerticalDivider()
                            MemoEditor(state, model, Modifier.weight(1f).fillMaxHeight(), showBack = false)
                        } else if (state.editor == null) MemoList(state, model, listState, Modifier.fillMaxSize())
                        else MemoEditor(state, model, Modifier.fillMaxSize(), showBack = true)
                    }
                }
            }
        }
        if (state.navigation != null) MemoAlertDialog(
            onDismissRequest = model::keepEditing,
            title = { Text("저장되지 않은 입력이 있습니다") },
            text = { Text(if (state.savePhase == SavePhase.SAVING) "기기에 저장하는 중입니다. 완료되면 이동하고, 실패하면 입력을 이 화면에 유지합니다." else "지금 이동하면 기기에 기록하지 못한 입력은 사라집니다. 강제 종료 시에도 복구를 보장할 수 없습니다.") },
            confirmButton = { TextButton(onClick = model::saveAndNavigate, enabled = state.savePhase != SavePhase.SAVING) { Text("다시 저장하고 이동") } },
            dismissButton = {
                Row {
                    TextButton(onClick = model::keepEditing, modifier = Modifier.focusRequester(keepEditingFocus)) { Text("계속 편집") }
                    TextButton(onClick = model::discardAndNavigate, enabled = state.savePhase != SavePhase.SAVING) { Text("버리고 이동") }
                }
                LaunchedEffect(Unit) { withFrameNanos { }; keepEditingFocus.requestFocus() }
            },
        )
        if (state.connectionDialog) ConnectionDialog(state, model, dependencies.readText)
        InlineDialogHost()
        }
        }
    }
}

@Composable
private fun MemoList(state: AppState, model: AppModel, listState: LazyListState, modifier: Modifier) {
    val matches = remember(state.snapshot.generation, state.query) { searchNotes(state.snapshot.notes.values.map { it.value }, state.query) }
    val pendingIds = remember(state.snapshot.generation) { state.snapshot.pending.map { it.mutation.noteId }.toSet() }
    Column(modifier.padding(16.dp)) {
        Button(onClick = { model.navigate(null, create = true) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("새 메모") }
        OutlinedTextField(
            state.query, model::query, Modifier.fillMaxWidth().padding(top = 16.dp).semantics { contentDescription = "제목·본문 검색" },
            label = { Text("제목·본문 검색") }, singleLine = true,
            trailingIcon = { if (state.query.isNotEmpty()) TextButton(onClick = { model.query("") }) { Text("지우기") } },
        )
        Text("${matches.size}개 중 ${minOf(matches.size, state.visible)}개 표시", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.labelMedium, color = Muted)
        if (matches.isEmpty()) Column(Modifier.padding(top = 24.dp)) {
            Text(if (state.query.isBlank()) "생각을 적을 빈 공간입니다" else "검색 결과가 없습니다", fontWeight = FontWeight.SemiBold)
            Text(if (state.query.isBlank()) "새 메모를 눌러 시작해 보세요." else "다른 단어로 검색하거나 검색어를 지워 보세요.", Modifier.padding(top = 8.dp), color = Muted)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            items(matches.take(state.visible), key = { it.id }) { note ->
                val selected = state.editor?.id == note.id
                Column(Modifier.fillMaxWidth().background(if (selected) Color(0xFFE8EFFD) else Color.Transparent).border(if (selected) 2.dp else 0.dp, if (selected) Accent else Color.Transparent).clickable { model.navigate(note.id) }.padding(horizontal = 12.dp, vertical = 16.dp)) {
                    Text(displayTitle(note.title), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, softWrap = true)
                    if (note.body.isNotBlank()) Text(note.body, Modifier.padding(top = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, color = Muted, lineHeight = 22.sp)
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(note.updatedAt.take(16).replace('T', ' '), style = MaterialTheme.typography.labelSmall, color = Muted)
                        if (note.id in pendingIds) Text("전송 대기", style = MaterialTheme.typography.labelSmall, color = Accent)
                        if (note.conflictOf != null) Text("보존 사본", style = MaterialTheme.typography.labelSmall, color = Accent)
                    }
                }
                HorizontalDivider(color = Color(0xFFE3E7EB))
            }
            if (matches.size > state.visible) item {
                TextButton(onClick = model::more, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("다음 20개 더 보기") }
            }
        }
        SyncStatus(state, model)
    }
}

@Composable
private fun MemoEditor(state: AppState, model: AppModel, modifier: Modifier, showBack: Boolean) {
    // Feed accepted input back to BasicTextField without waiting for Flow collection.
    // Collected model snapshots win at equal epoch (save, sync refresh, discard).
    var localEditor by remember(state.editor?.id) { mutableStateOf(model.state.value.editor) }
    val collectedEditor = state.editor
    val immediateEditor = localEditor
    val editor = when {
        collectedEditor == null -> null
        immediateEditor == null -> collectedEditor
        collectedEditor.epoch >= immediateEditor.epoch -> collectedEditor
        else -> immediateEditor
    }
    var confirmDelete by remember(editor?.id) { mutableStateOf(false) }
    Column(modifier.background(Color.White).padding(horizontal = 24.dp, vertical = 16.dp)) {
        if (editor == null) {
            Spacer(Modifier.height(32.dp))
            Text("메모를 선택하거나 새로 작성하세요", style = MaterialTheme.typography.headlineSmall)
            state.notice?.let { Text(it, Modifier.padding(top = 16.dp), color = Muted) }
            return@Column
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (showBack) TextButton(onClick = { model.navigate(null) }) { Text("목록으로") }
            Text(when (state.savePhase) {
                SavePhase.DRAFT -> "입력하면 기기에 저장됩니다"
                SavePhase.WAITING -> "저장 대기"
                SavePhase.SAVING -> "기기에 저장 중…"
                SavePhase.SAVED -> "기기에 저장됨"
                SavePhase.ERROR -> "저장하지 못함"
            }, Modifier.padding(vertical = 12.dp), color = if (state.savePhase == SavePhase.ERROR) MaterialTheme.colorScheme.error else Muted, style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { confirmDelete = true }, enabled = !state.deleting, modifier = Modifier.semantics { contentDescription = "선택한 메모 삭제" }) { Text(if (state.deleting) "삭제 중…" else "삭제", color = MaterialTheme.colorScheme.error) }
        }
        state.localError?.let { message ->
            Column(Modifier.fillMaxWidth().background(Color(0xFFFFF0ED)).padding(12.dp)) {
                Text(message, color = MaterialTheme.colorScheme.error)
                Row {
                    TextButton(onClick = { if (state.deleteFailed) model.deleteSelected() else model.retrySave() }, enabled = !state.deleting) { Text(if (state.deleteFailed) "삭제 재시도" else "저장 재시도") }
                    TextButton(onClick = model::copyDraft) { Text("텍스트 복사") }
                }
            }
        }
        if (state.snapshot.notes[editor.id]?.value?.conflictOf != null) Text("다른 기기의 입력과 겹쳐 양쪽 내용을 사본으로 보존했습니다.", Modifier.padding(vertical = 8.dp), color = Accent)
        Column(Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth().align(Alignment.CenterHorizontally).verticalScroll(rememberScrollState()).padding(top = 24.dp)) {
            BasicTextField(
                value = editor.title,
                enabled = !state.deleting,
                onValueChange = { title ->
                    val current = model.state.value.editor
                    if (current != null) {
                        model.edit(title, current.body)
                        localEditor = model.state.value.editor
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics { contentDescription = "메모 제목"; platformInputValue(editor.title) },
                textStyle = MaterialTheme.typography.headlineSmall.copy(color = Ink, fontSize = if (showBack) 24.sp else 28.sp, fontWeight = FontWeight.SemiBold, lineHeight = 36.sp),
                decorationBox = { inner -> Box { if (editor.title.isEmpty()) Text("제목 없음", fontSize = if (showBack) 24.sp else 28.sp, color = Muted); inner() } },
            )
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            BasicTextField(
                value = editor.body,
                enabled = !state.deleting,
                onValueChange = { body ->
                    val current = model.state.value.editor
                    if (current != null) {
                        model.edit(current.title, body)
                        localEditor = model.state.value.editor
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 360.dp).padding(bottom = 48.dp).semantics { contentDescription = "메모 본문"; platformInputValue(editor.body) },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink, fontSize = 16.sp, lineHeight = 30.sp),
                decorationBox = { inner -> Box(propagateMinConstraints = true) { if (editor.body.isEmpty()) Text("여기에 생각을 적어 보세요", color = Muted, fontSize = 16.sp); inner() } },
            )
        }
        state.notice?.let { Text(it, Modifier.padding(vertical = 8.dp), color = Muted) }
        SyncStatus(state, model)
    }
    if (confirmDelete && editor != null) MemoAlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("메모를 삭제할까요?") },
        text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Text(displayTitle(editor.title), fontWeight = FontWeight.SemiBold); Text("확인하면 목록에서 삭제하고 연결된 작업공간에도 반영합니다.", Modifier.padding(top = 12.dp)) } },
        confirmButton = { TextButton(onClick = { confirmDelete = false; model.deleteSelected() }, modifier = Modifier.semantics { contentDescription = "메모 삭제 확인" }) { Text("삭제", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("취소") } },
    )
}

@Composable
private fun SyncStatus(state: AppState, model: AppModel) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val label = when {
            state.editor?.dirty == true && state.savePhase == SavePhase.ERROR -> "기기 저장 실패 · 입력을 이 화면에 유지합니다"
            state.editor?.dirty == true && state.savePhase == SavePhase.SAVING -> "기기에 저장 중 · 동기화 대기"
            state.editor?.dirty == true -> "기기 저장 대기 · 동기화 대기"
            state.syncPhase == SyncPhase.SYNCING -> "동기화 중…"
            state.syncError != null -> state.syncError
            state.snapshot.pending.isNotEmpty() -> "기기에 보관됨 · ${state.snapshot.pending.size}개 변경 전송 대기"
            state.syncPhase == SyncPhase.SYNCED -> "작업공간과 동기화됨"
            else -> "오프라인 편집 · 연결하면 동기화됩니다"
        }
        Text(label ?: "", color = Muted, style = MaterialTheme.typography.labelMedium)
        if (state.syncError != null) TextButton(onClick = { model.requestSync(manual = true) }) { Text("동기화 재시도") }
    }
}

@Composable
private fun ConnectionDialog(state: AppState, model: AppModel, readText: suspend () -> String?) {
    var server by remember { mutableStateOf(state.connectionServer) }
    var token by remember { mutableStateOf("") }
    var pasteError by remember { mutableStateOf<String?>(null) }
    MemoAlertDialog(
        onDismissRequest = { if (!state.connecting) model.showConnection(false) },
        title = { Text("비공개 작업공간 연결") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("이 기기에 보관된 메모를 아래 작업공간과 동기화합니다. 토큰은 다른 사람에게 공유하지 마세요.")
                OutlinedTextField(server, { server = it }, modifier = Modifier.semantics { contentDescription = "서버 주소" }, label = { Text("서버 주소") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(token, { token = it }, modifier = Modifier.semantics { contentDescription = "작업공간 토큰" }, label = { Text("작업공간 토큰") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                TokenPasteButton(enabled = !state.connecting, readText = readText,
                    onPaste = { text ->
                        val value = text?.trim().orEmpty()
                        if (value.isEmpty()) pasteError = "클립보드에 텍스트가 없습니다."
                        else { token = value; pasteError = null }
                    },
                    onFailure = { pasteError = "붙여넣지 못했습니다. 토큰을 직접 입력해 주세요." },
                )
                pasteError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                state.connectionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = { model.connect(server, token) }, enabled = !state.connecting) { Text(if (state.connecting) "저장 중…" else "연결") } },
        dismissButton = { TextButton(onClick = { model.showConnection(false) }, enabled = !state.connecting) { Text("나중에") } },
    )
}
