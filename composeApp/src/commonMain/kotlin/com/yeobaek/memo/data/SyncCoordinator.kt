package com.yeobaek.memo.data

import com.yeobaek.memo.model.SyncRequest
import com.yeobaek.memo.model.SyncResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class WorkspaceConnection(val server: String, val token: String) {
    override fun toString(): String = "WorkspaceConnection(token=REDACTED)"

    fun validated(): WorkspaceConnection {
        val url = try { Url(server.trim()) } catch (_: Exception) { throw SyncFailure(SyncProblem.ADDRESS) }
        val local = url.host.lowercase() in setOf("localhost", "127.0.0.1", "::1", "[::1]", "10.0.2.2")
        if (url.host.isBlank() || '*' in url.host || url.port !in 1..65535) throw SyncFailure(SyncProblem.ADDRESS)
        if (url.protocol != URLProtocol.HTTPS && !(url.protocol == URLProtocol.HTTP && local)) throw SyncFailure(SyncProblem.ADDRESS)
        if (url.user != null || url.password != null || url.fragment.isNotEmpty() || !url.parameters.isEmpty() || url.encodedPath !in setOf("", "/")) throw SyncFailure(SyncProblem.ADDRESS)
        if (token.isBlank() || token.any { it == '\r' || it == '\n' }) throw SyncFailure(SyncProblem.AUTH)
        return WorkspaceConnection(server.trim().trimEnd('/'), token)
    }
}

enum class SyncProblem(val message: String, val retryAutomatically: Boolean) {
    ADDRESS("서버 주소를 확인해 주세요. 로컬 개발 서버 외에는 HTTPS가 필요합니다.", false),
    AUTH("작업공간 토큰을 확인해 주세요.", false),
    INVALID_REQUEST("전송할 내용을 서버가 거절했습니다. 기기의 메모는 유지됩니다.", false),
    OPERATION_CONFLICT("전송 ID의 내용이 일치하지 않습니다. 기기의 메모는 유지됩니다.", false),
    TOO_LARGE("전송할 내용이 서버의 크기 한도를 초과했습니다.", false),
    UNAVAILABLE("서버에 연결하지 못했습니다. 메모는 기기에 보관됩니다.", true),
    INVALID_RESPONSE("서버 응답을 확인하지 못했습니다. 메모와 전송 대기 내용을 유지합니다.", true),
}

class SyncFailure(val problem: SyncProblem) : Exception(problem.message)

interface RemoteSync {
    suspend fun exchange(connection: WorkspaceConnection, request: SyncRequest): SyncResponse
}

class KtorRemoteSync(private val client: HttpClient) : RemoteSync {
    override suspend fun exchange(connection: WorkspaceConnection, request: SyncRequest): SyncResponse {
        val checked = connection.validated()
        val response = try {
            client.post("${checked.server}/v1/sync") {
                header(HttpHeaders.Authorization, "Bearer ${checked.token}")
                contentType(ContentType.Application.Json)
                setBody(request)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        // Ktor's JS engine reports a rejected fetch as kotlin.Error.
        catch (_: Throwable) { throw SyncFailure(SyncProblem.UNAVAILABLE) }
        if (response.status.value != 200) throw SyncFailure(when (response.status.value) {
            401, 403 -> SyncProblem.AUTH
            400 -> SyncProblem.INVALID_REQUEST
            409 -> SyncProblem.OPERATION_CONFLICT
            413 -> SyncProblem.TOO_LARGE
            else -> SyncProblem.UNAVAILABLE
        })
        return try { response.body() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { throw SyncFailure(SyncProblem.INVALID_RESPONSE) }
    }
}

/** Network serialization is separate from the store lock, so typing can continue. */
class SyncCoordinator(
    private val store: ClientStore,
    private val remote: RemoteSync,
    private val localTransitions: Mutex = Mutex(),
    private val onCommitted: (MergedSync) -> Unit = {},
) {
    private val network = Mutex()

    suspend fun sync(connection: WorkspaceConnection): MergedSync = network.withLock {
        val checked = connection.validated()
        lateinit var request: SyncRequest
        localTransitions.withLock {
            store.update { before ->
                ClientEdits.prepare(before).also { request = it.request }.snapshot
            }
        }
        val response = remote.exchange(checked, request)
        localTransitions.withLock {
            var remaps: Map<String, String> = emptyMap()
            val committed = store.update { latest ->
                try {
                    ClientEdits.merge(latest, request, response).also { remaps = it.editorRemaps }.snapshot
                } catch (_: IllegalArgumentException) { throw SyncFailure(SyncProblem.INVALID_RESPONSE) }
                catch (_: IllegalStateException) { throw SyncFailure(SyncProblem.INVALID_RESPONSE) }
            }
            MergedSync(committed, remaps).also(onCommitted)
        }
    }
}
