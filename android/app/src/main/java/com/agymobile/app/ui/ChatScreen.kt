package com.agymobile.app.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.agymobile.app.data.AttachmentDto
import com.agymobile.app.data.CommandItem
import com.agymobile.app.data.FileSearchItem
import com.agymobile.app.data.MessageDto
import com.agymobile.app.data.QueuedMessageDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    uiState: ChatUiState,
    vm: ChatViewModel,
) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.onAppResumed()
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    var inputText by rememberSaveable { mutableStateOf("") }

    // File / Image attachment picker with strict 25 MiB memory-safe streaming cap
    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val maxBytes = 25 * 1024 * 1024
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val cr = context.contentResolver
                        var name = "attachment"
                        var reportedSize = -1L
                        cr.query(
                            uri,
                            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                            null,
                            null,
                            null,
                        )?.use { c ->
                            if (c.moveToFirst()) {
                                name = c.getString(0) ?: name
                                if (!c.isNull(1)) reportedSize = c.getLong(1)
                            }
                        }
                        if (reportedSize > maxBytes) {
                            throw IllegalArgumentException("附件超过 25MB 大小限制")
                        }
                        val mime = cr.getType(uri) ?: "application/octet-stream"
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        var total = 0
                        cr.openInputStream(uri)?.use { input ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                total += read
                                if (total > maxBytes) {
                                    throw IllegalArgumentException("附件超过 25MB 大小限制")
                                }
                                out.write(buf, 0, read)
                            }
                        }
                        Triple(name, mime, out.toByteArray())
                    }
                }
                result.fold(
                    onSuccess = { (name, mime, bytes) ->
                        if (bytes.isNotEmpty()) vm.uploadAttachment(name, mime, bytes)
                    },
                    onFailure = { err ->
                        vm.reportError(err.message ?: "读取附件失败")
                    },
                )
            }
        }
    }

    // Detect active `/` slash command or `@` file mention at the tail of inputText
    val activeSlashToken = remember(inputText) {
        val lastToken = inputText.substringAfterLast(' ').substringAfterLast('\n')
        if (lastToken.startsWith("/") && !lastToken.contains(" ")) lastToken else null
    }
    val activeMentionQuery = remember(inputText) {
        val lastToken = inputText.substringAfterLast(' ').substringAfterLast('\n')
        if (lastToken.startsWith("@") && !lastToken.contains(" ")) lastToken.removePrefix("@") else null
    }

    LaunchedEffect(activeMentionQuery) {
        if (activeMentionQuery != null) {
            vm.queryFileMentions(activeMentionQuery)
        } else {
            vm.clearFileMentions()
        }
    }

    val matchingCommands = remember(activeSlashToken, uiState.availableCommands) {
        if (activeSlashToken == null) emptyList()
        else uiState.availableCommands.filter {
            it.name.contains(activeSlashToken, ignoreCase = true) ||
                it.description.contains(activeSlashToken.removePrefix("/"), ignoreCase = true)
        }.take(8)
    }

    val isNearBottom by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    val lastMessageLen = uiState.messages.lastOrNull()?.let { it.content.length + it.thinking.length } ?: 0
    LaunchedEffect(uiState.messages.size, lastMessageLen) {
        if (uiState.messages.isNotEmpty() && isNearBottom) {
            listState.scrollToItem(uiState.messages.lastIndex)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            SessionDrawerContent(
                projects = uiState.projects,
                sessions = uiState.sessions,
                currentSessionId = uiState.currentSessionId,
                searchQuery = uiState.searchQuery,
                activeFilter = uiState.activeFilter,
                includeSubagents = uiState.includeSubagents,
                serverUrl = uiState.settings.serverUrl,
                onSearchChange = vm::onSearchQueryChanged,
                onFilterChange = vm::onFilterChanged,
                onToggleSubagents = vm::onToggleSubagents,
                onNewSessionInProject = { wd ->
                    scope.launch { drawerState.close() }
                    vm.createNewSession(workdir = wd)
                },
                onAddProjectFolder = {
                    scope.launch { drawerState.close() }
                    vm.openFolderPicker(FolderPickerTarget.NEW_PROJECT)
                },
                onSelectSession = { id ->
                    scope.launch { drawerState.close() }
                    vm.selectSession(id)
                },
                onDeleteSession = vm::deleteSession,
                onTogglePin = vm::togglePinSession,
                onOpenUsageEnv = {
                    scope.launch { drawerState.close() }
                    vm.openUsageEnvSheet()
                },
                onOpenSettings = {
                    scope.launch { drawerState.close() }
                    vm.openSettings()
                },
            )
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column(
                            modifier = Modifier.clickable { vm.openParamsSheet() },
                        ) {
                            Text(
                                text = uiState.currentSessionTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                            val sub = uiState.liveStatusLabel
                                ?: uiState.currentWorkdir.substringAfterLast('/').ifBlank { uiState.currentWorkdir }
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when {
                                        uiState.isReconnecting -> MaterialTheme.colorScheme.error
                                        uiState.liveStatusLabel != null -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "打开项目与会话")
                        }
                    },
                    actions = {
                        val auxBadge = uiState.artifactsCount + uiState.subagentsCount
                        IconButton(onClick = vm::openAuxiliarySheet) {
                            if (auxBadge > 0) {
                                BadgedBox(badge = { Badge { Text("$auxBadge") } }) {
                                    Icon(Icons.Default.Layers, contentDescription = "产物与变更面板")
                                }
                            } else {
                                Icon(Icons.Default.Layers, contentDescription = "产物与变更面板")
                            }
                        }
                        IconButton(onClick = vm::openParamsSheet) {
                            Icon(Icons.Default.Tune, contentDescription = "模型与路径参数")
                        }
                        IconButton(onClick = vm::refreshNow) {
                            Icon(Icons.Default.Refresh, contentDescription = "同步最新状态")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            },
            containerColor = MaterialTheme.colorScheme.background,
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                if (uiState.isExternalRunning) {
                    Surface(
                        color = Color(0xFF22C55E).copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF22C55E)),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "此会话正在电脑端运行，已开启实时围观同步；完成后可直接在手机接管续聊。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                if (uiState.errorBanner != null) {
                    ErrorBanner(message = uiState.errorBanner, onDismiss = vm::dismissError)
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    when {
                        uiState.isLoadingSession && uiState.messages.isEmpty() -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }

                        uiState.messages.isEmpty() -> {
                            EmptyChatState(
                                workdir = uiState.currentWorkdir,
                                onPickDir = { vm.openFolderPicker(FolderPickerTarget.SESSION_WORKDIR) },
                                onPickPrompt = { sample -> vm.sendMessage(sample) },
                            )
                        }

                        else -> {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                items(uiState.messages, key = { it.id }) { message ->
                                    MessageItem(
                                        message = message,
                                        isActiveStreaming = uiState.activeRun?.assistantMessageId == message.id,
                                    )
                                }
                            }
                        }
                    }

                    if (uiState.messages.isNotEmpty() && !isNearBottom) {
                        SmallFloatingActionButton(
                            onClick = { scope.launch { listState.animateScrollToItem(uiState.messages.lastIndex) } },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(14.dp),
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "滚动到底部")
                        }
                    }
                }

                // Floating Slash Command autocomplete
                if (matchingCommands.isNotEmpty()) {
                    CommandSuggestionPopup(
                        commands = matchingCommands,
                        onSelect = { cmd ->
                            val idx = inputText.lastIndexOf('/')
                            inputText = if (idx >= 0) inputText.substring(0, idx) + cmd.name + " " else "${cmd.name} "
                        },
                    )
                }

                // Floating @ File Mention autocomplete
                if (activeMentionQuery != null && uiState.fileSuggestions.isNotEmpty()) {
                    FileMentionPopup(
                        files = uiState.fileSuggestions,
                        onSelect = { file ->
                            val idx = inputText.lastIndexOf('@')
                            inputText = if (idx >= 0) {
                                inputText.substring(0, idx) + "@${file.relPath} "
                            } else {
                                "$inputText@${file.relPath} "
                            }
                            vm.clearFileMentions()
                        },
                    )
                }

                // Queued follow-up messages strip
                if (uiState.queuedMessages.isNotEmpty()) {
                    QueuedMessagesStrip(
                        queued = uiState.queuedMessages,
                        onRemove = vm::removeQueuedMessage,
                    )
                }

                // Pending uploaded attachments strip
                if (uiState.pendingAttachments.isNotEmpty() || uiState.isUploadingAttachment) {
                    PendingAttachmentsStrip(
                        attachments = uiState.pendingAttachments,
                        isUploading = uiState.isUploadingAttachment,
                        onRemove = vm::removePendingAttachment,
                    )
                }

                // Compact web-like param strip above composer
                QuickParamStrip(
                    workdir = uiState.currentWorkdir,
                    model = uiState.currentModel,
                    availableModels = uiState.availableModels,
                    mode = uiState.currentMode,
                    effort = uiState.currentEffort,
                    onPickWorkdir = { vm.openFolderPicker(FolderPickerTarget.SESSION_WORKDIR) },
                    onOpenParams = vm::openParamsSheet,
                )

                ComposerBar(
                    text = inputText,
                    onTextChange = { inputText = it },
                    isGenerating = uiState.activeRun != null || uiState.isSending,
                    onAttach = { docPicker.launch(arrayOf("*/*")) },
                    onSend = {
                        val toSend = inputText
                        inputText = ""
                        vm.sendMessage(toSend, queueIfBusy = false)
                    },
                    onQueue = {
                        val toSend = inputText
                        inputText = ""
                        vm.sendMessage(toSend, queueIfBusy = true)
                    },
                    onStop = vm::stopGeneration,
                )
            }
        }
    }

    // Dialogs & Bottom Sheets
    FolderPickerDialog(
        state = uiState.folderPicker,
        onNavigate = vm::navigateFolderPicker,
        onCreateFolder = vm::createFolderInPicker,
        onSelect = vm::confirmFolderSelection,
        onDismiss = vm::dismissFolderPicker,
    )

    SessionParamsSheet(
        visible = uiState.showParamsSheet,
        title = uiState.currentSessionTitle,
        workdir = uiState.currentWorkdir,
        addDirs = uiState.currentAddDirs,
        selectedModel = uiState.currentModel,
        selectedMode = uiState.currentMode,
        selectedEffort = uiState.currentEffort,
        sandbox = uiState.currentSandbox,
        pinned = uiState.currentPinned,
        hasActiveSession = uiState.currentSessionId != null,
        availableModels = uiState.availableModels,
        onPickWorkdir = {
            vm.dismissParamsSheet()
            vm.openFolderPicker(FolderPickerTarget.SESSION_WORKDIR)
        },
        onPickAddDir = {
            vm.dismissParamsSheet()
            vm.openFolderPicker(FolderPickerTarget.SESSION_ADD_DIR)
        },
        onRemoveAddDir = vm::removeAddDir,
        onApply = vm::applySessionParams,
        onDismiss = vm::dismissParamsSheet,
    )

    AuxiliarySheet(
        state = uiState.auxiliary,
        onRefresh = vm::refreshAuxiliaryData,
        onOpenArtifact = vm::openArtifact,
        onCloseArtifact = vm::closeOpenedArtifact,
        onSelectSubagent = vm::selectSession,
        onDismiss = vm::dismissAuxiliarySheet,
    )

    UsageAndEnvSheet(
        state = uiState.usageEnv,
        onRefresh = { vm.refreshUsageEnv(forceRefresh = true) },
        onDismiss = vm::dismissUsageEnvSheet,
    )
}

@Composable
private fun QuickParamStrip(
    workdir: String,
    model: String,
    availableModels: List<com.agymobile.app.data.ModelOption>,
    mode: String,
    effort: String,
    onPickWorkdir: () -> Unit,
    onOpenParams: () -> Unit,
) {
    val dirLabel = workdir.substringAfterLast('/').ifBlank { "默认目录" }
    val modelLabel = availableModels.firstOrNull { it.id == model }?.label
        ?: model.ifBlank { "默认模型" }
    val modeLabel = mode.ifBlank { "auto" }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AssistChip(
            onClick = onPickWorkdir,
            leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(14.dp)) },
            label = { Text(dirLabel, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
        )
        AssistChip(
            onClick = onOpenParams,
            label = { Text(modelLabel, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
        )
        AssistChip(
            onClick = onOpenParams,
            label = {
                val txt = if (effort.isNotBlank()) "$modeLabel · $effort" else modeLabel
                Text(txt, maxLines = 1, style = MaterialTheme.typography.labelSmall)
            },
        )
    }
}

@Composable
private fun CommandSuggestionPopup(
    commands: List<CommandItem>,
    onSelect: (CommandItem) -> Unit,
) {
    Surface(
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .heightIn(max = 200.dp),
    ) {
        LazyColumn {
            items(commands, key = { it.name }) { cmd ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(cmd) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = cmd.name,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = cmd.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
            }
        }
    }
}

@Composable
private fun FileMentionPopup(
    files: List<FileSearchItem>,
    onSelect: (FileSearchItem) -> Unit,
) {
    Surface(
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .heightIn(max = 200.dp),
    ) {
        LazyColumn {
            items(files, key = { it.path }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(item) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (item.isDir) Icons.Default.Folder else Icons.Default.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = item.relPath,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
            }
        }
    }
}

@Composable
private fun QueuedMessagesStrip(
    queued: List<QueuedMessageDto>,
    onRemove: (String) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "待发送队列 (${queued.size})",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
            )
            queued.forEach { q ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = q.content,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onRemove(q.id) }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "取消排队", modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingAttachmentsStrip(
    attachments: List<AttachmentDto>,
    isUploading: Boolean,
    onRemove: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isUploading) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("上传附件中...", style = MaterialTheme.typography.labelSmall)
        }
        attachments.forEach { att ->
            InputChip(
                selected = false,
                onClick = { onRemove(att.path) },
                label = { Text(att.name, maxLines = 1) },
                trailingIcon = { Icon(Icons.Default.Close, contentDescription = "移除", modifier = Modifier.size(14.dp)) },
            )
        }
    }
}

@Composable
private fun MessageItem(
    message: MessageDto,
    isActiveStreaming: Boolean,
) {
    if (message.role == "user") {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.widthIn(max = 310.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    if (message.attachments.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            message.attachments.forEach { att ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                ) {
                                    Text(
                                        text = "📎 ${att.name}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    } else {
        val clipboard = LocalClipboardManager.current
        var copiedAll by remember { mutableStateOf(false) }
        var stepsExpanded by remember(message.id) { mutableStateOf(false) }

        LaunchedEffect(copiedAll) {
            if (copiedAll) {
                delay(1500)
                copiedAll = false
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "A",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Antigravity",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (message.status == "cancelled") {
                    Spacer(Modifier.width(8.dp))
                    Text("已中断", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (message.status == "error") {
                    Spacer(Modifier.width(8.dp))
                    Text("执行出错", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.weight(1f))
                if (message.content.isNotBlank() && !isActiveStreaming) {
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(message.content))
                            copiedAll = true
                        },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = if (copiedAll) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = "复制整条回复",
                            tint = if (copiedAll) Color(0xFF22C55E) else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Collapsible Thinking & Tool Calls card (mirrors Antigravity Web!)
            if (message.thinking.isNotBlank() || message.toolCalls.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clickable { stepsExpanded = !stepsExpanded },
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (message.toolCalls.isNotEmpty()) Icons.Default.Build else Icons.Default.Psychology,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            val summaryText = buildString {
                                if (message.thinking.isNotBlank()) append("思考过程")
                                if (message.thinking.isNotBlank() && message.toolCalls.isNotEmpty()) append(" · ")
                                if (message.toolCalls.isNotEmpty()) append("${message.toolCalls.size} 次工具调用")
                            }
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = if (stepsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }

                        if (stepsExpanded) {
                            Spacer(Modifier.height(6.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                            Spacer(Modifier.height(6.dp))
                            if (message.thinking.isNotBlank()) {
                                Text(
                                    text = message.thinking,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (message.toolCalls.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                message.toolCalls.forEach { tc ->
                                    Text(
                                        text = "▸ ${tc.name}${if (tc.summary.isNotBlank()) ": ${tc.summary}" else ""}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (message.content.isBlank() && isActiveStreaming) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 6.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "正在思考...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                MarkdownText(
                    markdown = message.content,
                    isStreaming = isActiveStreaming,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun EmptyChatState(
    workdir: String,
    onPickDir: () -> Unit,
    onPickPrompt: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "有什么可以帮你？",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "支持接管电脑已有/运行中会话、按 Project 分组、在线新建目录、切换模型与查看产物。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        AssistChip(
            onClick = onPickDir,
            leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp)) },
            label = {
                Text(
                    text = "当前目录: ${workdir.ifBlank { "默认" }} (点此切换/新建)",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        )
        Spacer(Modifier.height(14.dp))
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            listOf(
                "帮我检查当前服务器磁盘与负载情况",
                "总结当前目录下的项目结构和最近提交",
                "/plan 帮我规划一个新功能模块",
            ).forEach { prompt ->
                AssistChip(
                    onClick = { onPickPrompt(prompt) },
                    label = { Text(prompt, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Close, contentDescription = "关闭提示", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun ComposerBar(
    text: String,
    onTextChange: (String) -> Unit,
    isGenerating: Boolean,
    onAttach: () -> Unit,
    onSend: () -> Unit,
    onQueue: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            IconButton(onClick = onAttach, modifier = Modifier.size(42.dp)) {
                Icon(Icons.Default.AttachFile, contentDescription = "添加附件")
            }

            TextField(
                value = text,
                onValueChange = onTextChange,
                placeholder = {
                    Text(if (isGenerating) "输入追问可加入队列，或 / 命令、@ 文件..." else "发送消息给 agy... (/ 命令 · @ 文件)")
                },
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(24.dp)),
                maxLines = 6,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            Spacer(Modifier.width(6.dp))

            if (isGenerating) {
                if (text.isNotBlank()) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(44.dp)
                            .clickable(onClick = onQueue),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = "加入队列",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .size(44.dp)
                        .clickable(onClick = onStop),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Stop,
                            contentDescription = "停止生成",
                            tint = MaterialTheme.colorScheme.background,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else {
                val canSend = text.isNotBlank()
                Surface(
                    shape = CircleShape,
                    color = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .size(44.dp)
                        .clickable(enabled = canSend, onClick = onSend),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "发送",
                            tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}
