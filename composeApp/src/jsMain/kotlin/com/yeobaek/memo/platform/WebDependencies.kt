package com.yeobaek.memo.platform

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.worker.WebWorkerDriver
import com.yeobaek.memo.data.*
import com.yeobaek.memo.db.MemoDatabase
import com.yeobaek.memo.ui.AppDependencies
import com.yeobaek.memo.ui.ConnectionVault
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.browser.window
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.js.Promise
import org.w3c.dom.Worker

fun webDependencies(): AppDependencies {
    val client = HttpClient(Js) { configureMemoClient() }
    val access = WebDatabaseAccess()
    val store = SqlClientStore(access)
    return AppDependencies(
        openStore = { store },
        remote = KtorRemoteSync(client),
        vault = object : ConnectionVault {
            override fun load(): WorkspaceConnection? {
                val text = window.sessionStorage.getItem("yeobaek.workspace") ?: return null
                val value = Json.parseToJsonElement(text).jsonObject
                return WorkspaceConnection(value.getValue("server").jsonPrimitive.content, value.getValue("token").jsonPrimitive.content)
            }
            override fun save(connection: WorkspaceConnection) {
                val text = buildJsonObject { put("server", connection.server); put("token", connection.token) }.toString()
                window.sessionStorage.setItem("yeobaek.workspace", text)
            }
        },
        copyText = { text -> clipboardOperation { window.navigator.asDynamic().clipboard.writeText(text).unsafeCast<Promise<Unit>>().await() } },
        readText = { clipboardOperation { window.navigator.asDynamic().clipboard.readText().unsafeCast<Promise<String>>().await() } },
        defaultServer = "http://localhost:8080",
        dispose = { client.close(); access.close() },
        initialNoteId = window.location.hash.takeIf { it.startsWith("#note/") }?.removePrefix("#note/")?.takeIf { it.isNotBlank() },
    )
}

private suspend fun <T> clipboardOperation(block: suspend () -> T): T = try {
    block()
} catch (cancelled: CancellationException) { throw cancelled }
catch (error: Throwable) { throw IllegalStateException("Clipboard operation failed", error) }

/** Keep the loaded SQL runtime available offline; reload its image under a Web Lock. */
private class WebDatabaseAccess : DatabaseAccess {
    private var session: WebSession? = null

    fun close() {
        val old = session
        session = null
        old?.close()
    }

    override suspend fun <T> use(write: Boolean, block: suspend (MemoDatabase) -> T): T = supervisorScope {
        val locks = window.navigator.asDynamic().locks
        check(locks != null && jsTypeOf(locks.request) == "function") { "Web Locks requires a supported secure Chrome context" }
        val caller = this
        val abort = js("new AbortController()")
        val options = js("({mode: 'exclusive'})")
        options.signal = abort.signal
        val callback: (dynamic) -> Promise<T> = {
            caller.promise {
                val active = session ?: WebSession().also { session = it }
                val driver = active.driver
                try {
                    active.reload()
                    val version = driver.executeQuery(null, "PRAGMA user_version", { cursor ->
                        QueryResult.AsyncValue {
                            check(cursor.next().await())
                            cursor.getLong(0) ?: 0L
                        }
                    }, 0).await()
                    check(version <= MemoDatabase.Schema.version) { "Newer SQLite schema must not be downgraded" }
                    val database = MemoDatabase(driver)
                    if (version < MemoDatabase.Schema.version) database.transaction {
                        if (version == 0L) MemoDatabase.Schema.create(driver).await()
                        else MemoDatabase.Schema.migrate(driver, version, MemoDatabase.Schema.version).await()
                        driver.execute(null, "PRAGMA user_version=${MemoDatabase.Schema.version}", 0).await()
                    }
                    bounded(30_000) { block(database) }
                } catch (error: Throwable) {
                    if (session === active) session = null
                    try { active.close() } catch (_: Throwable) { }
                    if (error is CancellationException) throw error
                    // SQLDelight's worker exception is a JS Error, not a Kotlin
                    // Exception. Preserve cancellation but expose storage faults
                    // through the common model's recoverable error contract.
                    throw IllegalStateException("Local storage operation failed", error)
                }
            }
        }
        try {
            bounded(60_000) { locks.request("yeobaek.memo.sqlite.v1", options, callback).unsafeCast<Promise<T>>().await() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            throw IllegalStateException("Local storage operation failed", error)
        } finally { abort.abort() }
    }
}

/** A separate MessagePort keeps control replies out of SQLDelight's integer-ID protocol. */
private class WebSession {
    private val worker = Worker("sqlite-worker.js")
    val driver = WebWorkerDriver(worker)
    private val channel = js("new MessageChannel()")
    private var sequence = 0
    private var pending: CompletableDeferred<Unit>? = null

    init {
        channel.port1.onmessage = { event: dynamic ->
            if (event.data.id == sequence) {
                if (event.data.error != null) pending?.completeExceptionally(IllegalStateException("Could not reload durable SQLite image"))
                else pending?.complete(Unit)
            }
            Unit
        }
        channel.port1.start()
        val message = js("({action: 'connect_control'})")
        message.port = channel.port2
        val transfer = js("[]")
        transfer.push(channel.port2)
        worker.asDynamic().postMessage(message, transfer)
    }

    suspend fun reload() {
        check(pending == null)
        val result = CompletableDeferred<Unit>()
        pending = result
        sequence++
        val message = js("({action: 'reload'})")
        message.id = sequence
        try {
            channel.port1.postMessage(message)
            bounded(20_000) { result.await() }
        } finally { pending = null }
    }

    fun close() {
        pending?.cancel()
        try { driver.close() } finally {
            try { worker.terminate() } finally { channel.port1.close() }
        }
    }
}

private suspend fun <T> bounded(timeout: Long, block: suspend () -> T): T = try {
    withTimeout(timeout) { block() }
} catch (_: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    throw IllegalStateException("Local storage operation timed out")
}
