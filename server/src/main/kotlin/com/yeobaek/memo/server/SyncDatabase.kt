package com.yeobaek.memo.server

import com.yeobaek.memo.model.*
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction

private object Workspace : Table("workspace_state") {
    val id = integer("id")
    val revision = long("revision")
    override val primaryKey = PrimaryKey(id)
}
private object Notes : Table("memo_note") {
    val id = uuid("id")
    val title = text("title")
    val body = text("body")
    val revision = long("revision")
    val deleted = bool("deleted")
    val updatedAt = text("updated_at")
    val conflictOf = uuid("conflict_of").nullable()
    override val primaryKey = PrimaryKey(id)
}
private object Receipts : Table("mutation_receipt") {
    val id = uuid("op_id")
    val hash = text("payload_hash")
    val result = text("result_json")
    override val primaryKey = PrimaryKey(id)
}

class InvalidSync : Exception()
class OperationConflict : Exception()

class SyncDatabase(url: String, user: String, password: String) {
    private val json = Json { encodeDefaults = true }
    private val database: Database
    init {
        Flyway.configure().dataSource(url, user, password).locations("classpath:db/migration").load().migrate()
        database = Database.connect(url, driver = "org.postgresql.Driver", user = user, password = password)
    }

    fun healthy(): Boolean = try {
        transaction(database) { maxAttempts = 1; Workspace.selectAll().where { Workspace.id eq 1 }.count() == 1L }
    } catch (_: Exception) { false }

    fun sync(request: SyncRequest): SyncResponse {
        validate(request)
        return transaction(database) {
            maxAttempts = 1
            // This single row serializes revision assignment and commit ordering.
            var cursor = Workspace.selectAll().where { Workspace.id eq 1 }.forUpdate().single()[Workspace.revision]
            if (request.sinceCursor > cursor) throw InvalidSync()
            fun nextRevision(): Long { cursor = Math.addExact(cursor, 1L); return cursor }
            fun find(id: UUID): Note? = Notes.selectAll().where { Notes.id eq id }.singleOrNull()?.let(::toNote)
            fun put(note: Note) {
                val id = UUID.fromString(note.id)
                val exists = Notes.selectAll().where { Notes.id eq id }.any()
                val fill: Notes.(org.jetbrains.exposed.sql.statements.UpdateBuilder<*>) -> Unit = { statement ->
                    statement[title] = note.title
                    statement[body] = note.body
                    statement[revision] = note.revision
                    statement[deleted] = note.deleted
                    statement[updatedAt] = note.updatedAt
                    statement[conflictOf] = note.conflictOf?.let(UUID::fromString)
                }
                if (exists) Notes.update({ Notes.id eq id }) { fill(Notes, it) }
                else Notes.insert { it[Notes.id] = id; fill(Notes, it) }
            }
            fun copyId(opId: String): UUID = UUID.nameUUIDFromBytes("yeobaek-conflict:$opId".toByteArray(Charsets.UTF_8)).also {
                if (find(it) != null) throw OperationConflict()
            }
            val results = request.mutations.map { raw ->
                val mutation = raw.copy(opId = UUID.fromString(raw.opId).toString(), noteId = UUID.fromString(raw.noteId).toString())
                val operation = UUID.fromString(mutation.opId)
                val hash = MessageDigest.getInstance("SHA-256").digest(json.encodeToString(mutation).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                val previous = Receipts.selectAll().where { Receipts.id eq operation }.singleOrNull()
                if (previous != null) {
                    if (previous[Receipts.hash] != hash) throw OperationConflict()
                    json.decodeFromString<MutationResult>(previous[Receipts.result]).copy(opId = raw.opId, kind = ResultKind.DUPLICATE)
                } else {
                    val id = UUID.fromString(mutation.noteId)
                    val old = find(id)
                    val now = Instant.now().toString()
                    val result = when (mutation.action) {
                        Action.UPSERT -> {
                            if (requiresConflictCopy(mutation.baseRevision, old)) {
                                val copy = Note(copyId(mutation.opId).toString(), mutation.title, mutation.body, nextRevision(), false, now, mutation.noteId)
                                put(copy)
                                MutationResult(raw.opId, copy.id, copy.revision, ResultKind.CONFLICT_COPY)
                            } else {
                                val note = Note(mutation.noteId, mutation.title, mutation.body, nextRevision(), false, now, old?.conflictOf)
                                put(note)
                                MutationResult(raw.opId, note.id, note.revision, ResultKind.APPLIED)
                            }
                        }
                        Action.DELETE -> {
                            var kind = ResultKind.APPLIED
                            if (old != null && !old.deleted && old.revision != mutation.baseRevision) {
                                put(old.copy(id = copyId(mutation.opId).toString(), revision = nextRevision(), updatedAt = now, conflictOf = old.id))
                                kind = ResultKind.CONFLICT_COPY
                            }
                            val tombstone = if (old?.deleted == true) old else (old ?: Note(mutation.noteId, "", "", 0, false, now)).copy(revision = nextRevision(), deleted = true, updatedAt = now)
                            if (old?.deleted != true) put(tombstone)
                            MutationResult(raw.opId, tombstone.id, tombstone.revision, kind)
                        }
                    }
                    Receipts.insert { it[Receipts.id] = operation; it[Receipts.hash] = hash; it[Receipts.result] = json.encodeToString(result) }
                    result
                }
            }
            Workspace.update({ Workspace.id eq 1 }) { it[Workspace.revision] = cursor }
            val changes = Notes.selectAll().where { Notes.revision greater request.sinceCursor }.orderBy(Notes.revision).map(::toNote)
            SyncResponse(cursor, changes, results)
        }
    }

    private fun toNote(row: ResultRow) = Note(row[Notes.id].toString(), row[Notes.title], row[Notes.body], row[Notes.revision], row[Notes.deleted], row[Notes.updatedAt], row[Notes.conflictOf]?.toString())

    private fun validate(request: SyncRequest) {
        if (request.sinceCursor < 0 || request.mutations.size > NoteLimits.MUTATIONS) throw InvalidSync()
        val operations = mutableSetOf<UUID>()
        for (m in request.mutations) {
            val op = try { UUID.fromString(m.opId) } catch (_: IllegalArgumentException) { throw InvalidSync() }
            val id = try { UUID.fromString(m.noteId) } catch (_: IllegalArgumentException) { throw InvalidSync() }
            if (!op.toString().equals(m.opId, true) || !id.toString().equals(m.noteId, true) || !operations.add(op) || m.baseRevision < 0 || m.title.length > NoteLimits.TITLE || m.body.length > NoteLimits.BODY) throw InvalidSync()
            if (m.action == Action.UPSERT && m.baseRevision == 0L && isEmptyDraft(m.title, m.body)) throw InvalidSync()
        }
    }
}
