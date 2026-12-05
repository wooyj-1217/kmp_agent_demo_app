package com.yeobaek.memo.data

import com.yeobaek.memo.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The remote snapshot stays separate from the user's pending local content. */
data class LocalNote(val value: Note, val localVersion: Long, val remote: Note? = null)

data class PendingMutation(
    val mutation: Mutation,
    val localVersion: Long,
    val sequence: Long,
    val attempted: Boolean = false,
)

data class ClientSnapshot(
    val notes: Map<String, LocalNote> = emptyMap(),
    val pending: List<PendingMutation> = emptyList(),
    val cursor: Long = 0,
    val nextSequence: Long = 1,
    val generation: Long = 0,
)

data class PreparedSync(val snapshot: ClientSnapshot, val request: SyncRequest)
data class MergedSync(val snapshot: ClientSnapshot, val editorRemaps: Map<String, String>)

/** Pure transitions. A store must commit each returned snapshot atomically. */
object ClientEdits {
    fun save(s: ClientSnapshot, id: String, title: String, body: String, opId: String, now: String): ClientSnapshot {
        require(title.length <= NoteLimits.TITLE && body.length <= NoteLimits.BODY) { "내용이 저장 한도를 초과했습니다" }
        val old = s.notes[id]
        if (isEmptyDraft(title, body) && old?.remote == null && s.pending.none { it.mutation.noteId == id && it.attempted }) {
            return s.copy(notes = s.notes - id, pending = s.pending.filterNot { it.mutation.noteId == id })
        }
        if (old != null && !old.value.deleted && old.value.title == title && old.value.body == body) return s
        val value = Note(id, title, body, old?.value?.revision ?: 0, false, now, old?.value?.conflictOf)
        return enqueue(s, LocalNote(value, (old?.localVersion ?: 0) + 1, old?.remote), opId, Action.UPSERT)
    }

    fun delete(s: ClientSnapshot, id: String, opId: String, now: String): ClientSnapshot {
        val old = s.notes[id] ?: return s
        if (old.value.deleted) return s
        if (old.remote == null && s.pending.none { it.mutation.noteId == id && it.attempted }) {
            return s.copy(notes = s.notes - id, pending = s.pending.filterNot { it.mutation.noteId == id })
        }
        return enqueue(s, old.copy(value = old.value.copy(deleted = true, updatedAt = now), localVersion = old.localVersion + 1), opId, Action.DELETE)
    }

    private fun enqueue(s: ClientSnapshot, note: LocalNote, opId: String, action: Action): ClientSnapshot {
        require(s.pending.none { it.mutation.opId == opId }) { "Operation ID must be unique" }
        // Never alter a payload that may already have reached the server.
        val retained = s.pending.filterNot { it.mutation.noteId == note.value.id && !it.attempted }
        val mutation = Mutation(opId, note.value.id, note.value.revision, action, note.value.title, note.value.body)
        return s.copy(
            notes = s.notes + (note.value.id to note),
            pending = retained + PendingMutation(mutation, note.localVersion, s.nextSequence),
            nextSequence = s.nextSequence + 1,
        )
    }

    fun prepare(s: ClientSnapshot): PreparedSync {
        val firstPerNote = s.pending.sortedBy { it.sequence }.distinctBy { it.mutation.noteId }
        val batch = mutableListOf<PendingMutation>()
        for (item in firstPerNote.take(NoteLimits.MUTATIONS)) {
            val candidate = SyncRequest(s.cursor, (batch + item).map { it.mutation })
            if (Json.encodeToString(candidate).encodeToByteArray().size > NoteLimits.REQUEST_BYTES) break
            batch += item
        }
        check(firstPerNote.isEmpty() || batch.isNotEmpty()) { "Mutation exceeds the HTTP request limit" }
        val ids = batch.map { it.mutation.opId }.toSet()
        return PreparedSync(
            s.copy(pending = s.pending.map { if (it.mutation.opId in ids) it.copy(attempted = true) else it }),
            SyncRequest(s.cursor, batch.map { it.mutation }),
        )
    }

    fun merge(s: ClientSnapshot, sent: SyncRequest, response: SyncResponse): MergedSync {
        require(response.cursor >= sent.sinceCursor && response.cursor >= s.cursor) { "Invalid server cursor" }
        val sentIds = sent.mutations.map { it.opId }.toSet()
        require(response.results.size == sentIds.size && response.results.map { it.opId }.toSet() == sentIds) { "Incomplete operation receipts" }
        require(response.changes.map { it.id }.distinct().size == response.changes.size) { "Duplicate changed note" }
        require(response.changes.all { it.revision in 1..response.cursor }) { "Invalid remote revision" }
        val changes = response.changes.associateBy { it.id }
        val notes = s.notes.toMutableMap()
        var pending = s.pending.filterNot { it.mutation.opId in sentIds }
        val remaps = mutableMapOf<String, String>()

        for (remote in response.changes) {
            val old = notes[remote.id]
            require(old?.remote == null || remote.revision >= old.remote.revision) { "Remote revision moved backwards" }
            notes[remote.id] = if (old != null && pending.any { it.mutation.noteId == remote.id }) {
                old.copy(remote = remote)
            } else LocalNote(remote, old?.localVersion ?: 0, remote)
        }

        for (mutation in sent.mutations) {
            val receipt = response.results.single { it.opId == mutation.opId }
            require(receipt.revision in 1..response.cursor) { "Invalid receipt revision" }
            val original = s.notes[mutation.noteId] ?: error("Missing sent local note")
            if (mutation.action == Action.UPSERT && receipt.noteId != mutation.noteId) {
                // Continue later typing in the preserved copy, never over the other editor's original.
                val copy = changes[receipt.noteId] ?: notes[receipt.noteId]?.remote ?: error("Missing conflict copy")
                require(copy.conflictOf == mutation.noteId && copy.revision >= receipt.revision) { "Invalid conflict receipt" }
                val remoteOriginal = changes[mutation.noteId] ?: original.remote ?: error("Missing remote original")
                val later = pending.any { it.mutation.noteId == mutation.noteId }
                notes[mutation.noteId] = LocalNote(remoteOriginal, original.localVersion, remoteOriginal)
                if (later) {
                    require(pending.none { it.mutation.noteId == mutation.noteId && it.attempted })
                    pending = pending.map {
                        if (it.mutation.noteId == mutation.noteId) it.copy(mutation = it.mutation.copy(noteId = copy.id, baseRevision = receipt.revision)) else it
                    }
                    notes[copy.id] = LocalNote(original.value.copy(id = copy.id, revision = receipt.revision, conflictOf = mutation.noteId), original.localVersion, copy)
                } else notes[copy.id] = LocalNote(copy, original.localVersion, copy)
                remaps[mutation.noteId] = copy.id
            } else {
                require(receipt.noteId == mutation.noteId) { "Invalid operation target" }
                val current = notes[mutation.noteId] ?: error("Missing acknowledged note")
                require(current.remote != null && current.remote.revision >= receipt.revision) { "Missing acknowledged remote content" }
                if (pending.any { it.mutation.noteId == mutation.noteId }) {
                    require(pending.none { it.mutation.noteId == mutation.noteId && it.attempted })
                    pending = pending.map {
                        if (it.mutation.noteId == mutation.noteId) it.copy(mutation = it.mutation.copy(baseRevision = receipt.revision)) else it
                    }
                    notes[mutation.noteId] = current.copy(value = original.value.copy(revision = receipt.revision))
                } else notes[mutation.noteId] = current.copy(value = current.remote)
            }
        }
        return MergedSync(s.copy(notes = notes, pending = pending, cursor = response.cursor), remaps)
    }
}
