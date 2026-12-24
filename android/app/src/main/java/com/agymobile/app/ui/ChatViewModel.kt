package com.agymobile.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.agymobile.app.data.AgyApiClient
import com.agymobile.app.data.AppSettings
import com.agymobile.app.data.ArtifactItemDto
import com.agymobile.app.data.AttachmentDto
import com.agymobile.app.data.CommandItem
import com.agymobile.app.data.CreateSessionRequest
import com.agymobile.app.data.FileSearchItem
import com.agymobile.app.data.MessageDto
import com.agymobile.app.data.ModelOption
import com.agymobile.app.data.ProjectDto
import com.agymobile.app.data.QueuedMessageDto
import com.agymobile.app.data.RunDto
import com.agymobile.app.data.SendMessageRequest
import com.agymobile.app.data.ServerProfile
import com.agymobile.app.data.SessionSummary
import com.agymobile.app.data.SettingsStore
import com.agymobile.app.data.SseEvent
import com.agymobile.app.data.ToolCallSummary
import com.agymobile.app.data.UpdateSessionRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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

enum class FolderPickerTarget {
    NEW_PROJECT,
    SESSION_WORKDIR,
    SESSION_ADD_DIR,
}

data class ChatUiState(
    val settings: AppSettings = AppSettings(),
    val showSettings: Boolean = false,
    val projects: List<ProjectDto> = emptyList(),
    val defaultWorkdir: String = "",
    val sessions: List<SessionSummary> = emptyList(),
    val searchQuery: String = "",
    val activeFilter: SessionFilter = SessionFilter.ALL,
    val includeSubagents: Boolean = false,
    val currentSessionId: String? = null,
    val currentSessionTitle: String = "新对话",
    val currentAgyConversationId: String? = null,
    val currentWorkdir: String = "",
    val currentAddDirs: List<String> = emptyList(),
    val currentModel: String = "",
    val currentMode: String = "",
    val currentEffort: String = "",
    val currentSandbox: Boolean? = null,
    val currentPinned: Boolean = false,
    val currentSource: String = "mobile",
    val messages: List<MessageDto> = emptyList(),
    val activeRun: RunDto? = null,
    val isExternalRunning: Boolean = false,
    val queuedMessages: List<QueuedMessageDto> = emptyList(),
    val pendingAttachments: List<AttachmentDto> = emptyList(),
    val pendingAttachmentThumbnails: Map<String, ByteArray> = emptyMap(),
    val isUploadingAttachment: Boolean = false,
    val artifactsCount: Int = 0,
    val subagentsCount: Int = 0,
    val availableModels: List<ModelOption> = emptyList(),
    val serverDefaultModelId: String = "",
    val serverDefaultModelLabel: String = "",
    val serverDefaultMode: String = "auto",
    val availableCommands: List<CommandItem> = emptyList(),
    val fileSuggestions: List<FileSearchItem> = emptyList(),
    val isLoadingSessions: Boolean = false,
    val isLoadingSession: Boolean = false,
    val isSending: Boolean = false,
    val isReconnecting: Boolean = false,
    val liveStatusLabel: String? = null,
    val errorBanner: String? = null,
    val testConnectionState: ConnectionTestState = ConnectionTestState.Idle,
    val folderPicker: FolderPickerState = FolderPickerState(),
    val showModelPicker: Boolean = false,
    val showParamsSheet: Boolean = false,
    val auxiliary: AuxiliaryState = AuxiliaryState(),
    val usageEnv: UsageEnvState = UsageEnvState(),
)

class ChatViewModel(
    private val settingsStore: SettingsStore,
    private val api: AgyApiClient = AgyApiClient(),
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _completionEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val completionEvents: SharedFlow<String> = _completionEvents.asSharedFlow()

    private var streamJob: Job? = null
    private var syncJob: Job? = null
    private var searchJob: Job? = null
    private var mentionJob: Job? = null
    private var folderPickerTarget: FolderPickerTarget = FolderPickerTarget.SESSION_WORKDIR
    private var sessionEpoch: Long = 0L
    private var initialized = false
    private var hasSeenFirstResume = false
    private var lastBootstrapAtMs = 0L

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
                    bootstrapAll(preferredSessionId = initial.lastSessionId.ifBlank { null }, epoch = epoch)
                }
            }
        }
    }

    // --- Settings & Profiles ---

    fun openSettings() {
        _uiState.update { it.copy(showSettings = true, testConnectionState = ConnectionTestState.Idle) }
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
                    val syncSuffix = if (ping.remoteControlActive) {
                        val inst = ping.remoteControlInstance.ifBlank { "已连接" }
                        " · 网页端同步: $inst"
                    } else {
                        ""
                    }
                    _uiState.update {
                        it.copy(
                            testConnectionState = ConnectionTestState.Success(
                                "连接成功 (${elapsed}ms) · v${ping.version.ifBlank { "0.4" }} · 模式: ${ping.agyMode}$syncSuffix"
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

    fun saveSettings(serverUrl: String, authToken: String, profileName: String? = null) {
        viewModelScope.launch {
            settingsStore.saveConnection(serverUrl, authToken, profileName)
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
                    bootstrapAll(preferredSessionId = updated.lastSessionId.ifBlank { null }, epoch = epoch)
                }
            }
        }
    }

    fun selectServerProfile(profile: ServerProfile) {
        viewModelScope.launch {
            settingsStore.selectProfile(profile)
            val updated = settingsStore.settingsFlow.first()
            _uiState.update {
                it.copy(
                    settings = updated,
                    showSettings = false,
                    errorBanner = null,
                )
            }
            val epoch = nextSessionEpoch()
            cancelStreamJob()
            syncJob = viewModelScope.launch {
                bootstrapAll(preferredSessionId = null, epoch = epoch)
            }
        }
    }

    fun deleteServerProfile(profileId: String) {
        viewModelScope.launch {
            settingsStore.deleteProfile(profileId)
            val updated = settingsStore.settingsFlow.first()
            _uiState.update { it.copy(settings = updated) }
        }
    }

    fun saveAppearance(themeMode: String, fontScale: String, notifyOnComplete: Boolean) {
        viewModelScope.launch {
            settingsStore.saveAppearance(themeMode, fontScale, notifyOnComplete)
            val updated = settingsStore.settingsFlow.first()
            _uiState.update { it.copy(settings = updated) }
        }
    }

    // --- Lifecycle & Bootstrap ---

    fun onAppResumed() {
        if (!initialized) return
        // Skip the very first ON_RESUME fired right after init() so we never cancel cold bootstrapAll()!
        if (!hasSeenFirstResume) {
            hasSeenFirstResume = true
            if (System.currentTimeMillis() - lastBootstrapAtMs < 4000L) return
        }
        val state = _uiState.value
        if (!state.settings.isConfigured || state.showSettings || state.isSending) return
        val epoch = sessionEpoch
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            // Refresh sidebar in parallel without blocking active session resync
            launch { refreshSidebarQuietly() }
            if (epoch != sessionEpoch) return@launch
            val currentId = _uiState.value.currentSessionId
            if (currentId != null) {
                syncSessionFromServer(currentId, silent = true, epoch = epoch)
            } else {
                bootstrapAll(preferredSessionId = state.settings.lastSessionId.ifBlank { null }, epoch = epoch)
            }
        }
    }

    fun refreshNow() {
        val state = _uiState.value
        if (!state.settings.isConfigured) return
        val epoch = sessionEpoch
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            launch { refreshSidebarQuietly() }
            if (epoch != sessionEpoch) return@launch
            val id = _uiState.value.currentSessionId
            if (id != null) {
                syncSessionFromServer(id, silent = false, epoch = epoch)
            }
        }
    }

    private suspend fun bootstrapAll(preferredSessionId: String?, epoch: Long) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return

        lastBootstrapAtMs = System.currentTimeMillis()
        _uiState.update { it.copy(isLoadingSessions = true, errorBanner = null) }

        // 1. If we already know the last opened session, start loading it IMMEDIATELY in parallel
        //    so chat renders on first paint without waiting for projects/sessions/models!
        val prefId = preferredSessionId?.ifBlank { null }
        val optimisticLoadDeferred = if (prefId != null) {
            viewModelScope.async {
                syncSessionFromServer(prefId, silent = false, epoch = epoch)
            }
        } else {
            null
        }

        // 2. Load projects & sessions in parallel (non-blocking for chat!)
        viewModelScope.launch {
            api.listProjects(settings.serverUrl, settings.authToken).onSuccess { projResp ->
                _uiState.update {
                    it.copy(
                        projects = projResp.projects,
                        defaultWorkdir = projResp.defaultWorkdir,
                        currentWorkdir = it.currentWorkdir.ifBlank { projResp.defaultWorkdir },
                    )
                }
            }
        }

        val state = _uiState.value
        val listResult = api.listSessions(
            serverUrl = settings.serverUrl,
            token = settings.authToken,
            query = state.searchQuery.ifBlank { null },
            status = if (state.activeFilter == SessionFilter.RUNNING) "running" else null,
            pinnedOnly = state.activeFilter == SessionFilter.PINNED,
            includeSubagents = state.includeSubagents,
        )

        // 3. Defer non-critical metadata (models, commands, env) slightly so first screen render stays silky
        viewModelScope.launch {
            delay(250L)
            launch {
                api.getModelsInfo(settings.serverUrl, settings.authToken).onSuccess { resp ->
                    _uiState.update {
                        it.copy(
                            availableModels = resp.models,
                            serverDefaultModelId = resp.defaultModelId.ifBlank { it.serverDefaultModelId },
                            serverDefaultModelLabel = resp.defaultModelLabel.ifBlank { it.serverDefaultModelLabel },
                            serverDefaultMode = resp.defaultMode.ifBlank { it.serverDefaultMode },
                        )
                    }
                }
            }
            launch {
                api.getCommands(settings.serverUrl, settings.authToken).onSuccess { cmds ->
                    _uiState.update { it.copy(availableCommands = cmds) }
                }
            }
            launch {
                api.getEnvironment(settings.serverUrl, settings.authToken, refresh = false).onSuccess { env ->
                    _uiState.update {
                        it.copy(
                            usageEnv = it.usageEnv.copy(env = env),
                            serverDefaultModelId = env.defaultModelId.ifBlank { it.serverDefaultModelId },
                            serverDefaultModelLabel = env.defaultModel.ifBlank { it.serverDefaultModelLabel },
                            serverDefaultMode = env.defaultMode.ifBlank { it.serverDefaultMode },
                        )
                    }
                }
            }
        }

        if (epoch != sessionEpoch) return
        listResult.fold(
            onSuccess = { sessions ->
                _uiState.update { it.copy(sessions = sessions, isLoadingSessions = false) }
                optimisticLoadDeferred?.await()
                if (epoch != sessionEpoch) return
                // If no preferred session was loaded (or it failed / was deleted), open the top session
                val loadedId = _uiState.value.currentSessionId
                if (loadedId == null) {
                    val target = sessions.firstOrNull { it.id == prefId } ?: sessions.firstOrNull()
                    if (target != null) {
                        syncSessionFromServer(target.id, silent = false, epoch = epoch)
                    } else {
                        _uiState.update {
                            it.copy(
                                currentSessionId = null,
                                currentSessionTitle = "新对话",
                                currentAgyConversationId = null,
                                messages = emptyList(),
                                activeRun = null,
                                isExternalRunning = false,
                                queuedMessages = emptyList(),
                                liveStatusLabel = null,
                            )
                        }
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

    private suspend fun refreshSidebarQuietly() {
        val state = _uiState.value
        val settings = state.settings
        if (!settings.isConfigured) return

        api.listProjects(settings.serverUrl, settings.authToken).onSuccess { projResp ->
            _uiState.update {
                it.copy(
                    projects = projResp.projects,
                    defaultWorkdir = projResp.defaultWorkdir,
                    currentWorkdir = it.currentWorkdir.ifBlank { projResp.defaultWorkdir },
                )
            }
        }
        api.listSessions(
            serverUrl = settings.serverUrl,
            token = settings.authToken,
            query = state.searchQuery.ifBlank { null },
            status = if (state.activeFilter == SessionFilter.RUNNING) "running" else null,
            pinnedOnly = state.activeFilter == SessionFilter.PINNED,
            includeSubagents = state.includeSubagents,
        ).onSuccess { sessions ->
            _uiState.update { it.copy(sessions = sessions) }
        }
    }

    // --- Sidebar Search & Filters ---

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(220)
            refreshSidebarQuietly()
        }
    }

    fun onFilterChanged(filter: SessionFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
        viewModelScope.launch { refreshSidebarQuietly() }
    }

    fun onToggleSubagents() {
        _uiState.update { it.copy(includeSubagents = !it.includeSubagents) }
        viewModelScope.launch { refreshSidebarQuietly() }
    }

    // --- Folder Picker & Create Folder ---

    fun openFolderPicker(target: FolderPickerTarget, initialPath: String? = null) {
        folderPickerTarget = target
        val title = when (target) {
            FolderPickerTarget.NEW_PROJECT -> "选择或新建项目文件夹"
            FolderPickerTarget.SESSION_WORKDIR -> "指定运行目录 (cwd)"
            FolderPickerTarget.SESSION_ADD_DIR -> "选择附加挂载目录 (--add-dir)"
        }
        val confirm = when (target) {
            FolderPickerTarget.NEW_PROJECT -> "添加为项目并新建对话"
            FolderPickerTarget.SESSION_WORKDIR -> "设为运行目录"
            FolderPickerTarget.SESSION_ADD_DIR -> "挂载此目录"
        }
        _uiState.update {
            it.copy(
                folderPicker = FolderPickerState(
                    visible = true,
                    title = title,
                    confirmLabel = confirm,
                    isLoading = true,
                )
            )
        }
        val startPath = initialPath?.ifBlank { null }
            ?: _uiState.value.currentWorkdir.ifBlank { null }
            ?: _uiState.value.defaultWorkdir.ifBlank { null }
        navigateFolderPicker(startPath)
    }

    fun navigateFolderPicker(path: String?) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(folderPicker = it.folderPicker.copy(isLoading = true, error = null)) }
            api.listDirectory(settings.serverUrl, settings.authToken, path).fold(
                onSuccess = { listing ->
                    _uiState.update {
                        it.copy(folderPicker = it.folderPicker.copy(isLoading = false, listing = listing, error = null))
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(folderPicker = it.folderPicker.copy(isLoading = false, error = err.message ?: "无法读取目录"))
                    }
                },
            )
        }
    }

    fun createFolderInPicker(parentPath: String, folderName: String) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(folderPicker = it.folderPicker.copy(isLoading = true, error = null)) }
            api.createDirectory(settings.serverUrl, settings.authToken, parentPath, folderName).fold(
                onSuccess = { created ->
                    // Automatically enter the newly created folder
                    navigateFolderPicker(created.path)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(folderPicker = it.folderPicker.copy(isLoading = false, error = err.message ?: "创建文件夹失败"))
                    }
                },
            )
        }
    }

    fun confirmFolderSelection(selectedPath: String) {
        val settings = _uiState.value.settings
        _uiState.update { it.copy(folderPicker = it.folderPicker.copy(visible = false)) }
        when (folderPickerTarget) {
            FolderPickerTarget.NEW_PROJECT -> {
                viewModelScope.launch {
                    api.createProject(settings.serverUrl, settings.authToken, selectedPath)
                    refreshSidebarQuietly()
                    createNewSession(workdir = selectedPath)
                }
            }

            FolderPickerTarget.SESSION_WORKDIR -> {
                _uiState.update { it.copy(currentWorkdir = selectedPath) }
                val sid = _uiState.value.currentSessionId
                if (sid != null) {
                    viewModelScope.launch {
                        api.updateSession(
                            settings.serverUrl,
                            settings.authToken,
                            sid,
                            UpdateSessionRequest(workdir = selectedPath),
                        ).onSuccess { updated ->
                            _uiState.update { it.copy(currentSessionId = updated.id, currentWorkdir = updated.workdir) }
                            refreshSidebarQuietly()
                        }
                    }
                }
            }

            FolderPickerTarget.SESSION_ADD_DIR -> {
                val updatedList = (_uiState.value.currentAddDirs + selectedPath).distinct()
                _uiState.update { it.copy(currentAddDirs = updatedList) }
                val sid = _uiState.value.currentSessionId
                if (sid != null) {
                    viewModelScope.launch {
                        api.updateSession(
                            settings.serverUrl,
                            settings.authToken,
                            sid,
                            UpdateSessionRequest(addDirs = updatedList),
                        )
                    }
                }
            }
        }
    }

    fun dismissFolderPicker() {
        _uiState.update { it.copy(folderPicker = it.folderPicker.copy(visible = false)) }
    }

    fun removeAddDir(dir: String) {
        val updatedList = _uiState.value.currentAddDirs.filterNot { it == dir }
        _uiState.update { it.copy(currentAddDirs = updatedList) }
        val sid = _uiState.value.currentSessionId ?: return
        val settings = _uiState.value.settings
        viewModelScope.launch {
            api.updateSession(settings.serverUrl, settings.authToken, sid, UpdateSessionRequest(addDirs = updatedList))
        }
    }

    // --- Lightweight Model & Mode Picker Sheet ---

    fun openModelPicker() {
        _uiState.update { it.copy(showModelPicker = true) }
        val settings = _uiState.value.settings
        if (settings.isConfigured && _uiState.value.availableModels.isEmpty()) {
            viewModelScope.launch {
                api.getModelsInfo(settings.serverUrl, settings.authToken).onSuccess { resp ->
                    _uiState.update {
                        it.copy(
                            availableModels = resp.models,
                            serverDefaultModelId = resp.defaultModelId.ifBlank { it.serverDefaultModelId },
                            serverDefaultModelLabel = resp.defaultModelLabel.ifBlank { it.serverDefaultModelLabel },
                            serverDefaultMode = resp.defaultMode.ifBlank { it.serverDefaultMode },
                        )
                    }
                }
            }
        }
    }

    fun dismissModelPicker() {
        _uiState.update { it.copy(showModelPicker = false) }
    }

    fun selectModelQuick(modelId: String) {
        // Model IDs from `agy models` already encode their tier/effort, so clear legacy parallel effort
        _uiState.update { it.copy(currentModel = modelId, currentEffort = "") }
        val sid = _uiState.value.currentSessionId ?: return
        val settings = _uiState.value.settings
        viewModelScope.launch {
            api.updateSession(
                settings.serverUrl,
                settings.authToken,
                sid,
                UpdateSessionRequest(model = modelId, effort = ""),
            )
        }
    }

    fun selectModeQuick(mode: String) {
        _uiState.update { it.copy(currentMode = mode) }
        val sid = _uiState.value.currentSessionId ?: return
        val settings = _uiState.value.settings
        viewModelScope.launch {
            api.updateSession(
                settings.serverUrl,
                settings.authToken,
                sid,
                UpdateSessionRequest(mode = mode),
            )
        }
    }

    // --- Session Params Sheet ---

    fun openParamsSheet() {
        _uiState.update { it.copy(showParamsSheet = true) }
        val settings = _uiState.value.settings
        if (settings.isConfigured && _uiState.value.availableModels.isEmpty()) {
            viewModelScope.launch {
                api.getModelsInfo(settings.serverUrl, settings.authToken).onSuccess { resp ->
                    _uiState.update {
                        it.copy(
                            availableModels = resp.models,
                            serverDefaultModelId = resp.defaultModelId.ifBlank { it.serverDefaultModelId },
                            serverDefaultModelLabel = resp.defaultModelLabel.ifBlank { it.serverDefaultModelLabel },
                            serverDefaultMode = resp.defaultMode.ifBlank { it.serverDefaultMode },
                        )
                    }
                }
            }
        }
    }

    fun dismissParamsSheet() {
        _uiState.update { it.copy(showParamsSheet = false) }
    }

    fun applySessionParams(
        title: String,
        sandbox: Boolean?,
        pinned: Boolean,
    ) {
        _uiState.update {
            it.copy(
                currentSessionTitle = title.ifBlank { it.currentSessionTitle },
                currentSandbox = sandbox,
                currentPinned = pinned,
            )
        }
        val sid = _uiState.value.currentSessionId ?: return
        val settings = _uiState.value.settings
        viewModelScope.launch {
            api.updateSession(
                settings.serverUrl,
                settings.authToken,
                sid,
                UpdateSessionRequest(
                    title = title.ifBlank { null },
                    sandbox = sandbox,
                    pinned = pinned,
                ),
            ).onSuccess { updated ->
                _uiState.update {
                    it.copy(
                        currentSessionId = updated.id,
                        currentSessionTitle = updated.title,
                        currentPinned = updated.pinned,
                    )
                }
                refreshSidebarQuietly()
            }
        }
    }

    // --- Session Lifecycle ---

    fun createNewSession(workdir: String? = null) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) {
            openSettings()
            return
        }
        val targetWorkdir = workdir?.ifBlank { null }
            ?: _uiState.value.currentWorkdir.ifBlank { null }
            ?: _uiState.value.defaultWorkdir.ifBlank { null }
        val epoch = nextSessionEpoch()
        cancelStreamJob()
        syncJob = viewModelScope.launch {
            api.createSession(
                settings.serverUrl,
                settings.authToken,
                CreateSessionRequest(
                    workdir = targetWorkdir,
                    model = _uiState.value.currentModel.ifBlank { null },
                    effort = _uiState.value.currentEffort.ifBlank { null },
                    mode = _uiState.value.currentMode.ifBlank { null },
                    sandbox = _uiState.value.currentSandbox,
                ),
            ).fold(
                onSuccess = { created ->
                    if (epoch != sessionEpoch) return@launch
                    settingsStore.saveLastSessionId(created.id)
                    _uiState.update { state ->
                        state.copy(
                            sessions = listOf(created) + state.sessions.filterNot { it.id == created.id },
                            currentSessionId = created.id,
                            currentSessionTitle = created.title,
                            currentAgyConversationId = created.agyConversationId,
                            currentWorkdir = created.workdir,
                            currentAddDirs = created.addDirs,
                            currentPinned = created.pinned,
                            currentSource = created.source,
                            messages = emptyList(),
                            activeRun = null,
                            isExternalRunning = false,
                            queuedMessages = emptyList(),
                            artifactsCount = 0,
                            subagentsCount = 0,
                            liveStatusLabel = null,
                            isReconnecting = false,
                            errorBanner = null,
                        )
                    }
                    refreshSidebarQuietly()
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
            _uiState.update { it.copy(auxiliary = AuxiliaryState()) }
        }
        syncJob = viewModelScope.launch {
            syncSessionFromServer(sessionId, silent = isSame, epoch = epoch)
        }
    }

    fun renameSession(sessionId: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        viewModelScope.launch {
            api.updateSession(
                settings.serverUrl,
                settings.authToken,
                sessionId,
                UpdateSessionRequest(title = clean),
            ).onSuccess { updated ->
                refreshSidebarQuietly()
                if (_uiState.value.currentSessionId == sessionId || _uiState.value.currentSessionId == updated.id) {
                    _uiState.update { it.copy(currentSessionId = updated.id, currentSessionTitle = updated.title) }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "重命名失败") }
            }
        }
    }

    fun regenerateLastTurn() {
        val lastUserMsg = _uiState.value.messages.lastOrNull { it.role == "user" } ?: return
        sendMessage(
            rawPrompt = lastUserMsg.content,
            queueIfBusy = false,
            attachmentsOverride = lastUserMsg.attachments,
        )
    }

    fun togglePinSession(session: SessionSummary) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        viewModelScope.launch {
            api.updateSession(
                settings.serverUrl,
                settings.authToken,
                session.id,
                UpdateSessionRequest(pinned = !session.pinned),
            ).onSuccess {
                refreshSidebarQuietly()
                if (_uiState.value.currentSessionId == session.id) {
                    _uiState.update { it.copy(currentPinned = !session.pinned) }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message ?: "操作失败") }
            }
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
                                    currentAgyConversationId = null,
                                    messages = emptyList(),
                                    activeRun = null,
                                    isExternalRunning = false,
                                    queuedMessages = emptyList(),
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

    // --- Attachments & @ File Mention Search ---

    fun uploadAttachment(fileName: String, mimeType: String, bytes: ByteArray, thumbnailBytes: ByteArray? = null) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(isUploadingAttachment = true, errorBanner = null) }
            api.uploadFile(settings.serverUrl, settings.authToken, fileName, mimeType, bytes).fold(
                onSuccess = { att ->
                    _uiState.update {
                        val nextThumbs = if (thumbnailBytes != null && thumbnailBytes.isNotEmpty()) {
                            it.pendingAttachmentThumbnails + (att.path to thumbnailBytes)
                        } else {
                            it.pendingAttachmentThumbnails
                        }
                        it.copy(
                            isUploadingAttachment = false,
                            pendingAttachments = it.pendingAttachments + att,
                            pendingAttachmentThumbnails = nextThumbs,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isUploadingAttachment = false,
                            errorBanner = err.message ?: "附件上传失败",
                        )
                    }
                },
            )
        }
    }

    fun reportError(message: String) {
        _uiState.update { it.copy(errorBanner = message) }
    }

    fun removePendingAttachment(path: String) {
        _uiState.update {
            it.copy(
                pendingAttachments = it.pendingAttachments.filterNot { a -> a.path == path },
                pendingAttachmentThumbnails = it.pendingAttachmentThumbnails - path,
            )
        }
    }

    fun queryFileMentions(query: String) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        mentionJob?.cancel()
        mentionJob = viewModelScope.launch {
            delay(150)
            val wd = _uiState.value.currentWorkdir.ifBlank { _uiState.value.defaultWorkdir }
            api.searchFiles(settings.serverUrl, settings.authToken, wd.ifBlank { null }, query).onSuccess { items ->
                _uiState.update { it.copy(fileSuggestions = items) }
            }
        }
    }

    fun clearFileMentions() {
        mentionJob?.cancel()
        _uiState.update { it.copy(fileSuggestions = emptyList()) }
    }

    // --- Send, Queue & Cancel ---

    fun sendMessage(
        rawPrompt: String,
        queueIfBusy: Boolean = false,
        attachmentsOverride: List<AttachmentDto>? = null,
    ) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        val state = _uiState.value
        val settings = state.settings
        if (!settings.isConfigured) {
            openSettings()
            return
        }
        if (state.isSending) return
        val isBusy = state.activeRun != null
        if (isBusy && !queueIfBusy) return

        val usesDraftAttachments = attachmentsOverride == null
        val attachmentsToSend = attachmentsOverride ?: state.pendingAttachments
        val epoch = if (isBusy) sessionEpoch else nextSessionEpoch()

        viewModelScope.launch {
            _uiState.update { it.copy(isSending = true, errorBanner = null, fileSuggestions = emptyList()) }

            val sessionId = _uiState.value.currentSessionId ?: run {
                val created = api.createSession(
                    settings.serverUrl,
                    settings.authToken,
                    CreateSessionRequest(
                        workdir = _uiState.value.currentWorkdir.ifBlank { null },
                        model = _uiState.value.currentModel.ifBlank { null },
                        effort = _uiState.value.currentEffort.ifBlank { null },
                        mode = _uiState.value.currentMode.ifBlank { null },
                        sandbox = _uiState.value.currentSandbox,
                        addDirs = _uiState.value.currentAddDirs.ifEmpty { null },
                    ),
                ).getOrElse { err ->
                    if (epoch == sessionEpoch) {
                        _uiState.update { it.copy(isSending = false, errorBanner = err.message ?: "创建会话失败") }
                    }
                    return@launch
                }
                if (epoch != sessionEpoch) {
                    _uiState.update { it.copy(isSending = false) }
                    return@launch
                }
                settingsStore.saveLastSessionId(created.id)
                _uiState.update { st ->
                    st.copy(
                        currentSessionId = created.id,
                        currentSessionTitle = created.title,
                        currentWorkdir = created.workdir,
                        sessions = listOf(created) + st.sessions.filterNot { it.id == created.id },
                    )
                }
                created.id
            }

            val req = SendMessageRequest(
                content = prompt,
                attachments = attachmentsToSend,
                workdir = _uiState.value.currentWorkdir.ifBlank { null },
                model = _uiState.value.currentModel.ifBlank { null },
                effort = _uiState.value.currentEffort.ifBlank { null },
                mode = _uiState.value.currentMode.ifBlank { null },
                sandbox = _uiState.value.currentSandbox,
                addDirs = _uiState.value.currentAddDirs.ifEmpty { null },
                queueIfBusy = queueIfBusy,
            )

            api.sendMessage(settings.serverUrl, settings.authToken, sessionId, req).fold(
                onSuccess = { response ->
                    if (epoch != sessionEpoch) {
                        _uiState.update { it.copy(isSending = false) }
                        return@launch
                    }
                    if (response.queued && response.queuedMessage != null) {
                        _uiState.update { st ->
                            st.copy(
                                isSending = false,
                                pendingAttachments = if (usesDraftAttachments) emptyList() else st.pendingAttachments,
                                pendingAttachmentThumbnails = if (usesDraftAttachments) emptyMap() else st.pendingAttachmentThumbnails,
                                queuedMessages = st.queuedMessages + response.queuedMessage,
                            )
                        }
                        return@launch
                    }

                    val realSid = response.sessionId.ifBlank { sessionId }
                    settingsStore.saveLastSessionId(realSid)
                    val userMsg = response.userMessage
                    val asstMsg = response.assistantMessage
                    val run = response.run
                    _uiState.update { st ->
                        val appended = buildList {
                            addAll(st.messages)
                            if (userMsg != null) add(userMsg)
                            if (asstMsg != null) add(asstMsg)
                        }.distinctBy { it.id }
                        st.copy(
                            isSending = false,
                            currentSessionId = realSid,
                            currentSource = "mobile",
                            isExternalRunning = false,
                            pendingAttachments = if (usesDraftAttachments) emptyList() else st.pendingAttachments,
                            pendingAttachmentThumbnails = if (usesDraftAttachments) emptyMap() else st.pendingAttachmentThumbnails,
                            messages = appended,
                            activeRun = run,
                            liveStatusLabel = "已提交到后端，正在启动 agy...",
                            isReconnecting = false,
                        )
                    }
                    refreshSidebarQuietly()
                    if (run != null && asstMsg != null) {
                        attachToRunStream(
                            sessionId = realSid,
                            runId = run.id,
                            assistantMessageId = asstMsg.id,
                            initialAfterSeq = run.lastSeq,
                            epoch = epoch,
                        )
                    }
                },
                onFailure = { err ->
                    if (epoch != sessionEpoch) {
                        _uiState.update { it.copy(isSending = false) }
                        return@launch
                    }
                    _uiState.update { it.copy(isSending = false, errorBanner = err.message ?: "发送失败") }
                    syncSessionFromServer(sessionId, silent = true, epoch = epoch)
                },
            )
        }
    }

    fun removeQueuedMessage(queueId: String) {
        val sid = _uiState.value.currentSessionId ?: return
        val settings = _uiState.value.settings
        viewModelScope.launch {
            api.deleteQueuedMessage(settings.serverUrl, settings.authToken, sid, queueId).onSuccess {
                _uiState.update { it.copy(queuedMessages = it.queuedMessages.filterNot { q -> q.id == queueId }) }
            }
        }
    }

    fun sendQueuedMessageNow(queueId: String) {
        val sid = _uiState.value.currentSessionId ?: return
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        val epoch = sessionEpoch
        viewModelScope.launch {
            _uiState.update { it.copy(isSending = true, liveStatusLabel = "正在立即发送排队消息...", errorBanner = null) }
            api.sendQueuedMessageNow(settings.serverUrl, settings.authToken, sid, queueId).fold(
                onSuccess = { response ->
                    if (epoch != sessionEpoch) {
                        _uiState.update { it.copy(isSending = false) }
                        return@launch
                    }
                    val realSid = response.sessionId.ifBlank { sid }
                    val userMsg = response.userMessage
                    val asstMsg = response.assistantMessage
                    val run = response.run
                    _uiState.update { st ->
                        val appended = buildList {
                            addAll(st.messages)
                            if (userMsg != null) add(userMsg)
                            if (asstMsg != null) add(asstMsg)
                        }.distinctBy { it.id }
                        st.copy(
                            isSending = false,
                            queuedMessages = st.queuedMessages.filterNot { it.id == queueId },
                            messages = appended,
                            activeRun = run,
                            isExternalRunning = false,
                            liveStatusLabel = "已插队发送，正在启动 agy...",
                            isReconnecting = false,
                        )
                    }
                    refreshSidebarQuietly()
                    if (run != null && asstMsg != null) {
                        attachToRunStream(
                            sessionId = realSid,
                            runId = run.id,
                            assistantMessageId = asstMsg.id,
                            initialAfterSeq = run.lastSeq,
                            epoch = epoch,
                        )
                    }
                },
                onFailure = { err ->
                    if (epoch != sessionEpoch) {
                        _uiState.update { it.copy(isSending = false) }
                        return@launch
                    }
                    _uiState.update { it.copy(isSending = false, errorBanner = err.message ?: "立即发送失败") }
                    syncSessionFromServer(sid, silent = true, epoch = epoch)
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

    // --- Auxiliary Pane (Artifacts / Git Diff / Subagents) ---

    fun openAuxiliarySheet() {
        _uiState.update { it.copy(auxiliary = it.auxiliary.copy(visible = true, openedArtifact = null)) }
        refreshAuxiliaryData()
    }

    fun dismissAuxiliarySheet() {
        _uiState.update { it.copy(auxiliary = it.auxiliary.copy(visible = false, openedArtifact = null)) }
    }

    fun refreshAuxiliaryData() {
        val state = _uiState.value
        val settings = state.settings
        if (!settings.isConfigured) return
        val epoch = sessionEpoch
        val wd = state.currentWorkdir.ifBlank { state.defaultWorkdir }
        val convId = state.currentAgyConversationId

        _uiState.update {
            it.copy(
                auxiliary = it.auxiliary.copy(
                    isLoadingArtifacts = !convId.isNullOrBlank(),
                    isLoadingSubagents = !convId.isNullOrBlank(),
                    isLoadingDiff = true,
                    error = null,
                )
            )
        }

        // Fire all 3 fetches concurrently and update each tab independently so fast tabs render in <50ms!
        if (!convId.isNullOrBlank()) {
            viewModelScope.launch {
                val artifacts = api.listArtifacts(settings.serverUrl, settings.authToken, convId).getOrDefault(emptyList())
                if (epoch != sessionEpoch) return@launch
                _uiState.update {
                    it.copy(
                        artifactsCount = artifacts.size,
                        auxiliary = it.auxiliary.copy(
                            isLoadingArtifacts = false,
                            artifactsLoaded = true,
                            artifacts = artifacts,
                        ),
                    )
                }
            }
            viewModelScope.launch {
                val subagents = api.listSubagents(settings.serverUrl, settings.authToken, convId).getOrDefault(emptyList())
                if (epoch != sessionEpoch) return@launch
                _uiState.update {
                    it.copy(
                        subagentsCount = subagents.size,
                        auxiliary = it.auxiliary.copy(
                            isLoadingSubagents = false,
                            subagentsLoaded = true,
                            subagents = subagents,
                        ),
                    )
                }
            }
        } else {
            _uiState.update {
                it.copy(
                    artifactsCount = 0,
                    subagentsCount = 0,
                    auxiliary = it.auxiliary.copy(
                        isLoadingArtifacts = false,
                        isLoadingSubagents = false,
                        artifactsLoaded = true,
                        subagentsLoaded = true,
                        artifacts = emptyList(),
                        subagents = emptyList(),
                    ),
                )
            }
        }

        viewModelScope.launch {
            val gitDiff = api.getGitDiff(settings.serverUrl, settings.authToken, wd.ifBlank { null }).getOrNull()
            if (epoch != sessionEpoch) return@launch
            _uiState.update {
                it.copy(
                    auxiliary = it.auxiliary.copy(
                        isLoadingDiff = false,
                        gitDiff = gitDiff,
                    )
                )
            }
        }
    }

    fun openArtifact(item: ArtifactItemDto) {
        val convId = _uiState.value.currentAgyConversationId ?: return
        val settings = _uiState.value.settings
        viewModelScope.launch {
            _uiState.update { it.copy(auxiliary = it.auxiliary.copy(isOpeningArtifact = true)) }
            val opened = if (item.kind == "image") {
                api.getArtifactBytes(settings.serverUrl, settings.authToken, convId, item.relPath).fold(
                    onSuccess = { bytes -> OpenedArtifact(item = item, imageBytes = bytes) },
                    onFailure = { err -> OpenedArtifact(item = item, error = err.message ?: "无法加载图片") },
                )
            } else {
                api.getArtifactText(settings.serverUrl, settings.authToken, convId, item.relPath).fold(
                    onSuccess = { resp -> OpenedArtifact(item = item, textContent = resp.content) },
                    onFailure = { err -> OpenedArtifact(item = item, error = err.message ?: "无法读取文件") },
                )
            }
            _uiState.update {
                it.copy(auxiliary = it.auxiliary.copy(isOpeningArtifact = false, openedArtifact = opened))
            }
        }
    }

    fun closeOpenedArtifact() {
        _uiState.update { it.copy(auxiliary = it.auxiliary.copy(openedArtifact = null)) }
    }

    // --- Usage & Environment Sheet ---

    fun openUsageEnvSheet() {
        _uiState.update { it.copy(usageEnv = it.usageEnv.copy(visible = true)) }
        refreshUsageEnv(forceRefresh = false)
    }

    fun dismissUsageEnvSheet() {
        _uiState.update { it.copy(usageEnv = it.usageEnv.copy(visible = false)) }
    }

    fun refreshUsageEnv(forceRefresh: Boolean = true) {
        val settings = _uiState.value.settings
        if (!settings.isConfigured) return
        // Parallel SWR: show cached data immediately while refreshing usage & env independently
        _uiState.update {
            it.copy(
                usageEnv = it.usageEnv.copy(
                    isLoadingUsage = true,
                    isLoadingEnv = true,
                    error = null,
                )
            )
        }
        viewModelScope.launch {
            val usage = api.getUsage(settings.serverUrl, settings.authToken, refresh = forceRefresh).getOrNull()
            _uiState.update {
                it.copy(
                    usageEnv = it.usageEnv.copy(
                        isLoadingUsage = false,
                        usage = usage ?: it.usageEnv.usage,
                    )
                )
            }
        }
        viewModelScope.launch {
            val env = api.getEnvironment(settings.serverUrl, settings.authToken, refresh = forceRefresh).getOrNull()
            _uiState.update {
                it.copy(
                    usageEnv = it.usageEnv.copy(
                        isLoadingEnv = false,
                        env = env ?: it.usageEnv.env,
                    ),
                    serverDefaultModelId = env?.defaultModelId?.ifBlank { it.serverDefaultModelId } ?: it.serverDefaultModelId,
                    serverDefaultModelLabel = env?.defaultModel?.ifBlank { it.serverDefaultModelLabel } ?: it.serverDefaultModelLabel,
                    serverDefaultMode = env?.defaultMode?.ifBlank { it.serverDefaultMode } ?: it.serverDefaultMode,
                )
            }
        }
    }

    // --- Core Session Sync + SSE Streaming + External Desktop Live Watch ---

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
                val extRunning = detail.isExternalRunning && activeRun == null
                val convId = detail.session.agyConversationId

                _uiState.update { state ->
                    state.copy(
                        currentSessionId = detail.session.id,
                        currentSessionTitle = detail.session.title,
                        currentAgyConversationId = convId,
                        currentWorkdir = detail.session.workdir.ifBlank { state.defaultWorkdir },
                        currentAddDirs = detail.session.addDirs,
                        currentModel = detail.session.model,
                        currentMode = detail.session.mode,
                        currentEffort = detail.session.effort,
                        currentSandbox = detail.session.sandbox,
                        currentPinned = detail.session.pinned,
                        currentSource = detail.session.source,
                        messages = detail.messages.distinctBy { it.id },
                        activeRun = activeRun,
                        isExternalRunning = extRunning,
                        queuedMessages = detail.queuedMessages,
                        artifactsCount = detail.artifactsCount,
                        subagentsCount = detail.subagentsCount,
                        isLoadingSession = false,
                        isReconnecting = false,
                        liveStatusLabel = when {
                            activeRun != null -> "正在同步实时输出..."
                            extRunning -> "电脑端正在运行 · 实时同步中"
                            else -> null
                        },
                        errorBanner = null,
                    )
                }

                when {
                    activeRun != null -> attachToRunStream(
                        sessionId = detail.session.id,
                        runId = activeRun.id,
                        assistantMessageId = activeRun.assistantMessageId,
                        initialAfterSeq = activeRun.lastSeq,
                        epoch = epoch,
                    )

                    extRunning && !convId.isNullOrBlank() -> attachExternalWatcher(
                        sessionId = detail.session.id,
                        convId = convId,
                        epoch = epoch,
                    )

                    else -> cancelStreamJob()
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
    }

    private fun attachExternalWatcher(sessionId: String, convId: String, epoch: Long) {
        cancelStreamJob()
        streamJob = viewModelScope.launch {
            val settings = _uiState.value.settings
            try {
                api.watchExternalConversation(settings.serverUrl, settings.authToken, convId).collect { event ->
                    if (epoch != sessionEpoch) return@collect
                    when (event) {
                        is SseEvent.ExternalSnapshot -> {
                            val incoming = event.messages.distinctBy { it.id }
                            _uiState.update { st ->
                                val prevLast = st.messages.lastOrNull()
                                val nextLast = incoming.lastOrNull()
                                val unchanged = st.messages.size == incoming.size &&
                                    st.isExternalRunning == event.isExternalRunning &&
                                    prevLast?.id == nextLast?.id &&
                                    prevLast?.content?.length == nextLast?.content?.length &&
                                    prevLast?.thinking?.length == nextLast?.thinking?.length &&
                                    prevLast?.toolCalls?.size == nextLast?.toolCalls?.size
                                if (unchanged) {
                                    st
                                } else {
                                    st.copy(
                                        messages = incoming,
                                        isExternalRunning = event.isExternalRunning,
                                        liveStatusLabel = if (event.isExternalRunning) "电脑端正在运行 · 实时同步中" else null,
                                    )
                                }
                            }
                        }

                        is SseEvent.Done -> {
                            _uiState.update { st ->
                                st.copy(isExternalRunning = false, liveStatusLabel = null)
                            }
                            if (_uiState.value.settings.notifyOnComplete) {
                                _completionEvents.tryEmit("电脑端任务已完成: ${_uiState.value.currentSessionTitle}")
                            }
                            refreshSidebarQuietly()
                            syncSessionFromServer(sessionId, silent = true, epoch = epoch)
                        }

                        is SseEvent.TransportFailure -> {
                            delay(2500)
                            if (epoch == sessionEpoch) {
                                syncSessionFromServer(sessionId, silent = true, epoch = epoch)
                            }
                        }

                        else -> Unit
                    }
                }
            } catch (_: CancellationException) {
                // Expected when switching sessions
            }
        }
    }

    private fun attachToRunStream(
        sessionId: String,
        runId: String,
        assistantMessageId: String,
        initialAfterSeq: Int,
        epoch: Long,
    ) {
        cancelStreamJob()
        streamJob = viewModelScope.launch {
            var currentAfterSeq = initialAfterSeq
            var retryAttempt = 0
            val backoffMs = longArrayOf(1200L, 2500L, 4000L, 5000L)

            // Smooth adaptive stream pacer: decouples bursty SSE arrivals from 40fps UI rendering
            val deltaLock = Any()
            val pendingDelta = StringBuilder()
            var lastEventWasDelta = false

            fun enqueueDelta(chunk: String) {
                if (chunk.isEmpty()) return
                synchronized(deltaLock) {
                    pendingDelta.append(chunk)
                    lastEventWasDelta = true
                }
            }

            fun drainDeltaSlice(flushAll: Boolean = false): String {
                synchronized(deltaLock) {
                    val len = pendingDelta.length
                    if (len == 0) return ""
                    val take = if (flushAll) {
                        len
                    } else {
                        val raw = when {
                            len <= 16 -> minOf(len, 4)
                            len <= 80 -> maxOf(6, len / 4)
                            len <= 280 -> maxOf(18, len / 3)
                            else -> maxOf(64, len / 2)
                        }
                        // Never split a UTF-16 surrogate pair (emojis / CJK ext)
                        if (raw < len && Character.isHighSurrogate(pendingDelta[raw - 1])) {
                            raw + 1
                        } else {
                            raw
                        }
                    }
                    val slice = pendingDelta.substring(0, take)
                    pendingDelta.delete(0, take)
                    return slice
                }
            }

            fun clearPendingDelta() {
                synchronized(deltaLock) { pendingDelta.clear() }
            }

            fun appendToAssistant(slice: String, seqSnapshot: Int) {
                if (slice.isEmpty()) return
                val allowGeneratingLabel = synchronized(deltaLock) { lastEventWasDelta }
                _uiState.update { state ->
                    val nextLabel = if (!state.isReconnecting && allowGeneratingLabel) {
                        "生成中..."
                    } else {
                        state.liveStatusLabel
                    }
                    state.copy(
                        liveStatusLabel = nextLabel,
                        messages = state.messages.map { msg ->
                            if (msg.id == assistantMessageId) {
                                msg.copy(content = msg.content + slice, status = "streaming")
                            } else msg
                        },
                        activeRun = state.activeRun?.copy(lastSeq = seqSnapshot),
                    )
                }
            }

            val pacerJob = launch {
                while (epoch == sessionEpoch) {
                    val slice = drainDeltaSlice(flushAll = false)
                    if (slice.isNotEmpty()) {
                        appendToAssistant(slice, currentAfterSeq)
                    }
                    delay(24L)
                }
            }

            try {
                while (epoch == sessionEpoch) {
                    val settings = _uiState.value.settings
                    var shouldReconnect = false
                    var reachedTerminal = false
                    var finishedCleanly = false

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
                                enqueueDelta(event.text)
                            }

                            is SseEvent.Thinking -> {
                                if (event.seq <= currentAfterSeq && event.seq > 0) return@collect
                                if (event.seq > currentAfterSeq) currentAfterSeq = event.seq
                                retryAttempt = 0
                                synchronized(deltaLock) { lastEventWasDelta = false }
                                _uiState.update { state ->
                                    state.copy(
                                        isReconnecting = false,
                                        liveStatusLabel = "思考中...",
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) {
                                                msg.copy(thinking = msg.thinking + event.text, status = "streaming")
                                            } else msg
                                        },
                                        activeRun = state.activeRun?.copy(lastSeq = currentAfterSeq),
                                    )
                                }
                            }

                            is SseEvent.Tool -> {
                                if (event.seq <= currentAfterSeq && event.seq > 0) return@collect
                                if (event.seq > currentAfterSeq) currentAfterSeq = event.seq
                                retryAttempt = 0
                                synchronized(deltaLock) { lastEventWasDelta = false }
                                _uiState.update { state ->
                                    state.copy(
                                        isReconnecting = false,
                                        liveStatusLabel = event.label.ifBlank { "调用 ${event.name}" },
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) {
                                                val item = ToolCallSummary(
                                                    name = event.name,
                                                    summary = event.summary,
                                                    output = event.output,
                                                    stepIndex = event.stepIndex,
                                                )
                                                val matchIdx = if (item.stepIndex != null) {
                                                    msg.toolCalls.indexOfLast { it.stepIndex == item.stepIndex }
                                                } else {
                                                    val lastIdx = msg.toolCalls.lastIndex
                                                    if (
                                                        lastIdx >= 0 &&
                                                        msg.toolCalls[lastIdx].stepIndex == null &&
                                                        msg.toolCalls[lastIdx].name == item.name &&
                                                        msg.toolCalls[lastIdx].summary == item.summary
                                                    ) lastIdx else -1
                                                }
                                                val nextTools = if (matchIdx >= 0) {
                                                    val existing = msg.toolCalls[matchIdx]
                                                    val merged = existing.copy(
                                                        summary = item.summary.ifBlank { existing.summary },
                                                        output = item.output.ifBlank { existing.output },
                                                    )
                                                    msg.toolCalls.toMutableList().apply { this[matchIdx] = merged }
                                                } else {
                                                    msg.toolCalls + item
                                                }
                                                msg.copy(toolCalls = nextTools, status = "streaming")
                                            } else msg
                                        },
                                        activeRun = state.activeRun?.copy(lastSeq = currentAfterSeq),
                                    )
                                }
                            }

                            is SseEvent.Status -> {
                                if (event.seq > currentAfterSeq) currentAfterSeq = event.seq
                                retryAttempt = 0
                                synchronized(deltaLock) { lastEventWasDelta = false }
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
                                finishedCleanly = true
                                val remaining = drainDeltaSlice(flushAll = true)
                                _uiState.update { state ->
                                    state.copy(
                                        activeRun = null,
                                        isReconnecting = false,
                                        liveStatusLabel = null,
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) {
                                                msg.copy(content = msg.content + remaining, status = "done")
                                            } else msg
                                        },
                                    )
                                }
                            }

                            is SseEvent.Cancelled -> {
                                reachedTerminal = true
                                val remaining = drainDeltaSlice(flushAll = true)
                                _uiState.update { state ->
                                    state.copy(
                                        activeRun = null,
                                        isReconnecting = false,
                                        liveStatusLabel = null,
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) {
                                                msg.copy(content = msg.content + remaining, status = "cancelled")
                                            } else msg
                                        },
                                    )
                                }
                            }

                            is SseEvent.Error -> {
                                reachedTerminal = true
                                val remaining = drainDeltaSlice(flushAll = true)
                                _uiState.update { state ->
                                    state.copy(
                                        activeRun = null,
                                        isReconnecting = false,
                                        liveStatusLabel = null,
                                        errorBanner = event.message,
                                        messages = state.messages.map { msg ->
                                            if (msg.id == assistantMessageId) {
                                                msg.copy(content = msg.content + remaining, status = "error")
                                            } else msg
                                        },
                                    )
                                }
                            }

                            is SseEvent.TransportFailure -> {
                                shouldReconnect = true
                            }

                            is SseEvent.ExternalSnapshot -> Unit
                        }
                    }

                    if (epoch != sessionEpoch) break

                    if (reachedTerminal) {
                        pacerJob.cancel()
                        if (finishedCleanly && _uiState.value.settings.notifyOnComplete) {
                            _completionEvents.tryEmit("回复已完成: ${_uiState.value.currentSessionTitle}")
                        }
                        refreshSidebarQuietly()
                        // Brief pause lets backend pop and start any queued follow-up message
                        delay(200)
                        if (epoch == sessionEpoch) {
                            syncSessionFromServer(sessionId, silent = true, epoch = epoch)
                        }
                        break
                    }

                    if (!shouldReconnect || retryAttempt >= 12) {
                        val remaining = drainDeltaSlice(flushAll = true)
                        if (remaining.isNotEmpty()) appendToAssistant(remaining, currentAfterSeq)
                        _uiState.update {
                            it.copy(
                                isReconnecting = false,
                                liveStatusLabel = null,
                                errorBanner = "与后端的流式连接已断开，请点右上角刷新同步最新结果。",
                            )
                        }
                        break
                    }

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
                        // Server snapshot is authoritative up to activeNow.lastSeq, so clear stale local buffer
                        clearPendingDelta()
                        val activeNow = detail.activeRun?.takeIf { it.status == "running" }
                        _uiState.update {
                            it.copy(
                                currentSessionTitle = detail.session.title,
                                messages = detail.messages.distinctBy { m -> m.id },
                                activeRun = activeNow,
                                queuedMessages = detail.queuedMessages,
                            )
                        }
                        if (activeNow == null) {
                            _uiState.update {
                                it.copy(isReconnecting = false, liveStatusLabel = null, errorBanner = null)
                            }
                            refreshSidebarQuietly()
                            return@launch
                        }
                        if (activeNow.id != runId) {
                            // A queued follow-up run started while disconnected; seamlessly attach to it!
                            attachToRunStream(
                                sessionId = sessionId,
                                runId = activeNow.id,
                                assistantMessageId = activeNow.assistantMessageId,
                                initialAfterSeq = activeNow.lastSeq,
                                epoch = epoch,
                            )
                            return@launch
                        }
                        currentAfterSeq = activeNow.lastSeq
                    }
                }
            } catch (_: CancellationException) {
                // Expected when switching sessions
            } finally {
                pacerJob.cancel()
            }
        }
    }

    override fun onCleared() {
        syncJob?.cancel()
        searchJob?.cancel()
        mentionJob?.cancel()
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
