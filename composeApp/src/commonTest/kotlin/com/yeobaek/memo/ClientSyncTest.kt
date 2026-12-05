package com.yeobaek.memo

import com.yeobaek.memo.data.*
import com.yeobaek.memo.model.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ClientSyncTest {
    private val time = "2026-11-18T12:00:00Z"
    private fun note(id: String = "note", title: String = "서버", revision: Long = 4, deleted: Boolean = false, conflict: String? = null) =
        Note(id, title, "본문 👋", revision, deleted, time, conflict)
    private fun initial(): ClientSnapshot {
        val value = note()
        return ClientSnapshot(notes = mapOf(value.id to LocalNote(value, 1, value)), cursor = 4)
    }

    @Test fun newEmptyDraftAndNeverSentDeletionLeaveNoOutbox() {
        val empty = ClientSnapshot()
        assertEquals(empty, ClientEdits.save(empty, "new", "  ", "\n", "op", time))
        val saved = ClientEdits.save(empty, "new", "제목", "본문", "op", time)
        val cleared = ClientEdits.save(saved, "new", "", "", "clear", time)
        assertTrue(cleared.notes.isEmpty())
        assertTrue(cleared.pending.isEmpty())
        val deleted = ClientEdits.delete(saved, "new", "delete", time)
        assertTrue(deleted.notes.isEmpty())
        assertTrue(deleted.pending.isEmpty())
    }

    @Test fun uncertainOperationIsImmutableWhileLaterTypingIsCoalesced() {
        val first = ClientEdits.save(initial(), "note", "첫 입력", "내용", "first", time)
        val prepared = ClientEdits.prepare(first)
        val later = ClientEdits.save(prepared.snapshot, "note", "두 번째", "내용", "second", time)
        val newest = ClientEdits.save(later, "note", "최신 입력", "내용", "third", time)
        assertEquals(prepared.request, ClientEdits.prepare(newest).request)
        assertEquals(listOf("first", "third"), newest.pending.map { it.mutation.opId })
        assertEquals("최신 입력", newest.notes.getValue("note").value.title)
    }

    @Test fun appliedReceiptRebasesLaterTypingWithoutClearingIt() {
        val first = ClientEdits.prepare(ClientEdits.save(initial(), "note", "전송 중", "본문", "first", time))
        val later = ClientEdits.save(first.snapshot, "note", "계속 편집", "최신", "later", time)
        val result = ClientEdits.merge(later, first.request, SyncResponse(5, listOf(note(title = "전송 중", revision = 5)), listOf(MutationResult("first", "note", 5, ResultKind.APPLIED))))
        assertEquals("계속 편집", result.snapshot.notes.getValue("note").value.title)
        assertEquals("최신", result.snapshot.notes.getValue("note").value.body)
        assertEquals(5L, result.snapshot.pending.single().mutation.baseRevision)
        assertFalse(result.snapshot.pending.single().attempted)
    }

    @Test fun conflictKeepsRemoteOriginalAndMovesLaterTypingToCopy() {
        val first = ClientEdits.prepare(ClientEdits.save(initial(), "note", "내 입력", "본문", "first", time))
        val later = ClientEdits.save(first.snapshot, "note", "내 최신 입력", "최신", "later", time)
        val other = note(title = "다른 기기의 입력", revision = 5)
        val copy = note("copy", "내 입력", 6, conflict = "note")
        val merged = ClientEdits.merge(later, first.request, SyncResponse(6, listOf(other, copy), listOf(MutationResult("first", "copy", 6, ResultKind.CONFLICT_COPY))))
        assertEquals("다른 기기의 입력", merged.snapshot.notes.getValue("note").value.title)
        assertEquals("내 최신 입력", merged.snapshot.notes.getValue("copy").value.title)
        assertEquals("copy", merged.snapshot.pending.single().mutation.noteId)
        assertEquals(6L, merged.snapshot.pending.single().mutation.baseRevision)
        assertEquals(mapOf("note" to "copy"), merged.editorRemaps)
    }

    @Test fun pullDoesNotSilentlyAdvanceTheBaseOfAnUnsentEdit() {
        val local = ClientEdits.save(initial(), "note", "오프라인", "입력", "later", time)
        val pulled = ClientEdits.merge(local, SyncRequest(4), SyncResponse(5, listOf(note(title = "다른 입력", revision = 5)), emptyList()))
        assertEquals(4L, pulled.snapshot.pending.single().mutation.baseRevision)
        assertEquals("오프라인", pulled.snapshot.notes.getValue("note").value.title)
        assertEquals("다른 입력", pulled.snapshot.notes.getValue("note").remote?.title)
    }

    @Test fun retryReceiptCanStillPointToTheSameConflictCopy() {
        val first = ClientEdits.prepare(ClientEdits.save(initial(), "note", "내 입력", "본문", "first", time))
        val copy = note("copy", "내 입력", 6, conflict = "note")
        val response = SyncResponse(6, listOf(note(title = "다른 입력", revision = 5), copy), listOf(MutationResult("first", "copy", 6, ResultKind.DUPLICATE)))
        val merged = ClientEdits.merge(first.snapshot, first.request, response)
        assertTrue(merged.snapshot.pending.isEmpty())
        assertEquals("내 입력", merged.snapshot.notes.getValue("copy").value.title)
    }

    @Test fun failedDurableSaveIsNeverVisibleToSync() = runTest {
        val store = TestStore(initial())
        store.fail = true
        assertFailsWith<StorageFailure> { store.update { ClientEdits.save(it, "note", "실패한 입력", "본문", "op", time) } }
        assertEquals("서버", store.read().notes.getValue("note").value.title)
        assertTrue(store.read().pending.isEmpty())
    }

    @Test fun realCoordinatorAllowsSaveWhileNetworkIsWaiting() = runTest {
        val store = TestStore(ClientEdits.save(initial(), "note", "첫 입력", "본문", "first", time))
        val started = CompletableDeferred<Unit>()
        val response = CompletableDeferred<SyncResponse>()
        val coordinator = SyncCoordinator(store, object : RemoteSync {
            override suspend fun exchange(connection: WorkspaceConnection, request: SyncRequest): SyncResponse {
                started.complete(Unit)
                return response.await()
            }
        })
        val running = async { coordinator.sync(WorkspaceConnection("http://localhost:8080", "test-token")) }
        started.await()
        store.update { ClientEdits.save(it, "note", "네트워크 대기 중 새 입력", "최신", "later", time) }
        response.complete(SyncResponse(5, listOf(note(title = "첫 입력", revision = 5)), listOf(MutationResult("first", "note", 5, ResultKind.APPLIED))))
        val merged = running.await()
        assertEquals("네트워크 대기 중 새 입력", merged.snapshot.notes.getValue("note").value.title)
        assertEquals("later", merged.snapshot.pending.single().mutation.opId)
    }

    @Test fun deletingDuringAnUpsertKeepsTheQueuedDeleteOnTheConflictCopy() {
        val sent = ClientEdits.prepare(ClientEdits.save(initial(), "note", "내 입력", "본문", "first", time))
        val removed = ClientEdits.delete(sent.snapshot, "note", "delete", time)
        val response = SyncResponse(6, listOf(note(title = "다른 입력", revision = 5), note("copy", "내 입력", 6, conflict = "note")), listOf(MutationResult("first", "copy", 6, ResultKind.CONFLICT_COPY)))
        val merged = ClientEdits.merge(removed, sent.request, response)
        assertFalse(merged.snapshot.notes.getValue("note").value.deleted)
        assertTrue(merged.snapshot.notes.getValue("copy").value.deleted)
        assertEquals("copy", merged.snapshot.pending.single().mutation.noteId)
        assertEquals(Action.DELETE, merged.snapshot.pending.single().mutation.action)
    }

    @Test fun editingDuringADeleteRetainsTheNewTextAboveTheAcknowledgedTombstone() {
        val sent = ClientEdits.prepare(ClientEdits.delete(initial(), "note", "delete", time))
        val edited = ClientEdits.save(sent.snapshot, "note", "삭제 중 새 입력", "보존할 본문", "later", time)
        val merged = ClientEdits.merge(edited, sent.request, SyncResponse(5, listOf(note(revision = 5, deleted = true)), listOf(MutationResult("delete", "note", 5, ResultKind.APPLIED))))
        assertFalse(merged.snapshot.notes.getValue("note").value.deleted)
        assertEquals("보존할 본문", merged.snapshot.notes.getValue("note").value.body)
        assertTrue(merged.snapshot.notes.getValue("note").remote!!.deleted)
        assertEquals(5L, merged.snapshot.pending.single().mutation.baseRevision)
    }

    @Test fun anAckWhoseDurableCommitFailsRetriesTheSameOperationPayload() = runTest {
        val store = TestStore(ClientEdits.save(initial(), "note", "첫 입력", "본문", "first", time))
        val requests = mutableListOf<SyncRequest>()
        val coordinator = SyncCoordinator(store, object : RemoteSync {
            override suspend fun exchange(connection: WorkspaceConnection, request: SyncRequest): SyncResponse {
                requests += request
                store.fail = requests.size == 1
                return SyncResponse(5, listOf(note(title = "첫 입력", revision = 5)), listOf(MutationResult("first", "note", 5, if (requests.size == 1) ResultKind.APPLIED else ResultKind.DUPLICATE)))
            }
        })
        val connection = WorkspaceConnection("http://localhost:8080", "test-token")
        assertFailsWith<StorageFailure> { coordinator.sync(connection) }
        assertTrue(store.read().pending.single().attempted)
        assertEquals(4L, store.read().cursor)
        store.fail = false
        coordinator.sync(connection)
        assertEquals(requests[0], requests[1])
        assertTrue(store.read().pending.isEmpty())
    }

    @Test fun cancellingAnInFlightRequestKeepsTheSamePayloadForRetry() = runTest {
        val store = TestStore(ClientEdits.save(initial(), "note", "취소 전 입력", "본문", "first", time))
        val started = CompletableDeferred<Unit>()
        val neverFinishes = CompletableDeferred<Unit>()
        val requests = mutableListOf<SyncRequest>()
        val coordinator = SyncCoordinator(store, object : RemoteSync {
            override suspend fun exchange(connection: WorkspaceConnection, request: SyncRequest): SyncResponse {
                requests += request
                if (requests.size == 1) { started.complete(Unit); neverFinishes.await() }
                return SyncResponse(5, listOf(note(title = "취소 전 입력", revision = 5)), listOf(MutationResult("first", "note", 5, ResultKind.DUPLICATE)))
            }
        })
        val connection = WorkspaceConnection("http://localhost:8080", "test-token")
        val inFlight = async { coordinator.sync(connection) }
        started.await()
        inFlight.cancelAndJoin()
        assertTrue(store.read().pending.single().attempted)
        coordinator.sync(connection)
        assertEquals(requests.first(), requests.last())
        assertTrue(store.read().pending.isEmpty())
    }

    private class StorageFailure : Exception()
    private class TestStore(private var value: ClientSnapshot) : ClientStore {
        var fail = false
        override suspend fun read() = value
        override suspend fun update(transform: (ClientSnapshot) -> ClientSnapshot): ClientSnapshot {
            val changed = transform(value).copy(generation = value.generation + 1)
            if (fail) throw StorageFailure()
            value = changed
            return value
        }
    }
}
