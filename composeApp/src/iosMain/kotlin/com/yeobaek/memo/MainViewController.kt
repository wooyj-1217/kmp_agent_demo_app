package com.yeobaek.memo

import androidx.compose.ui.window.ComposeUIViewController
import androidx.compose.runtime.CompositionLocalProvider
import app.cash.sqldelight.async.coroutines.synchronous
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import com.yeobaek.memo.data.*
import com.yeobaek.memo.db.MemoDatabase
import com.yeobaek.memo.ui.AppDependencies
import com.yeobaek.memo.ui.ConnectionVault
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import platform.UIKit.UIPasteboard
import platform.UIKit.UIView
import com.yeobaek.memo.platform.LocalIosPasteProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class IosConnectionSnapshot(val connection: WorkspaceConnection?)

interface IosConnectionVault {
    @Throws(Exception::class)
    fun load(): IosConnectionSnapshot
    @Throws(Exception::class)
    fun save(connection: WorkspaceConnection)
}

interface IosPasteCallback { fun onPaste(text: String?) }

interface IosPasteProvider {
    fun makePasteControl(callback: IosPasteCallback): UIView
    fun setPasteControlEnabled(view: UIView, enabled: Boolean)
}

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
fun MainViewController(vault: IosConnectionVault, pasteProvider: IosPasteProvider) = run {
    val client = HttpClient(Darwin) { configureMemoClient() }
    var driver: NativeSqliteDriver? = null
    var store: ClientStore? = null
    val dependencies = AppDependencies(
        openStore = {
            store ?: run {
                val opened = NativeSqliteDriver(MemoDatabase.Schema.synchronous(), "yeobaek.db")
                opened.execute(null, "PRAGMA foreign_keys=ON", 0)
                driver = opened
                SqlClientStore(NativeDatabaseAccess(MemoDatabase(opened))).also { store = it }
            }
        },
        remote = KtorRemoteSync(client),
        vault = object : ConnectionVault {
            override fun load(): WorkspaceConnection? = vault.load().connection
            override fun save(connection: WorkspaceConnection) = vault.save(connection)
        },
        copyText = { text -> withContext(Dispatchers.Main.immediate) { UIPasteboard.generalPasteboard.string = text } },
        defaultServer = "http://localhost:8080",
        dispose = { client.close(); driver?.close() },
    )
    ComposeUIViewController {
        CompositionLocalProvider(LocalIosPasteProvider provides pasteProvider) { App(dependencies) }
    }
}
