package com.agymobile.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.agymobile.app.data.AgyApiClient
import com.agymobile.app.data.AppSettings
import com.agymobile.app.data.MessageDto
import com.agymobile.app.data.RunDto
import com.agymobile.app.data.SessionSummary
import com.agymobile.app.data.SettingsStore
import com.agymobile.app.data.SseEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ConnectionTestState {
    data object Idle : ConnectionTestState
    data object Testing : ConnectionTestState
    data class Success(val message: String) : ConnectionTestState
    data class Failure(val message: String) : ConnectionTestState
}

data class ChatUiState(
    val settings: AppSettings = AppSettings(),
    val showSettings: Boolean = false,
    val sessions: List<SessionSummary> = emptyList(),
    val currentSessionId: String? = null,
    val currentSessionTitle: String = "新对话",
    val messages: List<MessageDto> = emptyList(),
    val activeRun: RunDto? = null,
    val isLoadingSessions: Boolean = false,
    val isLoadingSession: Boolean = false,
    val isSending: Boolean = false,
    val isReconnecting: Boolean = false,
    val liveStatusLabel: String? = null,
    val errorBanner: String? = null,
    val testConnectionState: ConnectionTestState = ConnectionTestState.Idle,
)

class ChatViewModel(
    private val settingsStore: SettingsStore,
    private val api: AgyApiClient = AgyApiClient(),
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var streamJob: Job? = null
    private var syncJob: Job? = null
    private var attachedRunId: String? = null
    private var sessionEpoch: Long = 0L
    private var initialized = false

    private fun nextSessionEpoch(): Long {
        sessionEpoch += 1L
        syncJob?.cancel()
        syncJob = null
        return sessionEpoch
    }

    init {
        viewModelScope.launch {
            val initial = settingsStore.settingsFlow.first()
            _uiState.update {
                it.copy(
                    settings = initial,
                    showSettings = !initial.isConfigured,
                )
            }
            initialized = true
            if (initial.isConfigured) {
                val epoch = nextSessionEpoch()
                syncJob = viewModelScope.launch {
                    bootstrapSession(preferredSessionId = initial.lastSessionId.ifBlank { null }, epoch = epoch)
                }
            }
        }
    }

    fun openSettings() {
        _uiState.update {
            it.copy(
                showSettings = true,
                testConnectionState = ConnectionTestState.Idle,
            )
        }
    }

    fun closeSettings() {
        if (_uiState.value.settings.isConfigured) {
            _uiState.update { it.copy(showSettings = false) }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorBanner = null) }
    }

    fun testConnection(serverUrl: String, authToken: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(testConnectionState = ConnectionTestState.Testing) }
            val startMs = System.currentTimeMillis()
            val result = api.ping(serverUrl, authToken)
            val elapsed = System.currentTimeMillis() - startMs
            result.fold(
                onSuccess = { ping ->
                    _uiState.update {
                        it.copy(
                            testConnectionState = ConnectionTestState.Success(
                                "连接成功 (${elapsed}ms) · 模式: ${ping.agyMode}"
                            )
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            testConnectionState = ConnectionTestState.Failure(
                                err.message ?: "无法连接到后端"
                            )
                        )
                    }
                },
            )
        }
    }

    fun saveSettings(serverUrl: String, authToken: String) {
        viewModelScope.launch {
            settingsStore.saveConnection(serverUrl, authToken)
            val updated = settingsStore.settingsFlow.first()
            _uiState.update {
                it.copy(
                    settings = updated,
                    showSettings = !updated.isConfigured,
                    errorBanner = null,
                    testConnectionState = ConnectionTestState.Idle,
                )
            }
            if (updated.isConfigured) {
                val epoch = nextSessionEpoch()
                cancelStreamJob()
                syncJob = viewModelScope.launch {
                    bootstrapSession(preferredSessionId = updated.lastSessionId.ifBlank { null }, epoch = epoch)
                }
            }
        }
    }

    /** Called automatically when the Activity resumes after backgrounding or screen unlock. */
    fun onAppResumed() {
        if (!initialized) return
        val state = _uiState.value
        if (!state.settings.isConfigured || state.showSettings || state.isSending) return
        val epoch = sessionEpoch
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            refreshSessionsQuietly()
            if (epoch != sessionEpoch) return@launch
            val currentId = _uiState.value.currentSessionId
            if (currentId != null) {
                syncSessionFromServer(currentId, silent = true, epoch = epoch)
            } else {
                bootstrapSession(preferredSessionId = state.settings.lastSessionId.ifBlank { null }, epoch = epoch)
            }
        }
    }

    fun refreshNow() {
        val state = _uiState.value
        if (!state.settings.isConfigured) return
        val epoch = sessionEpoch
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            refreshSessionsQuietly()
            if (epoch != sessionEpoch) return@launch
            val id = _uiState.value.currentSessionId
            if (id != null) {
                syncSessionFromServer(id, silent = false, epoch = epoch)
            }
        }
    }

    private suspend fun bootstrapSession(preferredSessionId: String?, epoch: Long) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return

        _uiState.update { it.copy(isLoadingSessions = true, errorBanner = null) }
        val listResult = api.listSessions(settings.serverUrl, settings.authToken)
        if (epoch != sessionEpoch) return
        listResult.fold(
            onSuccess = { sessions ->
                _uiState.update { it.copy(sessions = sessions, isLoadingSessions = false) }
                val target = sessions.firstOrNull { it.id == preferredSessionId }
                    ?: sessions.firstOrNull()
                if (target != null) {
                    syncSessionFromServer(target.id, silent = false, epoch = epoch)
                } else {
                    _uiState.update {
                        it.copy(
                            currentSessionId = null,
                            currentSessionTitle = "新对话",
                            messages = emptyList(),
                            activeRun = null,
                            liveStatusLabel = null,
                        )
                    }
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        isLoadingSessions = false,
                        errorBanner = err.message ?: "无法加载会话列表",
                    )
                }
            },
        )
    }

    private suspend fun refreshSessionsQuietly() {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        api.listSessions(settings.serverUrl, settings.authToken).onSuccess { sessions ->
            _uiState.update { it.copy(sessions = sessions) }
        }
    }

    fun createNewSession() {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) {
            openSettings()
            return
        }
        val epoch = nextSessionEpoch()
        cancelStreamJob()
        syncJob = viewModelScope.launch {
            api.createSession(settings.serverUrl, settings.authToken).fold(
                onSuccess = { created ->
                    if (epoch != sessionEpoch) return@launch
                    settingsStore.saveLastSessionId(created.id)
                    _uiState.update { state ->
                        state.copy(
                            sessions = listOf(created) + state.sessions.filterNot { it.id == created.id },
                            currentSessionId = created.id,
                            currentSessionTitle = created.title,
                            messages = emptyList(),
                            activeRun = null,
                            liveStatusLabel = null,
                            isReconnecting = false,
                            errorBanner = null,
                        )
                    }
                },
                onFailure = { err ->
                    if (epoch != sessionEpoch) return@launch
                    _uiState.update { it.copy(errorBanner = err.message ?: "创建新对话失败") }
                },
            )
        }
    }

    fun selectSession(sessionId: String) {
        val epoch = nextSessionEpoch()
        val isSame = sessionId == _uiState.value.currentSessionId && _uiState.value.messages.isNotEmpty()
        if (!isSame) {
            cancelStreamJob()
        }
        syncJob = viewModelScope.launch {
            syncSessionFromServer(sessionId, silent = isSame, epoch = epoch)
        }
    }

    fun deleteSession(sessionId: String) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        viewModelScope.launch {
            api.deleteSession(settings.serverUrl, settings.authToken, sessionId).fold(
                onSuccess = {
                    val remaining = _uiState.value.sessions.filterNot { it.id == sessionId }
                    _uiState.update { it.copy(sessions = remaining) }
                    if (_uiState.value.currentSessionId == sessionId) {
                        val epoch = nextSessionEpoch()
                        cancelStreamJob()
                        val next = remaining.firstOrNull()
                        if (next != null) {
                            syncJob = viewModelScope.launch {
                                syncSessionFromServer(next.id, silent = false, epoch = epoch)
                            }
                        } else {
                            settingsStore.saveLastSessionId("")
                            _uiState.update {
                                it.copy(
                                    currentSessionId = null,
                                    currentSessionTitle = "新对话",
                                    messages = emptyList(),
                                    activeRun = null,
                                    liveStatusLabel = null,
                                )
                            }
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(errorBanner = err.message ?: "删除会话失败") }
                },
            )
        }
    }

    fun sendMessage(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        val settings = _uiState.value.settings
        if (!settings.isConfigured) {
            openSettings()
            return
        }
        if (_uiState.value.isSending || _uiState.value.activeRun != null) return

        val epoch = nextSessionEpoch()
        viewModelScope.launch {
            _uiState.update { it.copy(isSending = true, errorBanner = null) }

            val sessionId = _uiState.value.currentSessionId ?: run {
                val created = api.createSession(settings.serverUrl, settings.authToken)
                    .getOrElse { err ->
                        if (epoch == sessionEpoch) {
                            _uiState.update {
                                it.copy(
                                    isSending = false,
                                    errorBanner = err.message ?: "创建会话失败",
                                )
                            }
                        }
                        return@launch
                    }
                if (epoch != sessionEpoch) {
                    _uiState.update { it.copy(isSending = false) }
                    return@launch
                }
                settingsStore.saveLastSessionId(created.id)
                _uiState.update { state ->
                    state.copy(
                        currentSessionId = created.id,
                        currentSessionTitle = created.title,
                        sessions = listOf(created) + state.sessions.filterNot { it.id == created.id },
                    )
                }
                created.id
            }

            api.sendMessage(settings.serverUrl, settings.authToken, sessionId, prompt).fold(
                onSuccess = { response ->
                    if (epoch != sessionEpoch) {
                        _uiState.update { it.copy(isSending = false) }
                        return@launch
                    }
                    _uiState.update { state ->
                        val updatedMessages = (state.messages + response.userMessage + response.assistantMessage)
                            .distinctBy { it.id }
                        state.copy(
                            isSending = false,
                            messages = updatedMessages,
                            activeRun = response.run,
                            liveStatusLabel = "已提交到后端，正在启动 agy...",
                            isReconnecting = false,
                        )
                    }
                    refreshSessionsQuietly()
                    attachToRunStream(
                        sessionId = sessionId,
                        runId = response.run.id,
                        assistantMessageId = response.assistantMessage.id,
                        initialAfterSeq = response.run.lastSeq,
                        epoch = epoch,
                    )
                },
                onFailure = { err ->
                    if (epoch != sessionEpoch) {
                        _uiState.update { it.copy(isSending = false) }
                        return@launch
                    }
                    _uiState.update {
                        it.copy(
                            isSending = false,
                            errorBanner = err.message ?: "发送失败",
                        )
                    }
                    // If server returned 409 because a run is already active, resync automatically.
                    syncSessionFromServer(sessionId, silent = true, epoch = epoch)
                },
            )
        }
    }

    fun stopGeneration() {
        val settings = _uiState.value.settings
        val run = _uiState.value.activeRun ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(liveStatusLabel = "正在停止生成...") }
            api.cancelRun(settings.serverUrl, settings.authToken, run.id).onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "停止任务失败") }
            }
        }
    }

    private suspend fun syncSessionFromServer(sessionId: String, silent: Boolean, epoch: Long) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        if (!silent) {
            _uiState.update { it.copy(isLoadingSession = true, errorBanner = null) }
        }

        api.getSessionDetail(settings.serverUrl, settings.authToken, sessionId).fold(
            onSuccess = { detail ->
                if (epoch != sessionEpoch) return
                settingsStore.saveLastSessionId(detail.session.id)
                val activeRun = detail.activeRun?.takeIf { it.status == "running" }
                _uiState.update { state ->
                    state.copy(
                        currentSessionId = detail.session.id,
                        currentSessionTitle = detail.session.title,
                        messages = detail.messages.distinctBy { it.id },
                        activeRun = activeRun,
                        isLoadingSession = false,
                        isReconnecting = false,
                        liveStatusLabel = if (activeRun != null) "正在同步实时输出..." else null,
                        errorBanner = null,
                    )
                }

                if (activeRun != null) {
                    // Always re-attach from the authoritative DB last_seq snapshot so we never miss or duplicate tokens
                    attachToRunStream(
                        sessionId = detail.session.id,
                        runId = activeRun.id,
                        assistantMessageId = activeRun.assistantMessageId,
                        initialAfterSeq = activeRun.lastSeq,
                        epoch = epoch,
                    )
                } else {
                    cancelStreamJob()
                }
            },
            onFailure = { err ->
                if (epoch != sessionEpoch) return
                _uiState.update {
                    it.copy(
                        isLoadingSession = false,
                        errorBanner = err.message ?: "同步会话状态失败",
                    )
                }
            },
        )
    }

    private fun cancelStreamJob() {
        streamJob?.cancel()
        streamJob = null
        attachedRunId = null
    }

    private fun attachToRunStream(
        sessionId: String,
        runId: String,
        assistantMessageId: String,
        initialAfterSeq: Int,
        epoch: Long,
    ) {
        cancelStreamJob()
        attachedRunId = runId

        streamJob = viewModelScope.launch {
            var currentAfterSeq = initialAfterSeq
            var retryAttempt = 0
            val backoffMs = longArrayOf(1200L, 2500L, 4000L, 5000L)

            try {
                while (epoch == sessionEpoch) {
                    val settings = _uiState.value.settings
                    var shouldReconnect = false
                    var reachedTerminal = false

                    api.streamRun(
                        serverUrl = settings.serverUrl,
                        token = settings.authToken,
                        runId = runId,
                        afterSeq = currentAfterSeq,
                    ).collect { event ->
                        if (epoch != sessionEpoch) return@collect
                        when (event) {
                            is SseEvent.Delta -> {
                                if (event.seq <= currentAfterSeq && event.seq > 0) return@collect
                                if (event.seq > currentAfterSeq) currentAfterSeq = event.seq
                                retryAttempt = 0
                                _uiState.update { state ->
                                    state.copy(
                                        isReconnecting = false,
                                        liveStatusLabel = "生成中...",
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) {
                                                msg.copy(
                                                    content = msg.content + event.text,
                                                    status = "streaming",
                                                )
                                            } else {
                                                msg
                                            }
                                        },
                                        activeRun = state.activeRun?.copy(lastSeq = currentAfterSeq),
                                    )
                                }
                            }

                            is SseEvent.Status -> {
                                if (event.seq > currentAfterSeq) currentAfterSeq = event.seq
                                retryAttempt = 0
                                _uiState.update {
                                    it.copy(
                                        isReconnecting = false,
                                        liveStatusLabel = event.label.ifBlank { "处理中..." },
                                        activeRun = it.activeRun?.copy(lastSeq = currentAfterSeq),
                                    )
                                }
                            }

                            is SseEvent.Done -> {
                                reachedTerminal = true
                                _uiState.update { state ->
                                    state.copy(
                                        activeRun = null,
                                        isReconnecting = false,
                                        liveStatusLabel = null,
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) msg.copy(status = "done") else msg
                                        },
                                    )
                                }
                            }

                            is SseEvent.Cancelled -> {
                                reachedTerminal = true
                                _uiState.update { state ->
                                    state.copy(
                                        activeRun = null,
                                        isReconnecting = false,
                                        liveStatusLabel = null,
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) msg.copy(status = "cancelled") else msg
                                        },
                                    )
                                }
                            }

                            is SseEvent.Error -> {
                                reachedTerminal = true
                                _uiState.update { state ->
                                    state.copy(
                                        activeRun = null,
                                        isReconnecting = false,
                                        liveStatusLabel = null,
                                        errorBanner = event.message,
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) msg.copy(status = "error") else msg
                                        },
                                    )
                                }
                            }

                            is SseEvent.TransportFailure -> {
                                shouldReconnect = true
                            }
                        }
                    }

                    if (epoch != sessionEpoch) break

                    if (reachedTerminal) {
                        // Final silent sync ensures title, timestamps, and final content match SQLite 100%
                        refreshSessionsQuietly()
                        api.getSessionDetail(settings.serverUrl, settings.authToken, sessionId)
                            .onSuccess { detail ->
                                if (epoch == sessionEpoch && _uiState.value.currentSessionId == sessionId) {
                                    _uiState.update {
                                        it.copy(
                                            currentSessionTitle = detail.session.title,
                                            messages = detail.messages.distinctBy { m -> m.id },
                                            activeRun = detail.activeRun?.takeIf { r -> r.status == "running" },
                                        )
                                    }
                                }
                            }
                        break
                    }

                    if (!shouldReconnect || retryAttempt >= 12) {
                        _uiState.update {
                            it.copy(
                                isReconnecting = false,
                                liveStatusLabel = null,
                                errorBanner = "与后端的流式连接已断开，请点右上角刷新或重新打开会话同步最新结果。",
                            )
                        }
                        break
                    }

                    // Transient network interruption: wait, fetch authoritative snapshot, and resume from server's lastSeq
                    val waitMs = backoffMs[retryAttempt.coerceAtMost(backoffMs.lastIndex)]
                    retryAttempt++
                    _uiState.update {
                        it.copy(
                            isReconnecting = true,
                            liveStatusLabel = "连接中断，正在重连同步 ($retryAttempt)...",
                        )
                    }
                    delay(waitMs)
                    if (epoch != sessionEpoch) break

                    val snapResult = api.getSessionDetail(settings.serverUrl, settings.authToken, sessionId)
                    snapResult.onSuccess { detail ->
                        if (epoch != sessionEpoch || _uiState.value.currentSessionId != sessionId) return@launch
                        val stillRunning = detail.activeRun?.takeIf { it.id == runId && it.status == "running" }
                        _uiState.update {
                            it.copy(
                                currentSessionTitle = detail.session.title,
                                messages = detail.messages.distinctBy { m -> m.id },
                                activeRun = stillRunning,
                            )
                        }
                        if (stillRunning == null) {
                            // Task completed on Linux while phone was offline!
                            _uiState.update {
                                it.copy(
                                    isReconnecting = false,
                                    liveStatusLabel = null,
                                    errorBanner = null,
                                )
                            }
                            refreshSessionsQuietly()
                            return@launch
                        }
                        currentAfterSeq = stillRunning.lastSeq
                    }
                }
            } catch (_: CancellationException) {
                // Expected when switching sessions or cancelling stream
            } finally {
                if (attachedRunId == runId) {
                    attachedRunId = null
                }
            }
        }
    }

    override fun onCleared() {
        syncJob?.cancel()
        cancelStreamJob()
        super.onCleared()
    }

    class Factory(private val settingsStore: SettingsStore) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatViewModel(settingsStore = settingsStore) as T
        }
    }
}
