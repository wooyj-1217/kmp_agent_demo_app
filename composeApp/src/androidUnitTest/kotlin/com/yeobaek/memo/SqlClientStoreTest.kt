package com.yeobaek.memo

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.yeobaek.memo.data.*
import com.yeobaek.memo.db.MemoDatabase
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Real SQLite tests; these do not certify Android/iOS drivers or the web worker. */
class SqlClientStoreTest {
    private val noteId = "00000000-0000-4000-8000-000000000001"
    private val opId = "00000000-0000-4000-8000-000000000002"
    private val time = "2026-11-18T00:00:00Z"

    @Test fun reopenPreservesUnicodeAndTheUncertainOutboxPayload() = runTest {
        val directory = Files.createTempDirectory("yeobaek-sqlite-").toFile()
        val path = directory.resolve("memo.db")
        val first = JdbcSqliteDriver("jdbc:sqlite:${path.absolutePath}")
        try {
            MemoDatabase.Schema.create(first).await()
            first.execute(null, "PRAGMA foreign_keys=ON", 0).await()
            val store = store(first)
            store.update { ClientEdits.save(it, noteId, "회의 👋", "첫 줄\n둘째 줄", opId, time) }
            val prepared = store.update { ClientEdits.prepare(it).snapshot }
            first.close()
            val reopened = JdbcSqliteDriver("jdbc:sqlite:${path.absolutePath}")
            try {
                val loaded = store(reopened).read()
                assertEquals(prepared, loaded)
                assertEquals("첫 줄\n둘째 줄", loaded.notes.getValue(noteId).value.body)
                assertTrue(loaded.pending.single().attempted)
            } finally { reopened.close() }
        } finally { first.close(); directory.deleteRecursively() }
    }

    @Test fun sqliteFailureRollsBackNoteOutboxAndCursorTogether() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            MemoDatabase.Schema.create(driver).await()
            driver.execute(null, "PRAGMA foreign_keys=ON", 0).await()
            driver.execute(null, "CREATE TRIGGER fail_pending BEFORE INSERT ON pending_mutation BEGIN SELECT RAISE(ABORT, 'injected test failure'); END", 0).await()
            val store = store(driver)
            val failure = assertFailsWith<Exception> { store.update { ClientEdits.save(it, noteId, "보존할 입력", "본문", opId, time) } }
            assertTrue(failure.message.orEmpty().contains("injected test failure"))
            val afterFailure = store.read()
            assertTrue(afterFailure.notes.isEmpty())
            assertTrue(afterFailure.pending.isEmpty())
            assertEquals(0L, afterFailure.cursor)
            assertEquals(0L, afterFailure.generation)
            driver.execute(null, "DROP TRIGGER fail_pending", 0).await()
            val retried = store.update { ClientEdits.save(it, noteId, "보존할 입력", "본문", opId, time) }
            assertEquals(opId, retried.pending.single().mutation.opId)
            assertEquals("보존할 입력", retried.notes.getValue(noteId).value.title)
        } finally { driver.close() }
    }

    @Test fun versionOneUpgradePreservesDirtyContentAndOperationIdentity() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            val fixture = javaClass.getResourceAsStream("/memo-v1.sql")!!.bufferedReader().use { it.readText() }
            fixture.split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { driver.execute(null, it, 0).await() }
            MemoDatabase.Schema.migrate(driver, 1, MemoDatabase.Schema.version).await()
            val loaded = store(driver).read()
            assertEquals("dirty 본문 👋", loaded.notes.getValue(noteId).value.body)
            assertEquals(7L, loaded.notes.getValue(noteId).localVersion)
            assertEquals(opId, loaded.pending.single().mutation.opId)
            assertTrue(loaded.pending.single().attempted)
            assertEquals(4L, loaded.cursor)
            assertEquals(0L, loaded.generation)
        } finally { driver.close() }
    }

    private fun store(driver: SqlDriver) = SqlClientStore(NativeDatabaseAccess(MemoDatabase(driver)))

    private suspend fun seedV1(driver: SqlDriver) {
        javaClass.getResourceAsStream("/memo-v1.sql")!!.bufferedReader().use { it.readText() }
            .split(';').map { it.trim() }.filter { it.isNotEmpty() }
            .forEach { driver.execute(null, it, 0).await() }
    }

    private suspend fun rows(driver: SqlDriver, sql: String, columns: Int): List<List<String?>> =
        driver.executeQuery(null, sql, { cursor -> app.cash.sqldelight.db.QueryResult.Value(
            buildList { while (cursor.next().value) add(List(columns) { cursor.getString(it) }) }
        ) }, 0).await()

    private suspend fun legacyState(driver: SqlDriver) = listOf(
        rows(driver, "SELECT type,name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY type,name", 3),
        rows(driver, "SELECT * FROM local_note ORDER BY id", 10),
        rows(driver, "SELECT * FROM pending_mutation ORDER BY sequence_number", 9),
        rows(driver, "SELECT * FROM sync_meta", 3),
        rows(driver, "SELECT user_version FROM pragma_user_version", 1),
    )

    private suspend fun migrateV1(driver: SqlDriver, fail: Boolean = false) {
        // Pin the JDBC connection through the driver's transaction API. Raw BEGIN
        // outside a SQLDelight transaction can use another auto-commit connection.
        MemoDatabase(driver).transaction {
            MemoDatabase.Schema.migrate(driver, 1, MemoDatabase.Schema.version).await()
            driver.execute(null, "PRAGMA user_version=${MemoDatabase.Schema.version}", 0).await()
            if (fail) error("injected migration failure")
        }
    }

    private fun assertDirty(value: ClientSnapshot) {
        val local = value.notes.getValue(noteId)
        val pending = value.pending.single()
        assertEquals("dirty 본문 👋", local.value.body)
        assertEquals(7L, local.localVersion)
        assertEquals("원문", local.remote?.body)
        assertEquals(4L, local.remote?.revision)
        assertEquals(opId, pending.mutation.opId)
        assertEquals(4L, pending.mutation.baseRevision)
        assertEquals(7L, pending.localVersion)
        assertEquals(1L, pending.sequence)
        assertTrue(pending.attempted)
        assertEquals(4L, value.cursor)
        assertEquals(2L, value.nextSequence)
        assertEquals(0L, value.generation)
    }

    @Test fun fileUpgradePreservesDirtyStateAfterReopen() = runTest {
        val directory = Files.createTempDirectory("memo-upgrade-").toFile()
        val url = "jdbc:sqlite:${directory.resolve("memo.db").absolutePath}"
        try {
            JdbcSqliteDriver(url).let { driver -> try { seedV1(driver); migrateV1(driver) } finally { driver.close() } }
            JdbcSqliteDriver(url).let { driver -> try {
                assertDirty(store(driver).read())
                assertEquals(listOf(listOf(MemoDatabase.Schema.version.toString())), rows(driver, "SELECT user_version FROM pragma_user_version", 1))
            } finally { driver.close() } }
        } finally { directory.deleteRecursively() }
    }

    @Test fun failedFileUpgradeKeepsV1AndCanRetry() = runTest {
        val directory = Files.createTempDirectory("memo-upgrade-failure-").toFile()
        val url = "jdbc:sqlite:${directory.resolve("memo.db").absolutePath}"
        try {
            val before = JdbcSqliteDriver(url).let { driver -> try {
                seedV1(driver)
                val original = legacyState(driver)
                assertFailsWith<IllegalStateException> { migrateV1(driver, fail = true) }
                original
            } finally { driver.close() } }
            JdbcSqliteDriver(url).let { driver -> try {
                assertEquals(before, legacyState(driver)); migrateV1(driver)
            } finally { driver.close() } }
            JdbcSqliteDriver(url).let { driver -> try { assertDirty(store(driver).read()) } finally { driver.close() } }
        } finally { directory.deleteRecursively() }
    }
}
