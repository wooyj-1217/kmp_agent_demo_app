package com.yeobaek.memo.ui

import com.yeobaek.memo.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface ConnectionVault {
    @Throws(Exception::class)
    fun load(): WorkspaceConnection?
    @Throws(Exception::class)
    fun save(connection: WorkspaceConnection)
}

class AppDependencies(
    val openStore: suspend () -> ClientStore,
    val remote: RemoteSync,
    val vault: ConnectionVault,
    val copyText: suspend (String) -> Unit,
    val readText: suspend () -> String? = { null },
    val defaultServer: String,
    val dispose: () -> Unit = {},
    val initialNoteId: String? = null,
    val backgroundDispatcher: CoroutineDispatcher = Dispatchers.Default,
)

enum class SavePhase { DRAFT, WAITING, SAVING, SAVED, ERROR }
enum class SyncPhase { OFFLINE, SYNCING, SYNCED, ERROR }
data class Navigation(val id: String?, val create: Boolean = false)
data class Editor(val id: String, val title: String, val body: String, val dirty: Boolean = false, val epoch: Long = 0)

data class AppState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val snapshot: ClientSnapshot = ClientSnapshot(),
    val editor: Editor? = null,
    val savePhase: SavePhase = SavePhase.DRAFT,
    val localError: String? = null,
    val syncPhase: SyncPhase = SyncPhase.OFFLINE,
    val syncError: String? = null,
    val query: String = "",
    val visible: Int = 20,
    val navigation: Navigation? = null,
    val deleting: Boolean = false,
    val deleteFailed: Boolean = false,
    val connectionDialog: Boolean = false,
    val connectionServer: String = "",
    val connectionError: String? = null,
    val connecting: Boolean = false,
    val notice: String? = null,
)

class AppModel(private val dependencies: AppDependencies, private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(AppState(connectionServer = dependencies.defaultServer))
    val state: StateFlow<AppState> = mutable
    private var store: ClientStore? = null
    private var coordinator: SyncCoordinator? = null
    private var connection: WorkspaceConnection? = null
    private var debounce: Job? = null
    private var syncJob: Job? = null
    private var periodic: Job? = null
    private var opening: Job? = null
    private val saves = Mutex()
    private var epoch = 0L

    fun open() {
        if (store != null || opening?.isActive == true) return
        opening = scope.launch {
            mutable.update { it.copy(loading = true, loadError = null) }
            try {
                val opened = dependencies.openStore()
                val snapshot = opened.read()
                store = opened
                coordinator = SyncCoordinator(opened, dependencies.remote, saves) { result -> acceptSnapshot(result.snapshot, result.editorRemaps) }
                mutable.update { it.copy(loading = false, snapshot = snapshot) }
                dependencies.initialNoteId?.let { performNavigation(Navigation(it)) }
                try {
                    connection = withContext(dependencies.backgroundDispatcher) { dependencies.vault.load()?.validated() }
                    connection?.let { value -> mutable.update { it.copy(connectionServer = value.server) } }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    mutable.update { it.copy(connectionError = "연결 정보를 읽지 못했습니다. 토큰을 다시 입력해 주세요.") }
                }
                requestSync()
                periodic = scope.launch {
                    while (isActive) {
                        delay(20_000)
                        requestSync()
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                mutable.update { it.copy(loading = false, loadError = "기기의 메모를 읽지 못했습니다. 저장소를 지우지 말고 다시 시도해 주세요.") }
            }
        }
    }

    fun query(value: String) { mutable.update { it.copy(query = value, visible = 20) } }
    fun more() { mutable.update { it.copy(visible = it.visible + 20) } }
    fun navigate(id: String?, create: Boolean = false) {
        if (mutable.value.deleting) return
        val target = Navigation(id, create)
        if (mutable.value.editor?.dirty == true) {
            debounce?.cancel()
            mutable.update { it.copy(navigation = target) }
        }
        else performNavigation(target)
    }

    private fun performNavigation(target: Navigation) {
        debounce?.cancel()
        epoch++
        val value = if (target.create) Editor(newOperationId(), "", "", epoch = epoch)
        else target.id?.let { id -> mutable.value.snapshot.notes[id]?.value?.takeUnless { it.deleted }?.let { Editor(id, it.title, it.body, epoch = epoch) } }
        mutable.update { it.copy(
            editor = value, navigation = null, localError = null, deleteFailed = false,
            savePhase = if (target.create) SavePhase.DRAFT else SavePhase.SAVED,
            notice = if (target.id != null && value == null) "메모를 찾을 수 없습니다" else null,
        ) }
    }

    fun keepEditing() {
        mutable.update { it.copy(navigation = null) }
        if (mutable.value.savePhase == SavePhase.WAITING) mutable.value.editor?.takeIf { it.dirty }?.let(::scheduleSave)
    }
    fun discardAndNavigate() {
        if (mutable.value.savePhase != SavePhase.SAVING) mutable.value.navigation?.let { performNavigation(it) }
    }
    fun saveAndNavigate() {
        if (mutable.value.navigation == null) return
        val editor = mutable.value.editor ?: return
        scope.launch { commit(editor, explicit = true) }
    }

    fun edit(title: String, body: String) {
        if (mutable.value.deleting) return
        val editor = mutable.value.editor ?: return
        epoch++
        val changed = editor.copy(title = title, body = body, dirty = true, epoch = epoch)
        mutable.update { it.copy(editor = changed, savePhase = SavePhase.WAITING, localError = null, deleteFailed = false, notice = null) }
        scheduleSave(changed)
    }

    private fun scheduleSave(editor: Editor) {
        debounce?.cancel()
        debounce = scope.launch {
            delay(500)
            // A later edit cancels the timer, not a database write already in flight.
            scope.launch { commit(editor) }
        }
    }

    fun retrySave() { mutable.value.editor?.let { editor -> scope.launch { commit(editor, explicit = true) } } }

    private suspend fun commit(editor: Editor, explicit: Boolean = false): Boolean = saves.withLock {
        if (!explicit && mutable.value.navigation != null) return@withLock false
        val currentEditor = mutable.value.editor?.takeIf { it.epoch == editor.epoch } ?: return@withLock false
        val targetId = currentEditor.id
        val db = store ?: return@withLock false
        mutable.update { it.copy(savePhase = SavePhase.SAVING, localError = null) }
        try {
            val id = newOperationId()
            val now = currentTimestamp()
            val snapshot = db.update { ClientEdits.save(it, targetId, editor.title, editor.body, id, now) }
            acceptSnapshot(snapshot)
            val unchanged = mutable.value.editor?.epoch == editor.epoch
            if (unchanged) mutable.update { it.copy(
                editor = it.editor?.copy(dirty = false), localError = null,
                savePhase = if (snapshot.notes[targetId] == null) SavePhase.DRAFT else SavePhase.SAVED,
            ) }
            if (unchanged) mutable.value.navigation?.let { performNavigation(it) }
            requestSync()
            unchanged
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (mutable.value.editor?.epoch == editor.epoch) mutable.update { it.copy(
                savePhase = SavePhase.ERROR,
                localError = if (error is IllegalArgumentException) "저장 한도를 초과했습니다. 제목 300자·본문 100000자 이내로 줄이거나 복사해 주세요." else "기기에 저장하지 못했습니다. 입력은 이 화면에 유지됩니다. 강제 종료하면 저장되지 않은 내용은 사라질 수 있습니다.",
            ) }
            false
        }
    }

    fun deleteSelected() {
        val editor = mutable.value.editor ?: return
        debounce?.cancel()
        epoch++
        mutable.update { it.copy(editor = it.editor?.copy(epoch = epoch), deleting = true, deleteFailed = false) }
        scope.launch {
            saves.withLock {
                try {
                    val db = store ?: error("Store is not open")
                    val targetId = mutable.value.editor?.id ?: editor.id
                    val operation = newOperationId()
                    val time = currentTimestamp()
                    val snapshot = db.update { ClientEdits.delete(it, targetId, operation, time) }
                    acceptSnapshot(snapshot)
                    performNavigation(Navigation(null))
                    requestSync()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { mutable.update { it.copy(localError = "삭제 내용을 기기에 기록하지 못했습니다. 다시 시도해 주세요.", savePhase = SavePhase.ERROR, deleteFailed = true) } }
                finally { mutable.update { it.copy(deleting = false) } }
            }
        }
    }

    fun copyDraft() {
        val editor = mutable.value.editor ?: return
        scope.launch {
            try {
                dependencies.copyText(listOf(editor.title, editor.body).joinToString("\n\n"))
                mutable.update { it.copy(notice = "텍스트를 복사했습니다") }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.update { it.copy(notice = "복사하지 못했습니다. 본문을 선택해 복사해 주세요.") } }
        }
    }

    fun showConnection(show: Boolean) { mutable.update { it.copy(connectionDialog = show, connectionError = null) } }
    fun connect(server: String, token: String) {
        if (mutable.value.connecting || syncJob?.isActive == true) return
        scope.launch {
            mutable.update { it.copy(connecting = true, connectionError = null) }
            try {
                val checked = WorkspaceConnection(server, token).validated()
                withContext(dependencies.backgroundDispatcher) { dependencies.vault.save(checked) }
                connection = checked
                mutable.update { it.copy(connectionDialog = false, connectionServer = checked.server, syncError = null) }
                requestSync(manual = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { mutable.update { it.copy(connectionError = (error as? SyncFailure)?.problem?.message ?: "연결 정보를 안전하게 저장하지 못했습니다.") } }
            finally { mutable.update { it.copy(connecting = false) } }
        }
    }

    private var automaticRetry = true
    fun requestSync(manual: Boolean = false) {
        if (syncJob?.isActive == true || (!manual && !automaticRetry)) return
        val value = connection ?: return
        val sync = coordinator ?: return
        if (manual) automaticRetry = true
        syncJob = scope.launch {
            mutable.update { it.copy(syncPhase = SyncPhase.SYNCING, syncError = null) }
            try {
                do {
                    val result = sync.sync(value)
                    if (result.snapshot.pending.isEmpty()) break
                    delay(100)
                } while (connection === value)
                automaticRetry = true
                mutable.update { it.copy(syncPhase = SyncPhase.SYNCED) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val problem = (error as? SyncFailure)?.problem
                automaticRetry = problem?.retryAutomatically ?: true
                mutable.update { it.copy(syncPhase = if (problem == SyncProblem.UNAVAILABLE) SyncPhase.OFFLINE else SyncPhase.ERROR, syncError = problem?.message ?: "동기화 내용을 기기에 반영하지 못했습니다. 전송 대기 메모는 유지됩니다.") }
            }
        }
    }

    private fun acceptSnapshot(snapshot: ClientSnapshot, remaps: Map<String, String> = emptyMap()) {
        mutable.update { state ->
            if (snapshot.generation < state.snapshot.generation) state else {
                var editor = state.editor
                if (editor != null) {
                    val redirected = remaps[editor.id]
                    if (redirected != null) editor = editor.copy(id = redirected)
                    val local = snapshot.notes[editor.id]?.value
                    if (!editor.dirty && local != null && !local.deleted) editor = editor.copy(title = local.title, body = local.body)
                    if (!editor.dirty && local?.deleted == true) editor = null
                }
                state.copy(snapshot = snapshot, editor = editor)
            }
        }
    }
}
