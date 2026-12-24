package com.agymobile.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ApiException(val statusCode: Int?, message: String) : IOException(message)

class AgyApiClient(
    private val restClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
    private val sseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        // Backend sends `: keep-alive` every 15s; 45s read timeout detects silent half-open drops.
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun buildRequest(
        serverUrl: String,
        token: String,
        path: String,
        builder: Request.Builder.() -> Unit = {},
    ): Request {
        val base = normalizeServerUrl(serverUrl)
        if (base.isBlank()) {
            throw ApiException(null, "未配置后端地址")
        }
        return Request.Builder()
            .url("$base$path")
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Accept", "application/json")
            .apply(builder)
            .build()
    }

    private suspend inline fun <reified T> executeJson(request: Request): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching {
                restClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val parsedDetail = runCatching {
                            json.decodeFromString<ErrorDetailResponse>(bodyStr).detail
                        }.getOrNull()
                        val msg = when (response.code) {
                            401 -> "鉴权失败 (401)：请检查 Auth Token 是否正确"
                            409 -> parsedDetail ?: "当前会话已有任务正在运行"
                            else -> parsedDetail ?: "请求失败 (HTTP ${response.code})"
                        }
                        throw ApiException(response.code, msg)
                    }
                    json.decodeFromString<T>(bodyStr)
                }
            }
        }

    suspend fun ping(serverUrl: String, token: String): Result<PingResponse> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/ping") }
            .getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun listSessions(serverUrl: String, token: String): Result<List<SessionSummary>> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/sessions") }
            .getOrElse { return Result.failure(it) }
        return executeJson<SessionsResponse>(req).map { it.sessions }
    }

    suspend fun createSession(
        serverUrl: String,
        token: String,
        title: String? = null,
    ): Result<SessionSummary> {
        val payload = json.encodeToString(CreateSessionRequest(title = title))
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/sessions") {
                post(payload.toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson<CreateSessionResponse>(req).map { it.session }
    }

    suspend fun getSessionDetail(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): Result<SessionDetailResponse> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/sessions/$sessionId") }
            .getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun deleteSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = buildRequest(serverUrl, token, "/api/sessions/$sessionId") { delete() }
            restClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    throw ApiException(response.code, "删除失败 (HTTP ${response.code})")
                }
            }
        }
    }

    suspend fun sendMessage(
        serverUrl: String,
        token: String,
        sessionId: String,
        content: String,
    ): Result<SendMessageResponse> {
        val payload = json.encodeToString(SendMessageRequest(content = content))
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/sessions/$sessionId/messages") {
                post(payload.toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun cancelRun(
        serverUrl: String,
        token: String,
        runId: String,
    ): Result<CancelRunResponse> {
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/runs/$runId/cancel") {
                post("{}".toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    fun streamRun(
        serverUrl: String,
        token: String,
        runId: String,
        afterSeq: Int,
    ): Flow<SseEvent> = callbackFlow {
        val base = normalizeServerUrl(serverUrl)
        if (base.isBlank()) {
            trySend(SseEvent.TransportFailure("未配置后端地址"))
            close()
            return@callbackFlow
        }

        val request = Request.Builder()
            .url("$base/api/runs/$runId/stream?after_seq=$afterSeq")
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .build()

        val reachedTerminal = AtomicBoolean(false)

        fun emitLossless(event: SseEvent) {
            runCatching { trySendBlocking(event) }
        }

        val listener = object : EventSourceListener() {
            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String,
            ) {
                val parsedId = id?.toIntOrNull()
                when (type) {
                    "delta" -> {
                        val payload = runCatching {
                            json.decodeFromString<SseDeltaPayload>(data)
                        }.getOrNull() ?: return
                        val seq = if (payload.seq > 0) payload.seq else (parsedId ?: 0)
                        emitLossless(SseEvent.Delta(seq = seq, text = payload.text))
                    }

                    "status" -> {
                        val payload = runCatching {
                            json.decodeFromString<SseStatusPayload>(data)
                        }.getOrNull() ?: return
                        val seq = if (payload.seq > 0) payload.seq else (parsedId ?: 0)
                        emitLossless(SseEvent.Status(seq = seq, label = payload.label))
                    }

                    "done" -> {
                        reachedTerminal.set(true)
                        val payload = runCatching {
                            json.decodeFromString<SseTerminalPayload>(data)
                        }.getOrNull()
                        val seq = payload?.seq?.takeIf { it > 0 } ?: (parsedId ?: 0)
                        emitLossless(SseEvent.Done(seq = seq))
                        eventSource.cancel()
                        close()
                    }

                    "error" -> {
                        reachedTerminal.set(true)
                        val payload = runCatching {
                            json.decodeFromString<SseTerminalPayload>(data)
                        }.getOrNull()
                        val seq = payload?.seq?.takeIf { it > 0 } ?: (parsedId ?: 0)
                        emitLossless(
                            SseEvent.Error(
                                seq = seq,
                                message = payload?.message ?: "任务执行失败",
                            )
                        )
                        eventSource.cancel()
                        close()
                    }

                    "cancelled" -> {
                        reachedTerminal.set(true)
                        val payload = runCatching {
                            json.decodeFromString<SseTerminalPayload>(data)
                        }.getOrNull()
                        val seq = payload?.seq?.takeIf { it > 0 } ?: (parsedId ?: 0)
                        emitLossless(
                            SseEvent.Cancelled(
                                seq = seq,
                                message = payload?.message ?: "已停止生成",
                            )
                        )
                        eventSource.cancel()
                        close()
                    }
                }
            }

            override fun onClosed(eventSource: EventSource) {
                if (!reachedTerminal.get()) {
                    emitLossless(SseEvent.TransportFailure("流式连接已断开"))
                }
                close()
            }

            override fun onFailure(
                eventSource: EventSource,
                t: Throwable?,
                response: Response?,
            ) {
                if (reachedTerminal.get()) {
                    close()
                    return
                }
                val msg = when {
                    response?.code == 401 -> "鉴权失败 (401)"
                    response != null -> "流式连接失败 (HTTP ${response.code})"
                    t != null -> t.message ?: "网络连接中断"
                    else -> "网络连接中断"
                }
                emitLossless(SseEvent.TransportFailure(msg))
                close()
            }
        }

        val eventSource = EventSources.createFactory(sseClient).newEventSource(request, listener)
        awaitClose {
            eventSource.cancel()
        }
    }
}
