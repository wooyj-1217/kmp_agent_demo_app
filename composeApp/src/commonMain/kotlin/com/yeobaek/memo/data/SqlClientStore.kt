package com.yeobaek.memo.data

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import com.yeobaek.memo.db.MemoDatabase
import com.yeobaek.memo.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Serializes database use. Web implementations must hold a cross-tab Web Lock,
 * reload the latest IndexedDB SQLite image, and persist COMMIT before returning.
 */
interface DatabaseAccess {
    suspend fun <T> use(write: Boolean, block: suspend (MemoDatabase) -> T): T
}

class SqlClientStore(private val access: DatabaseAccess) : ClientStore {
    override suspend fun read(): ClientSnapshot = access.use(false) { db ->
        db.transactionWithResult { load(db) }
    }

    override suspend fun update(transform: (ClientSnapshot) -> ClientSnapshot): ClientSnapshot = access.use(true) { db ->
        db.transactionWithResult {
            val before = load(db)
            val after = transform(before).copy(generation = before.generation + 1)
            val query = db.localQueries
            val oldPending = before.pending.associateBy { it.mutation.opId }
            val nextPending = after.pending.associateBy { it.mutation.opId }
            for (id in oldPending.keys - nextPending.keys) query.removePending(id)
            for (id in before.notes.keys - after.notes.keys) query.removeNote(id)
            for ((id, note) in after.notes) {
                val dirty = after.pending.any { it.mutation.noteId == id }
                val wasDirty = before.pending.any { it.mutation.noteId == id }
                if (before.notes[id] != note || dirty != wasDirty) {
                    val n = note.value
                    query.putNote(n.id, n.title, n.body, n.revision, n.deleted, n.updatedAt, n.conflictOf, note.localVersion, dirty, note.remote?.let { Json.encodeToString(it) })
                }
            }
            for (item in after.pending) {
                if (oldPending[item.mutation.opId] != item) {
                    val m = item.mutation
                    query.putPending(m.opId, m.noteId, m.baseRevision, m.action.name, m.title, m.body, item.localVersion, item.sequence, item.attempted)
                }
            }
            query.updateMeta(after.cursor, after.nextSequence, after.generation)
            after
        }
    }

    private suspend fun load(db: MemoDatabase): ClientSnapshot {
        val q = db.localQueries
        val meta = q.selectMeta().awaitAsOne()
        val notes = q.listNotes().awaitAsList().associate { row ->
            row.id to LocalNote(
                Note(row.id, row.title, row.body, row.remote_revision, row.deleted, row.updated_at, row.conflict_of),
                row.local_version,
                row.server_snapshot?.let { Json.decodeFromString<Note>(it) },
            )
        }
        val pending = q.listPending().awaitAsList().map { row ->
            PendingMutation(Mutation(row.op_id, row.note_id, row.base_revision, Action.valueOf(row.action), row.title, row.body), row.local_version, row.sequence_number, row.attempted)
        }
        return ClientSnapshot(notes, pending, meta.cursor, meta.next_sequence, meta.generation)
    }
}
