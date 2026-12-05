package com.yeobaek.memo.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Wire contract shared by the Ktor server and all clients. */
@Serializable
data class SyncRequest(
    val sinceCursor: Long,
    val mutations: List<Mutation> = emptyList(),
)

@Serializable
data class Mutation(
    val opId: String,
    val noteId: String,
    val baseRevision: Long,
    val action: Action,
    val title: String = "",
    val body: String = "",
)

@Serializable
enum class Action {
    @SerialName("upsert") UPSERT,
    @SerialName("delete") DELETE,
}

@Serializable
data class SyncResponse(
    val cursor: Long,
    val changes: List<Note>,
    val results: List<MutationResult>,
)

@Serializable
data class Note(
    val id: String,
    val title: String,
    val body: String,
    val revision: Long,
    val deleted: Boolean,
    /** UTC ISO-8601 timestamp assigned by the server. */
    val updatedAt: String,
    val conflictOf: String? = null,
)

@Serializable
data class MutationResult(
    val opId: String,
    val noteId: String,
    val revision: Long,
    val kind: ResultKind,
)

@Serializable
enum class ResultKind {
    @SerialName("applied") APPLIED,
    @SerialName("duplicate") DUPLICATE,
    @SerialName("conflict-copy") CONFLICT_COPY,
}

object NoteLimits {
    const val TITLE = 300
    const val BODY = 100_000
    const val MUTATIONS = 100
    const val REQUEST_BYTES = 2 * 1024 * 1024
}
