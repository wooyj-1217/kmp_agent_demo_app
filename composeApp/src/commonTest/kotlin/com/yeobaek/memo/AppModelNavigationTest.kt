package com.yeobaek.memo

import com.yeobaek.memo.data.*
import com.yeobaek.memo.model.*
import com.yeobaek.memo.ui.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppModelNavigationTest {
    private val original = Note("note", "원문", "기존 본문", 1, false, "2026-11-18T00:00:00Z")

    @Test fun discardWhileNavigationDialogIsOpenDoesNotSaveThePausedDraft() = runTest {
        val store = Store(ClientSnapshot(mapOf("note" to LocalNote(original, 1, original)), cursor = 1))
        val model = model(store)
        model.open(); runCurrent()
        model.navigate("note")
        model.edit("버릴 입력", "새 본문")
        model.navigate(null)
        advanceTimeBy(1_000); runCurrent()
        assertEquals("원문", store.value.notes.getValue("note").value.title)
        assertNotNull(model.state.value.navigation)
        model.discardAndNavigate()
        advanceTimeBy(1_000); runCurrent()
        assertEquals("원문", store.value.notes.getValue("note").value.title)
        assertTrue(store.value.pending.isEmpty())
        assertNull(model.state.value.editor)
    }

    @Test fun keepEditingRestartsThePausedAutosaveTimer() = runTest {
        val store = Store(ClientSnapshot(mapOf("note" to LocalNote(original, 1, original)), cursor = 1))
        val model = model(store)
        model.open(); runCurrent()
        model.navigate("note")
        model.edit("유지할 입력", "새 본문")
        model.navigate(null)
        advanceTimeBy(1_000); runCurrent()
        model.keepEditing()
        advanceTimeBy(600); runCurrent()
        assertEquals("유지할 입력", store.value.notes.getValue("note").value.title)
        assertFalse(model.state.value.editor!!.dirty)
        assertNull(model.state.value.navigation)
    }

    @Test fun aWriteAlreadyInFlightFinishesBeforeNavigationCanDiscard() = runTest {
        val store = Store(ClientSnapshot(mapOf("note" to LocalNote(original, 1, original)), cursor = 1))
        val model = model(store)
        model.open(); runCurrent()
        model.navigate("note")
        store.gate = CompletableDeferred()
        model.edit("저장 중 입력", "새 본문")
        advanceTimeBy(600); runCurrent()
        assertEquals(SavePhase.SAVING, model.state.value.savePhase)
        model.navigate(null)
        model.discardAndNavigate()
        assertNotNull(model.state.value.editor)
        store.gate!!.complete(Unit)
        runCurrent()
        assertEquals("저장 중 입력", store.value.notes.getValue("note").value.title)
        assertNull(model.state.value.editor)
        assertNull(model.state.value.navigation)
    }

    @Test fun failedSaveKeepsDraftCopyAndNavigationUntilRetry() = runTest {
        val initial = ClientSnapshot(mapOf("note" to LocalNote(original, 1, original)), cursor = 1)
        val store = Store(initial)
        val copied = mutableListOf<String>()
        val model = model(store) { copied += it }
        model.open(); runCurrent(); model.navigate("note")
        store.failWrites = true
        model.edit("미저장 제목", "첫 줄\n복구 본문 👋")
        advanceTimeBy(600); runCurrent()
        assertEquals(SavePhase.ERROR, model.state.value.savePhase)
        assertNotNull(model.state.value.localError)
        assertTrue(model.state.value.editor!!.dirty)
        assertEquals(initial, store.value)
        model.navigate(null)
        assertNotNull(model.state.value.navigation)
        model.keepEditing()
        assertNull(model.state.value.navigation)
        assertEquals("첫 줄\n복구 본문 👋", model.state.value.editor!!.body)
        model.copyDraft(); runCurrent()
        assertEquals(listOf("미저장 제목\n\n첫 줄\n복구 본문 👋"), copied)
        assertEquals(initial, store.value)
        store.failWrites = false
        model.retrySave(); runCurrent()
        assertEquals(SavePhase.SAVED, model.state.value.savePhase)
        assertFalse(model.state.value.editor!!.dirty)
        assertNull(model.state.value.localError)
        model.navigate(null); model.navigate("note")
        assertEquals("첫 줄\n복구 본문 👋", model.state.value.editor!!.body)
    }

    @Test fun saveAndNavigateLeavesOnlyAfterSuccessfulRetry() = runTest {
        val store = Store(ClientSnapshot(mapOf("note" to LocalNote(original, 1, original)), cursor = 1))
        val model = model(store)
        model.open(); runCurrent(); model.navigate("note")
        store.failWrites = true
        model.edit("재시도 제목", "보존할 입력")
        advanceTimeBy(600); runCurrent(); model.navigate(null)
        model.saveAndNavigate(); runCurrent()
        assertEquals(SavePhase.ERROR, model.state.value.savePhase)
        assertNotNull(model.state.value.navigation)
        assertEquals("보존할 입력", model.state.value.editor!!.body)
        assertEquals("기존 본문", store.value.notes.getValue("note").value.body)
        store.failWrites = false
        model.saveAndNavigate(); runCurrent()
        assertNull(model.state.value.editor)
        assertNull(model.state.value.navigation)
        model.navigate("note")
        assertEquals("보존할 입력", model.state.value.editor!!.body)
    }

    private fun TestScope.model(store: Store, copy: suspend (String) -> Unit = {}) = AppModel(
        AppDependencies(
            openStore = { store },
            remote = object : RemoteSync {
                override suspend fun exchange(connection: WorkspaceConnection, request: SyncRequest): SyncResponse = error("No connection should send requests")
            },
            vault = object : ConnectionVault {
                override fun load(): WorkspaceConnection? = null
                override fun save(connection: WorkspaceConnection) {}
            },
            copyText = copy,
            defaultServer = "http://localhost:8080",
            backgroundDispatcher = StandardTestDispatcher(testScheduler),
        ),
        backgroundScope,
    )

    private class Store(var value: ClientSnapshot) : ClientStore {
        var gate: CompletableDeferred<Unit>? = null
        var failWrites = false
        override suspend fun read() = value
        override suspend fun update(transform: (ClientSnapshot) -> ClientSnapshot): ClientSnapshot {
            val changed = transform(value).copy(generation = value.generation + 1)
            gate?.await()
            if (failWrites) error("injected durable write failure")
            value = changed
            return value
        }
    }
}
