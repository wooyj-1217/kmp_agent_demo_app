package com.yeobaek.memo.model

/** Empty new drafts stay in the editor rather than becoming persisted notes. */
fun isEmptyDraft(title: String, body: String): Boolean =
    title.isBlank() && body.isBlank()

fun displayTitle(title: String): String = title.ifBlank { "제목 없음" }

/** Search the entire supplied collection before the UI takes a display page. */
fun searchNotes(notes: List<Note>, query: String): List<Note> {
    val needle = query.trim().lowercase()
    return notes.asSequence()
        .filterNot { it.deleted }
        .filter {
            needle.isEmpty() || it.title.lowercase().contains(needle) ||
                it.body.lowercase().contains(needle)
        }
        .sortedWith(compareByDescending<Note> { utcSortKey(it.updatedAt) }.thenBy { it.id })
        .toList()
}

/** A stale upsert must preserve a copy; device clocks never decide conflict. */
fun requiresConflictCopy(baseRevision: Long, current: Note?): Boolean =
    current?.deleted == true || baseRevision != (current?.revision ?: 0L)

// UTC ISO timestamps may omit a zero fraction. Normalize it before comparing.
private fun utcSortKey(value: String): String {
    val utc = value.removeSuffix("Z")
    return utc.substringBefore('.') + "." + utc.substringAfter('.', "").padEnd(9, '0')
}
