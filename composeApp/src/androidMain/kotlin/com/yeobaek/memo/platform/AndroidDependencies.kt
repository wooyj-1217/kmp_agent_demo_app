package com.yeobaek.memo.platform

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.cash.sqldelight.async.coroutines.synchronous
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.yeobaek.memo.data.*
import com.yeobaek.memo.db.MemoDatabase
import com.yeobaek.memo.ui.AppDependencies
import com.yeobaek.memo.ui.ConnectionVault
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.*

fun androidDependencies(context: Context): AppDependencies {
    val app = context.applicationContext
    val client = HttpClient(OkHttp) { configureMemoClient() }
    var driver: AndroidSqliteDriver? = null
    var store: ClientStore? = null
    return AppDependencies(
        openStore = {
            store ?: run {
                val opened = AndroidSqliteDriver(MemoDatabase.Schema.synchronous(), app, "yeobaek.db")
                opened.execute(null, "PRAGMA foreign_keys=ON", 0)
                driver = opened
                SqlClientStore(NativeDatabaseAccess(MemoDatabase(opened))).also { store = it }
            }
        },
        remote = KtorRemoteSync(client),
        vault = AndroidConnectionVault(app),
        copyText = { text ->
            (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("메모", text))
        },
        readText = { (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(app)?.toString() },
        defaultServer = "http://10.0.2.2:8080",
        dispose = { client.close(); driver?.close() },
    )
}

private class AndroidConnectionVault(context: Context) : ConnectionVault {
    private val preferences = context.getSharedPreferences("yeobaek.workspace.private", Context.MODE_PRIVATE)
    private val alias = "yeobaek.workspace.v1"
    private fun key(): SecretKey {
        val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (keystore.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    override fun load(): WorkspaceConnection? {
        val record = preferences.getString("record", null) ?: return null
        val parts = record.split('.', limit = 2)
        require(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        val value = Json.parseToJsonElement(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)).decodeToString()).jsonObject
        return WorkspaceConnection(value.getValue("server").jsonPrimitive.content, value.getValue("token").jsonPrimitive.content)
    }
    override fun save(connection: WorkspaceConnection) {
        val bytes = buildJsonObject { put("server", connection.server); put("token", connection.token) }.toString().encodeToByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + "." + Base64.encodeToString(cipher.doFinal(bytes), Base64.NO_WRAP)
        if (!preferences.edit().putString("record", encrypted).commit()) throw IOException("Could not persist connection")
    }
}
