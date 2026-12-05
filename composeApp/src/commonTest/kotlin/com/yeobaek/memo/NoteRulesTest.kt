package com.yeobaek.memo

import com.yeobaek.memo.model.*
import kotlin.test.*

class NoteRulesTest {
    private fun note(id: String, title: String = "메모", deleted: Boolean = false) =
        Note(id, title, "본문 한글 👋", 4, deleted, "2026-11-18T00:00:00.000Z")

    @Test fun searchesBeyondTheFirstPageAndPreservesUnicode() {
        val notes = (1..120).map { note(it.toString(), if (it == 120) "끝 HELLO" else "메모 $it") }
        assertEquals(listOf("120"), searchNotes(notes, " hello ").map { it.id })
        assertEquals(120, searchNotes(notes, "한글 👋").size)
        assertEquals(0, searchNotes(notes, "ㅎㄱ").size)
    }

    @Test fun approvedSearchExamplesIncludeTrimCaseBodyAndEmptyReset() {
        val value = note("example", "Memo").copy(body = "회의 준비")
        for (query in listOf("mem", " MEM ", "회의", "", "   "))
            assertEquals(listOf(value), searchNotes(listOf(value), query))
        assertTrue(searchNotes(listOf(value), "다음주").isEmpty())
    }

    @Test fun tombstonesAreHiddenAndEqualTimesHaveStableOrder() {
        assertEquals(listOf("a", "b"), searchNotes(listOf(note("b"), note("z", deleted = true), note("a")), "").map { it.id })
    }

    @Test fun emptyDraftsDoNotCreateNotes() {
        assertTrue(isEmptyDraft(" \n", "\t"))
        assertFalse(isEmptyDraft("", "👋"))
    }

    @Test fun revisionsAndTombstonesDetermineCopies() {
        assertFalse(requiresConflictCopy(4, note("a")))
        assertTrue(requiresConflictCopy(3, note("a")))
        assertTrue(requiresConflictCopy(4, note("a", deleted = true)))
        assertFalse(requiresConflictCopy(0, null))
        assertTrue(requiresConflictCopy(1, null))
    }

    @Test fun variableUtcFractionsKeepChronologicalOrder() {
        val zero = note("zero").copy(updatedAt = "2026-11-18T00:00:00Z")
        val milli = note("milli").copy(updatedAt = "2026-11-18T00:00:00.001Z")
        val tenth = note("tenth").copy(updatedAt = "2026-11-18T00:00:00.100Z")
        assertEquals(listOf("tenth", "milli", "zero"), searchNotes(listOf(zero, milli, tenth), "").map { it.id })
    }
}
