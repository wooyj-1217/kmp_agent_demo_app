package com.yeobaek.memo

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import android.os.Bundle
import java.io.File
import android.content.ClipboardManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher

/** Run these methods in separate instrumentation launches on a fresh, owned QA device. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class MemoSmokeTest {
    // Queue background effect resumptions with the test clock instead of allowing
    // unconfined execution to re-enter layout while Espresso is waiting for idle.
    @get:Rule val compose = createAndroidComposeRule<MainActivity>(
        effectContext = StandardTestDispatcher(),
    )

    private fun textAppears(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun editorAppears() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription("메모 제목").fetchSemanticsNodes().size == 1 &&
            compose.onAllNodesWithContentDescription("메모 본문").fetchSemanticsNodes().size == 1
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        Thread.sleep(400)
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "qa").apply { mkdirs() }
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(directory, "$name.png").outputStream().use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
        bitmap.recycle()
    }

    @Test fun createUnicodeMemo() {
        textAppears("새 메모")
        compose.onNodeWithText("새 메모").performClick()
        editorAppears()
        compose.onNodeWithContentDescription("메모 제목").performTextReplacement(TITLE)
        compose.onNodeWithContentDescription("메모 본문").performTextReplacement(BODY)
        textAppears("기기에 저장됨")
        capture("01-unicode-saved")
    }

    @Test fun reopenCancelAndDelete() {
        textAppears(TITLE)
        compose.onNodeWithText(TITLE).performClick()
        editorAppears()
        compose.onNodeWithContentDescription("메모 본문").assertTextContains(BODY)
        capture("02-restarted-content")
        compose.onNodeWithContentDescription("선택한 메모 삭제").performClick()
        textAppears("메모를 삭제할까요?")
        capture("03-delete-confirmation")
        compose.onNodeWithText("취소").performClick()
        compose.onNodeWithContentDescription("메모 본문").assertTextContains(BODY)
        compose.onNodeWithContentDescription("선택한 메모 삭제").performClick()
        compose.onNodeWithContentDescription("메모 삭제 확인").performClick()
        textAppears("생각을 적을 빈 공간입니다")
        capture("04-deleted-empty-list")
    }

    @Test fun connectAndCreateSyncedMemo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.filesDir, "memo-qa.json")
        val fixture = try { JSONObject(file.readText()) } finally { file.delete() }
        textAppears("새 메모")
        compose.onNodeWithText("작업공간 연결").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("서버 주소").fetchSemanticsNodes().size == 1 &&
                compose.onAllNodesWithContentDescription("작업공간 토큰").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithContentDescription("서버 주소").performTextReplacement(fixture.getString("server"))
        compose.onNodeWithContentDescription("작업공간 토큰").performTextReplacement(fixture.getString("token"))
        compose.onNodeWithText("연결").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("작업공간 토큰").fetchSemanticsNodes().isEmpty()
        }
        textAppears("새 메모")
        compose.onNodeWithText("새 메모").performClick()
        editorAppears()
        compose.onNodeWithContentDescription("메모 제목").performTextReplacement(SYNC_TITLE)
        compose.onNodeWithContentDescription("메모 본문").performTextReplacement(BODY)
        textAppears("기기에 저장됨")
        textAppears("작업공간과 동기화됨")
        capture("05-real-server-connected")
        val encrypted = context.getSharedPreferences("yeobaek.workspace.private", Context.MODE_PRIVATE).getString("record", null)
        assertNotNull(encrypted)
        assertFalse("Credential must not be plaintext", encrypted!!.contains(fixture.getString("token")))
    }

    @Test fun reopenAndUploadWithoutConnecting() {
        textAppears(SYNC_TITLE)
        compose.onNodeWithText(SYNC_TITLE).performClick()
        editorAppears()
        textAppears("다른 클라이언트에서 내려온 본문 👋")
        compose.onNodeWithContentDescription("메모 본문").assertTextContains("다른 클라이언트에서 내려온 본문 👋")
        compose.onNodeWithContentDescription("메모 본문").performTextReplacement(RESTARTED_BODY)
        textAppears("기기에 저장됨")
        textAppears("작업공간과 동기화됨")
        capture("06-keystore-reloaded-upload")
    }

    @Test fun sqliteFailureKeepsInputCopyAndLeaveCancelUntilRetry() {
        textAppears(SYNC_TITLE)
        compose.onNodeWithText(SYNC_TITLE).performClick()
        editorAppears()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val path = context.getDatabasePath("yeobaek.db")
        val db = SQLiteDatabase.openDatabase(path.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            // Sync retains deleted notes with their old title/body. Pin the active
            // fixture's ID so an earlier device's tombstone cannot satisfy this query.
            val activeId = db.rawQuery("SELECT id,body FROM local_note WHERE title=? AND deleted=0", arrayOf(SYNC_TITLE)).use {
                assertTrue("The active fixture note must exist", it.moveToFirst())
                val id = it.getString(0)
                assertEquals(RESTARTED_BODY, it.getString(1))
                assertFalse("The test fixture must have one active matching note", it.moveToNext())
                id
            }
            db.rawQuery("SELECT COUNT(*) FROM local_note WHERE title=? AND deleted=1", arrayOf(SYNC_TITLE)).use {
                assertTrue(it.moveToFirst())
                InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                    putString("stream", "QA_SAME_TITLE_TOMBSTONES=" + it.getInt(0) + "\n")
                })
            }
            for (action in listOf("INSERT", "UPDATE")) db.execSQL("CREATE TRIGGER qa_fail_${action.lowercase()} BEFORE $action ON local_note BEGIN SELECT RAISE(ABORT, 'qa injected write failure'); END")
            compose.onNodeWithContentDescription("메모 본문").performTextReplacement(RECOVERED_BODY)
            textAppears("저장하지 못함")
            compose.onNodeWithContentDescription("메모 본문").assertTextContains(RECOVERED_BODY)
            capture("07-sqlite-write-failed-input-retained")
            db.rawQuery("SELECT body,deleted FROM local_note WHERE id=?", arrayOf(activeId)).use {
                assertTrue(it.moveToFirst())
                assertEquals(RESTARTED_BODY, it.getString(0))
                assertEquals(0, it.getInt(1))
                assertFalse(it.moveToNext())
            }
            compose.onNodeWithText("텍스트 복사").performClick()
            textAppears("텍스트를 복사했습니다")
            compose.runOnIdle {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                assertEquals("$SYNC_TITLE\n\n$RECOVERED_BODY", clipboard.primaryClip!!.getItemAt(0).text.toString())
            }
            if (compose.onAllNodesWithText("목록으로").fetchSemanticsNodes().isNotEmpty())
                compose.onNodeWithText("목록으로").performClick()
            else compose.onNodeWithText("새 메모").performClick()
            textAppears("계속 편집")
            compose.onNodeWithText("계속 편집").performClick()
            compose.onNodeWithContentDescription("메모 본문").assertTextContains(RECOVERED_BODY)
            Thread.sleep(800)
            textAppears("저장하지 못함")
        } finally {
            db.execSQL("DROP TRIGGER IF EXISTS qa_fail_insert")
            db.execSQL("DROP TRIGGER IF EXISTS qa_fail_update")
            db.close()
        }
        compose.onNodeWithText("저장 재시도").performClick()
        textAppears("기기에 저장됨")
        textAppears("작업공간과 동기화됨")
        capture("08-retry-saved")
    }

    @Test fun recoveredInputSurvivesRestartAndDeleteSyncs() {
        textAppears(SYNC_TITLE)
        compose.onNodeWithText(SYNC_TITLE).performClick()
        editorAppears()
        compose.onNodeWithContentDescription("메모 본문").assertTextContains(RECOVERED_BODY)
        capture("09-recovered-after-process-restart")
        compose.onNodeWithContentDescription("선택한 메모 삭제").performClick()
        textAppears("메모를 삭제할까요?")
        compose.onNodeWithContentDescription("메모 삭제 확인").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText(SYNC_TITLE).fetchSemanticsNodes().isEmpty() }
        textAppears("작업공간과 동기화됨")
    }

    companion object {
        private const val SYNC_TITLE = "Android 실제 서버·Keystore 검증"
        private const val RESTARTED_BODY = "토큰 재입력 없이 재시작 후 업로드 👋"
        private const val RECOVERED_BODY = "DB 쓰기 실패 후 복사·이탈 취소·재시도 복구 👋"
        private const val TITLE = "재시작 후에도 남는 메모 — 한글 日本語 📝"
        private const val BODY = "첫째 줄 한글\n두 번째 줄 café 日本語 📝\n오프라인 저장 확인"
    }
}
