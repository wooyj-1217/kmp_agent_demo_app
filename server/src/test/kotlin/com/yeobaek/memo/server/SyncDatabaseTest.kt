package com.yeobaek.memo.server

import com.yeobaek.memo.model.*
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.server.testing.testApplication
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.test.*

class SyncDatabaseTest {
    private fun id() = UUID.randomUUID().toString()

    @Test fun sharedWireContractPreservesKoreanEmojiAndLongRevision() {
        val request = SyncRequest(9_007_199_254_740_993L, listOf(Mutation(id(), id(), 5, Action.UPSERT, "회의 👋", "첫 줄\n둘째 줄")))
        assertEquals(request, Json.decodeFromString<SyncRequest>(Json.encodeToString(request)))
        assertTrue(Json.encodeToString(request).contains("9007199254740993"))
        assertTrue(requiresConflictCopy(4, Note(id(), "서버", "본문", 5, false, "2026-11-18T00:00:00Z")))
    }

    @Test fun identicalRetryIsIdempotentAndChangedPayloadIsRejected() = withDatabase { db ->
        val mutation = Mutation(id(), id(), 0, Action.UPSERT, "원문 👋", "줄바꿈\n한글")
        val first = db.sync(SyncRequest(0, listOf(mutation)))
        val retry = db.sync(SyncRequest(0, listOf(mutation)))
        assertEquals(1L, first.cursor)
        assertEquals(first.cursor, retry.cursor)
        assertEquals(ResultKind.DUPLICATE, retry.results.single().kind)
        assertEquals(first.results.single().noteId, retry.results.single().noteId)
        assertFailsWith<OperationConflict> { db.sync(SyncRequest(0, listOf(mutation.copy(body = "다른 요청")))) }
        assertEquals("줄바꿈\n한글", db.sync(SyncRequest(0)).changes.single().body)
    }

    @Test fun deleteEditConflictAndLateEditKeepBothContents() = withDatabase { db ->
        val noteId = id()
        db.sync(SyncRequest(0, listOf(Mutation(id(), noteId, 0, Action.UPSERT, "처음", "본문"))))
        db.sync(SyncRequest(1, listOf(Mutation(id(), noteId, 1, Action.UPSERT, "다른 기기 최신", "최신 본문"))))
        val deletion = Mutation(id(), noteId, 1, Action.DELETE)
        val result = db.sync(SyncRequest(1, listOf(deletion)))
        assertTrue(result.changes.single { it.id == noteId }.deleted)
        assertEquals("최신 본문", result.changes.single { it.conflictOf == noteId }.body)
        assertEquals(ResultKind.CONFLICT_COPY, result.results.single().kind)
        val retry = db.sync(SyncRequest(1, listOf(deletion)))
        assertEquals(result.cursor, retry.cursor)
        assertEquals(result.changes.map { it.id }.toSet(), retry.changes.map { it.id }.toSet())
        val late = db.sync(SyncRequest(result.cursor, listOf(Mutation(id(), noteId, 1, Action.UPSERT, "늦은 수정", "삭제와 겹친 입력"))))
        assertEquals("삭제와 겹친 입력", late.changes.single().body)
        assertEquals(noteId, late.changes.single().conflictOf)
        assertTrue(db.sync(SyncRequest(0)).changes.single { it.id == noteId }.deleted)
    }

    @Test fun concurrentCreatesHaveCommitOrderedCursorsAndOneConflictCopy() = withDatabase { db ->
        val noteId = id()
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val futures = (1..2).map { number ->
                executor.submit<SyncResponse> {
                    start.await()
                    db.sync(SyncRequest(0, listOf(Mutation(id(), noteId, 0, Action.UPSERT, "기기 $number", "본문 $number"))))
                }
            }
            start.countDown()
            val results = futures.map { it.get(15, TimeUnit.SECONDS) }
            assertEquals(setOf(1L, 2L), results.map { it.cursor }.toSet())
            val firstCursor = results.minOf { it.cursor }
            val later = db.sync(SyncRequest(firstCursor))
            assertEquals(2L, later.cursor)
            assertEquals(1, later.changes.size)
            val all = db.sync(SyncRequest(0))
            assertEquals(setOf("본문 1", "본문 2"), all.changes.map { it.body }.toSet())
            assertEquals(1, all.changes.count { it.conflictOf == noteId })
        } finally { executor.shutdownNow() }
    }

    @Test fun authenticationAndBodyLimitsProtectTheRealDatabase() = withDatabase { db ->
        testApplication {
            application { memoModule(db, "isolated-test-token", listOf("http://localhost:8081")) }
            val mutation = Mutation(id(), id(), 0, Action.UPSERT, "메모", "한글 👋")
            val text = Json.encodeToString(SyncRequest(0, listOf(mutation)))
            val unauthorized = client.post("/v1/sync") {
                contentType(ContentType.Application.Json)
                bearerAuth("wrong-token")
                setBody(text)
            }
            assertEquals(HttpStatusCode.Unauthorized, unauthorized.status)
            assertTrue(db.sync(SyncRequest(0)).changes.isEmpty())
            val oversized = client.post("/v1/sync") {
                contentType(ContentType.Application.Json)
                bearerAuth("isolated-test-token")
                setBody("x".repeat(NoteLimits.REQUEST_BYTES + 1))
            }
            assertEquals(HttpStatusCode.PayloadTooLarge, oversized.status)
            val accepted = client.post("/v1/sync") {
                contentType(ContentType.Application.Json)
                bearerAuth("isolated-test-token")
                setBody(text)
            }
            assertEquals(HttpStatusCode.OK, accepted.status)
            assertEquals("한글 👋", Json.decodeFromString<SyncResponse>(accepted.bodyAsText()).changes.single().body)
        }
    }

    /** A supplied PostgreSQL is required; no in-memory substitute counts as integration. */
    private fun withDatabase(block: (SyncDatabase) -> Unit) {
        val base = System.getenv("MEMO_TEST_DATABASE_URL")
        assumeTrue(!base.isNullOrBlank(), "NOT_RUN: supply an isolated PostgreSQL test database")
        require(base!!.startsWith("jdbc:postgresql:"))
        val user = requireNotNull(System.getenv("MEMO_TEST_DATABASE_USER"))
        val password = requireNotNull(System.getenv("MEMO_TEST_DATABASE_PASSWORD"))
        val schema = "memo_test_" + UUID.randomUUID().toString().replace("-", "")
        DriverManager.getConnection(base, user, password).use { connection ->
            connection.createStatement().use { it.execute("CREATE SCHEMA $schema") }
        }
        try {
            val scoped = base + (if ('?' in base) "&" else "?") + "currentSchema=$schema"
            block(SyncDatabase(scoped, user, password))
        } finally {
            // The schema name is generated and owned by this test, never user data.
            DriverManager.getConnection(base, user, password).use { connection ->
                connection.createStatement().use { it.execute("DROP SCHEMA $schema CASCADE") }
            }
        }
    }
}
