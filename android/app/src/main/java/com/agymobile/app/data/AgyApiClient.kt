package com.agymobile.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ApiException(val statusCode: Int?, message: String) : IOException(message)

class AgyApiClient(
    private val restClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
    private val sseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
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

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun buildRequest(
        serverUrl: String,
        token: String,
        path: String,
        builder: Request.Builder.() -> Unit = {},
    ): Request {
        val base = normalizeServerUrl(serverUrl)
        if (base.isBlank()) throw ApiException(null, "未配置后端地址")
        val fullUrl = "$base$path"
        if (fullUrl.toHttpUrlOrNull() == null) throw ApiException(null, "后端地址格式不正确")
        return Request.Builder()
            .url(fullUrl)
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
                            403 -> parsedDetail ?: "路径超出允许范围 (403)"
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
        val req = runCatching { buildRequest(serverUrl, token, "/api/ping") }.getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun getModelsInfo(serverUrl: String, token: String, refresh: Boolean = false): Result<ModelsResponse> {
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/meta/models?refresh=$refresh")
        }.getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun getModels(serverUrl: String, token: String, refresh: Boolean = false): Result<List<ModelOption>> =
        getModelsInfo(serverUrl, token, refresh).map { it.models }

    suspend fun getUsage(serverUrl: String, token: String, refresh: Boolean = false): Result<UsageResponse> {
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/meta/usage?refresh=$refresh")
        }.getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun getCommands(serverUrl: String, token: String): Result<List<CommandItem>> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/meta/commands") }
            .getOrElse { return Result.failure(it) }
        return executeJson<CommandsResponse>(req).map { it.commands }
    }

    suspend fun getEnvironment(
        serverUrl: String,
        token: String,
        refresh: Boolean = false,
    ): Result<EnvironmentResponse> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/meta/environment?refresh=$refresh") }
            .getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun listProjects(serverUrl: String, token: String): Result<ProjectsResponse> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/projects") }
            .getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun createProject(
        serverUrl: String,
        token: String,
        path: String,
        name: String? = null,
    ): Result<ProjectDto> {
        val payload = json.encodeToString(CreateProjectRequest(path = path, name = name))
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/projects") {
                post(payload.toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson<CreateProjectResponse>(req).map { it.project }
    }

    suspend fun listDirectory(
        serverUrl: String,
        token: String,
        path: String? = null,
        showHidden: Boolean = false,
    ): Result<FsListResponse> {
        val query = buildString {
            append("?show_hidden=$showHidden")
            if (!path.isNullOrBlank()) append("&path=${enc(path)}")
        }
        val req = runCatching { buildRequest(serverUrl, token, "/api/fs/list$query") }
            .getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun createDirectory(
        serverUrl: String,
        token: String,
        parentPath: String,
        name: String,
    ): Result<FsEntryDto> {
        val payload = json.encodeToString(MkdirRequest(parentPath = parentPath, name = name))
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/fs/mkdir") {
                post(payload.toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson<MkdirResponse>(req).map { it.entry }
    }

    suspend fun searchFiles(
        serverUrl: String,
        token: String,
        workdir: String?,
        query: String,
    ): Result<List<FileSearchItem>> {
        val qs = buildString {
            append("?q=${enc(query)}")
            if (!workdir.isNullOrBlank()) append("&workdir=${enc(workdir)}")
        }
        val req = runCatching { buildRequest(serverUrl, token, "/api/fs/search$qs") }
            .getOrElse { return Result.failure(it) }
        return executeJson<FileSearchResponse>(req).map { it.files }
    }

    suspend fun getGitDiff(
        serverUrl: String,
        token: String,
        workdir: String?,
    ): Result<GitDiffResponse> {
        val qs = if (!workdir.isNullOrBlank()) "?workdir=${enc(workdir)}" else ""
        val req = runCatching { buildRequest(serverUrl, token, "/api/git/diff$qs") }
            .getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun uploadFile(
        serverUrl: String,
        token: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<AttachmentDto> = withContext(Dispatchers.IO) {
        runCatching {
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    fileName,
                    bytes.toRequestBody(mimeType.toMediaTypeOrNull()),
                )
                .build()
            val req = buildRequest(serverUrl, token, "/api/uploads") { post(multipart) }
            restClient.newCall(req).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw ApiException(response.code, "上传失败 (HTTP ${response.code})")
                }
                json.decodeFromString<UploadResponse>(bodyStr).attachment
            }
        }
    }

    suspend fun listSessions(
        serverUrl: String,
        token: String,
        query: String? = null,
        workdir: String? = null,
        status: String? = null,
        pinnedOnly: Boolean = false,
        includeSubagents: Boolean = false,
    ): Result<List<SessionSummary>> {
        val qs = buildString {
            append("?pinned_only=$pinnedOnly&include_subagents=$includeSubagents")
            if (!query.isNullOrBlank()) append("&q=${enc(query)}")
            if (!workdir.isNullOrBlank()) append("&workdir=${enc(workdir)}")
            if (!status.isNullOrBlank()) append("&status=${enc(status)}")
        }
        val req = runCatching { buildRequest(serverUrl, token, "/api/sessions$qs") }
            .getOrElse { return Result.failure(it) }
        return executeJson<SessionsResponse>(req).map { it.sessions }
    }

    suspend fun createSession(
        serverUrl: String,
        token: String,
        request: CreateSessionRequest = CreateSessionRequest(),
    ): Result<SessionSummary> {
        val payload = json.encodeToString(request)
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/sessions") {
                post(payload.toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson<CreateSessionResponse>(req).map { it.session }
    }

    suspend fun updateSession(
        serverUrl: String,
        token: String,
        sessionId: String,
        request: UpdateSessionRequest,
    ): Result<SessionSummary> {
        val payload = json.encodeToString(request)
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/sessions/${enc(sessionId)}") {
                patch(payload.toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson<CreateSessionResponse>(req).map { it.session }
    }

    suspend fun getSessionDetail(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): Result<SessionDetailResponse> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/sessions/${enc(sessionId)}") }
            .getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun deleteSession(
        serverUrl: String,
        token: String,
        sessionId: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = buildRequest(serverUrl, token, "/api/sessions/${enc(sessionId)}") { delete() }
            restClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    val bodyStr = response.body?.string().orEmpty()
                    val detail = runCatching {
                        json.decodeFromString<ErrorDetailResponse>(bodyStr).detail
                    }.getOrNull()
                    throw ApiException(response.code, detail ?: "删除失败 (HTTP ${response.code})")
                }
            }
        }
    }

    suspend fun sendMessage(
        serverUrl: String,
        token: String,
        sessionId: String,
        request: SendMessageRequest,
    ): Result<SendMessageResponse> {
        val payload = json.encodeToString(request)
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/sessions/${enc(sessionId)}/messages") {
                post(payload.toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun deleteQueuedMessage(
        serverUrl: String,
        token: String,
        sessionId: String,
        queueId: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = buildRequest(serverUrl, token, "/api/sessions/${enc(sessionId)}/queue/${enc(queueId)}") {
                delete()
            }
            restClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) throw ApiException(response.code, "取消排队失败")
            }
        }
    }

    suspend fun sendQueuedMessageNow(
        serverUrl: String,
        token: String,
        sessionId: String,
        queueId: String,
    ): Result<SendMessageResponse> {
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/sessions/${enc(sessionId)}/queue/${enc(queueId)}/send-now") {
                post("{}".toRequestBody(jsonMediaType))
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
            buildRequest(serverUrl, token, "/api/runs/${enc(runId)}/cancel") {
                post("{}".toRequestBody(jsonMediaType))
            }
        }.getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun listArtifacts(
        serverUrl: String,
        token: String,
        convId: String,
    ): Result<List<ArtifactItemDto>> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/conversations/${enc(convId)}/artifacts") }
            .getOrElse { return Result.failure(it) }
        return executeJson<ArtifactsListResponse>(req).map { it.artifacts }
    }

    suspend fun getArtifactText(
        serverUrl: String,
        token: String,
        convId: String,
        relPath: String,
    ): Result<ArtifactContentResponse> {
        val req = runCatching {
            buildRequest(serverUrl, token, "/api/conversations/${enc(convId)}/artifacts/content?path=${enc(relPath)}")
        }.getOrElse { return Result.failure(it) }
        return executeJson(req)
    }

    suspend fun getArtifactBytes(
        serverUrl: String,
        token: String,
        convId: String,
        relPath: String,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val req = buildRequest(
                serverUrl,
                token,
                "/api/conversations/${enc(convId)}/artifacts/content?path=${enc(relPath)}",
            ) {
                header("Accept", "*/*")
            }
            restClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) throw ApiException(response.code, "读取产物失败")
                response.body?.bytes() ?: ByteArray(0)
            }
        }
    }

    suspend fun listSubagents(
        serverUrl: String,
        token: String,
        convId: String,
    ): Result<List<SessionSummary>> {
        val req = runCatching { buildRequest(serverUrl, token, "/api/conversations/${enc(convId)}/subagents") }
            .getOrElse { return Result.failure(it) }
        return executeJson<SubagentsResponse>(req).map { it.subagents }
    }

    fun streamRun(
        serverUrl: String,
        token: String,
        runId: String,
        afterSeq: Int,
    ): Flow<SseEvent> = openSseFlow(
        serverUrl = serverUrl,
        token = token,
        path = "/api/runs/${enc(runId)}/stream?after_seq=$afterSeq",
    )

    fun watchExternalConversation(
        serverUrl: String,
        token: String,
        convId: String,
    ): Flow<SseEvent> = openSseFlow(
        serverUrl = serverUrl,
        token = token,
        path = "/api/external/${enc(convId)}/watch",
    )

    private fun openSseFlow(
        serverUrl: String,
        token: String,
        path: String,
    ): Flow<SseEvent> = callbackFlow {
        val base = normalizeServerUrl(serverUrl)
        if (base.isBlank()) {
            trySend(SseEvent.TransportFailure("未配置后端地址"))
            close()
            return@callbackFlow
        }

        val request = Request.Builder()
            .url("$base$path")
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
                        val payload = runCatching { json.decodeFromString<SseDeltaPayload>(data) }.getOrNull() ?: return
                        val seq = if (payload.seq > 0) payload.seq else (parsedId ?: 0)
                        emitLossless(SseEvent.Delta(seq = seq, text = payload.text))
                    }

                    "thinking" -> {
                        val payload = runCatching { json.decodeFromString<SseDeltaPayload>(data) }.getOrNull() ?: return
                        val seq = if (payload.seq > 0) payload.seq else (parsedId ?: 0)
                        emitLossless(SseEvent.Thinking(seq = seq, text = payload.text))
                    }

                    "tool" -> {
                        val payload = runCatching { json.decodeFromString<SseToolPayload>(data) }.getOrNull() ?: return
                        val seq = if (payload.seq > 0) payload.seq else (parsedId ?: 0)
                        emitLossless(
                            SseEvent.Tool(
                                seq = seq,
                                name = payload.name,
                                summary = payload.summary,
                                label = payload.label.ifBlank { payload.name },
                                output = payload.output,
                                state = payload.state,
                                stepIndex = payload.stepIndex,
                            )
                        )
                    }

                    "status" -> {
                        val payload = runCatching { json.decodeFromString<SseStatusPayload>(data) }.getOrNull() ?: return
                        val seq = if (payload.seq > 0) payload.seq else (parsedId ?: 0)
                        emitLossless(SseEvent.Status(seq = seq, label = payload.label))
                    }

                    "external_snapshot" -> {
                        val payload = runCatching {
                            json.decodeFromString<SseExternalSnapshotPayload>(data)
                        }.getOrNull() ?: return
                        emitLossless(
                            SseEvent.ExternalSnapshot(
                                conversationId = payload.conversationId,
                                isExternalRunning = payload.isExternalRunning,
                                messages = payload.messages,
                            )
                        )
                    }

                    "done" -> {
                        reachedTerminal.set(true)
                        val payload = runCatching { json.decodeFromString<SseTerminalPayload>(data) }.getOrNull()
                        val seq = payload?.seq?.takeIf { it > 0 } ?: (parsedId ?: 0)
                        emitLossless(SseEvent.Done(seq = seq))
                        eventSource.cancel()
                        close()
                    }

                    "error" -> {
                        reachedTerminal.set(true)
                        val payload = runCatching { json.decodeFromString<SseTerminalPayload>(data) }.getOrNull()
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
                        val payload = runCatching { json.decodeFromString<SseTerminalPayload>(data) }.getOrNull()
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
