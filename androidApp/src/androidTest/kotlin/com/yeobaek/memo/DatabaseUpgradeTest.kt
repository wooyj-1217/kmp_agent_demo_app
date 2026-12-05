package com.yeobaek.memo

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Only run before CRUD on the fresh disposable QA emulator. */
class DatabaseUpgradeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun actualDriverPreservesDirtyDatabaseAcrossFailedAndSuccessfulUpgrade() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val path = context.getDatabasePath("yeobaek.db")
        assertFalse("Requires a fresh owned app database", path.exists())
        path.parentFile!!.mkdirs()
        val fixture = instrumentation.context.assets.open("memo-v1.sql").bufferedReader().use { it.readText() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            fixture.split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { db.execSQL(it) }
            // Force the real default driver's ALTER migration to fail without losing legacy rows.
            db.execSQL("ALTER TABLE sync_meta ADD COLUMN generation INTEGER NOT NULL DEFAULT 17")
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(20_000) { compose.onAllNodesWithText("기기의 메모를 읽지 못했습니다. 저장소를 지우지 말고 다시 시도해 주세요.").fetchSemanticsNodes().isNotEmpty() }
        }
        SQLiteDatabase.openDatabase(path.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            assertEquals(1, db.version)
            db.rawQuery("SELECT body,local_version,dirty FROM local_note", null).use {
                assertTrue(it.moveToFirst()); assertEquals("dirty 본문 👋", it.getString(0)); assertEquals(7, it.getInt(1)); assertEquals(1, it.getInt(2))
            }
            db.rawQuery("SELECT op_id,base_revision,attempted FROM pending_mutation", null).use {
                assertTrue(it.moveToFirst()); assertEquals("00000000-0000-4000-8000-000000000002", it.getString(0)); assertEquals(4, it.getInt(1)); assertEquals(1, it.getInt(2))
            }
            // Repair only the deliberately malformed fixture, then exercise the normal driver retry.
            db.beginTransaction()
            try {
                db.execSQL("CREATE TABLE qa_sync_meta(singleton INTEGER NOT NULL PRIMARY KEY CHECK(singleton=1),cursor INTEGER NOT NULL,next_sequence INTEGER NOT NULL)")
                db.execSQL("INSERT INTO qa_sync_meta SELECT singleton,cursor,next_sequence FROM sync_meta")
                db.execSQL("DROP TABLE sync_meta")
                db.execSQL("ALTER TABLE qa_sync_meta RENAME TO sync_meta")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(20_000) { compose.onAllNodesWithText("로컬 초안").fetchSemanticsNodes().isNotEmpty() }
            SQLiteDatabase.openDatabase(path.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                assertEquals(2, db.version)
                db.rawQuery("SELECT cursor,next_sequence,generation FROM sync_meta", null).use {
                    assertTrue(it.moveToFirst()); assertEquals(4, it.getInt(0)); assertEquals(2, it.getInt(1)); assertEquals(0, it.getInt(2))
                }
                db.rawQuery("SELECT body,local_version,dirty FROM local_note", null).use {
                    assertTrue(it.moveToFirst()); assertEquals("dirty 본문 👋", it.getString(0)); assertEquals(7, it.getInt(1)); assertEquals(1, it.getInt(2))
                }
            }
        }
    }
}
