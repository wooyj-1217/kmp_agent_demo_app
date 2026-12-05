package com.yeobaek.memo.server

import com.yeobaek.memo.model.NoteLimits
import com.yeobaek.memo.model.SyncRequest
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.*
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

fun main() {
    val token = requireNotNull(System.getenv("MEMO_TOKEN")) { "Set MEMO_TOKEN" }
    require(token.isNotBlank() && token.none { it == '\r' || it == '\n' }) { "Invalid workspace token configuration" }
    val database = SyncDatabase(
        requireNotNull(System.getenv("DATABASE_URL")) { "Set DATABASE_URL" },
        requireNotNull(System.getenv("DATABASE_USER")) { "Set DATABASE_USER" },
        requireNotNull(System.getenv("DATABASE_PASSWORD")) { "Set DATABASE_PASSWORD" },
    )
    val origins = requireNotNull(System.getenv("MEMO_ALLOWED_ORIGINS")) { "Set MEMO_ALLOWED_ORIGINS" }.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    require(origins.isNotEmpty()) { "Set explicit allowed origins" }
    embeddedServer(Netty, host = System.getenv("MEMO_HOST") ?: "127.0.0.1", port = (System.getenv("MEMO_PORT") ?: "8080").toInt()) {
        memoModule(database, token, origins)
    }.start(wait = true)
}

fun Application.memoModule(database: SyncDatabase, token: String, origins: List<String>) {
    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = false; encodeDefaults = true }) }
    install(CORS) {
        origins.forEach {
            val origin = Url(it)
            require(origin.host.isNotBlank() && '*' !in origin.host && origin.port in 1..65535)
            require(origin.protocol in setOf(URLProtocol.HTTP, URLProtocol.HTTPS) && origin.encodedPath in setOf("", "/") && origin.user == null && origin.password == null && origin.fragment.isEmpty() && origin.parameters.isEmpty())
            allowHost(origin.authority, schemes = listOf(origin.protocol.name))
        }
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        allowMethod(HttpMethod.Post)
    }
    routing {
        get("/health") {
            val healthy = withContext(Dispatchers.IO) { database.healthy() }
            call.respond(if (healthy) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable, mapOf("status" to if (healthy) "ready" else "unavailable"))
        }
        post("/v1/sync") {
            val supplied = call.request.header(HttpHeaders.Authorization)?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")
            if (supplied == null || !MessageDigest.isEqual(supplied.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))) {
                call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "unauthorized")); return@post
            }
            if (call.request.contentType().withoutParameters() != ContentType.Application.Json) {
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to "invalid_content_type")); return@post
            }
            if ((call.request.contentLength() ?: 0) > NoteLimits.REQUEST_BYTES) {
                call.respond(HttpStatusCode.PayloadTooLarge, mapOf("error" to "request_too_large")); return@post
            }
            val body = ByteArrayOutputStream()
            val input = call.receiveChannel()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val size = input.readAvailable(buffer, 0, buffer.size)
                if (size == -1) break
                if (body.size() + size > NoteLimits.REQUEST_BYTES) {
                    input.cancel()
                    call.respond(HttpStatusCode.PayloadTooLarge, mapOf("error" to "request_too_large")); return@post
                }
                body.write(buffer, 0, size)
            }
            val request = try { Json.decodeFromString<SyncRequest>(body.toByteArray().decodeToString(throwOnInvalidSequence = true)) }
            catch (_: Exception) { call.respond(HttpStatusCode.BadRequest, mapOf("error" to "invalid_request")); return@post }
            try {
                val response = withContext(Dispatchers.IO) { database.sync(request) }
                call.respond(response)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: InvalidSync) { call.respond(HttpStatusCode.BadRequest, mapOf("error" to "invalid_request")) }
            catch (_: OperationConflict) { call.respond(HttpStatusCode.Conflict, mapOf("error" to "operation_conflict")) }
            catch (_: Exception) { call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to "temporarily_unavailable")) }
        }
    }
}
