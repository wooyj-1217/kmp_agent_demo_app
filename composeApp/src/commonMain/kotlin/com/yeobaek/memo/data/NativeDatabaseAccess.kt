package com.yeobaek.memo.data

import com.yeobaek.memo.db.MemoDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** For synchronous Android/Native drivers, whose awaited queries do not suspend. */
class NativeDatabaseAccess(private val database: MemoDatabase) : DatabaseAccess {
    private val mutex = Mutex()
    override suspend fun <T> use(write: Boolean, block: suspend (MemoDatabase) -> T): T = mutex.withLock {
        withContext(Dispatchers.Default) { block(database) }
    }
}
