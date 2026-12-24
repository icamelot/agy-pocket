package com.agymobile.app.ui

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.agymobile.app.R
import com.agymobile.app.data.AttachmentDto
import com.agymobile.app.data.CommandItem
import com.agymobile.app.data.FileSearchItem
import com.agymobile.app.data.MessageDto
import com.agymobile.app.data.MessageUsage
import com.agymobile.app.data.QueuedMessageDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale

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
    val haptic = LocalHapticFeedback.current
    var inputText by rememberSaveable { mutableStateOf("") }
    var showAttachMenu by remember { mutableStateOf(false) }

    fun handlePickedUri(uri: Uri?) {
        if (uri == null) return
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
                    val out = ByteArrayOutputStream()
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
                    val fullBytes = out.toByteArray()
                    val thumbBytes: ByteArray? = if (mime.startsWith("image/") && fullBytes.isNotEmpty()) {
                        runCatching {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(fullBytes, 0, fullBytes.size, bounds)
                            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                            var sample = 1
                            while (maxDim / sample > 160) sample *= 2
                            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                            val smallBmp = BitmapFactory.decodeByteArray(fullBytes, 0, fullBytes.size, decodeOpts)
                            if (smallBmp != null) {
                                val thumbOut = ByteArrayOutputStream()
                                smallBmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 78, thumbOut)
                                smallBmp.recycle()
                                thumbOut.toByteArray()
                            } else null
                        }.getOrNull()
                    } else null
                    arrayOf(name, mime, fullBytes, thumbBytes)
                }
            }
            result.fold(
                onSuccess = { arr ->
                    val name = arr[0] as String
                    val mime = arr[1] as String
                    val bytes = arr[2] as ByteArray
                    val thumb = arr[3] as ByteArray?
                    if (bytes.isNotEmpty()) vm.uploadAttachment(name, mime, bytes, thumb)
                },
                onFailure = { err ->
                    vm.reportError(err.message ?: "读取附件失败")
                },
            )
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> handlePickedUri(uri) }

    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> handlePickedUri(uri) }

    val activeSlashToken = remember(inputText) {
        val lastToken = inputText.substringAfterLast(' ').substringAfterLast('\n')
        if (lastToken.startsWith("/") && !lastToken.contains(" ")) lastToken else null
    }
    val activeMentionQuery = remember(inputText) {
        val lastToken = inputText.substringAfterLast(' ').substringAfterLast('\n')
        if (lastToken.startsWith("@") && !lastToken.contains(" ")) lastToken.removePrefix("@") else null
    }

    LaunchedEffect(activeMentionQuery) {
        if (activeMentionQuery != null) vm.queryFileMentions(activeMentionQuery) else vm.clearFileMentions()
    }

    val matchingCommands = remember(activeSlashToken, uiState.availableCommands) {
        if (activeSlashToken == null) emptyList()
        else uiState.availableCommands.filter {
            it.name.contains(activeSlashToken, ignoreCase = true) ||
                it.description.contains(activeSlashToken.removePrefix("/"), ignoreCase = true)
        }.take(8)
    }

    val anyBackgroundRunning = remember(uiState.sessions) {
        uiState.sessions.any { it.isExternalRunning || it.activeRunStatus == "running" }
    }

    // Windowed message rendering: show most recent 20 messages immediately on first open
    // so long 50-200 message sessions never stall main-thread layout.
    var visibleLimit by remember(uiState.currentSessionId) { mutableStateOf(20) }
    val hiddenOlderCount = (uiState.messages.size - visibleLimit).coerceAtLeast(0)
    val displayedMessages = remember(uiState.messages, visibleLimit) {
        if (uiState.messages.size > visibleLimit) uiState.messages.takeLast(visibleLimit) else uiState.messages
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

    // Jump to bottom once when opening a session (without forcing 1,000,000px synchronous measure on giant history)
    LaunchedEffect(uiState.currentSessionId, displayedMessages.isNotEmpty()) {
        if (displayedMessages.isNotEmpty()) {
            val targetIdx = displayedMessages.lastIndex + if (hiddenOlderCount > 0) 1 else 0
            listState.scrollToItem(index = targetIdx)
        }
    }

    // Follow active streaming output smoothly while user stays near bottom
    val lastMessageLen = displayedMessages.lastOrNull()?.let { it.content.length + it.thinking.length + it.toolCalls.size * 16 } ?: 0
    LaunchedEffect(displayedMessages.size, lastMessageLen) {
        if (displayedMessages.isNotEmpty() && isNearBottom && (uiState.activeRun != null || uiState.isExternalRunning)) {
            val targetIdx = displayedMessages.lastIndex + if (hiddenOlderCount > 0) 1 else 0
            listState.scrollToItem(index = targetIdx, scrollOffset = 1_000_000)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            SessionDrawerContent(
                projects = uiState.projects,
                sessions = uiState.sessions,
                currentSessionId = uiState.currentSessionId,
                currentWorkdir = uiState.currentWorkdir,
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
                onRenameSession = vm::renameSession,
                onDeleteSession = vm::deleteSession,
                onTogglePin = vm::togglePinSession,
                onRefresh = vm::refreshNow,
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
                CenterAlignedTopAppBar(
                    title = {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { vm.openParamsSheet() }
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = uiState.currentSessionTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val dirShort = uiState.currentWorkdir.substringAfterLast('/').ifBlank { "默认目录" }
                            val statusOrPath = uiState.liveStatusLabel ?: "$dirShort · ${uiState.currentMode.ifBlank { "auto" }}"
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (uiState.liveStatusLabel != null && !uiState.isReconnecting) {
                                    BreathingDot(color = MaterialTheme.colorScheme.primary, sizeDp = 6)
                                }
                                Text(
                                    text = statusOrPath,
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
                            if (anyBackgroundRunning) {
                                BadgedBox(badge = { Badge(containerColor = Color(0xFF22C55E)) }) {
                                    Icon(Icons.Default.Menu, contentDescription = "打开项目与会话")
                                }
                            } else {
                                Icon(Icons.Default.Menu, contentDescription = "打开项目与会话")
                            }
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
                        IconButton(onClick = { vm.createNewSession() }) {
                            Icon(Icons.Default.Edit, contentDescription = "新建对话")
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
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
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

                if (uiState.isExternalRunning) {
                    Surface(
                        color = Color(0xFF22C55E).copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BreathingDot(color = Color(0xFF22C55E), sizeDp = 8)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "电脑端运行中 · 正在实时同步进展，完成后可直接接管",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                if (uiState.errorBanner != null) {
                    ErrorBanner(message = uiState.errorBanner, onDismiss = vm::dismissError)
                }

                PullToRefreshBox(
                    isRefreshing = uiState.isLoadingSession && uiState.messages.isNotEmpty(),
                    onRefresh = vm::refreshNow,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    when {
                        uiState.isLoadingSession && uiState.messages.isEmpty() -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(strokeWidth = 2.5.dp)
                            }
                        }

                        uiState.messages.isEmpty() -> {
                            EmptyChatWelcome(
                                workdir = uiState.currentWorkdir,
                                onPickDir = { vm.openFolderPicker(FolderPickerTarget.SESSION_WORKDIR) },
                                onPickPrompt = { sample -> vm.sendMessage(sample) },
                            )
                        }

                        else -> {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                if (hiddenOlderCount > 0) {
                                    item(key = "load_older_messages") {
                                        Box(
                                            modifier = Modifier.fillMaxWidth(),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(18.dp),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(18.dp))
                                                    .clickable { visibleLimit += 25 },
                                            ) {
                                                Text(
                                                    text = "加载更早的 ${minOf(hiddenOlderCount, 25)} 条消息（共隐藏 $hiddenOlderCount 条）",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                itemsIndexed(displayedMessages, key = { _, m -> m.id }) { idx, message ->
                                    val isLastAssistant = idx == displayedMessages.lastIndex && message.role == "assistant"
                                    MessageItem(
                                        message = message,
                                        isActiveStreaming = uiState.activeRun?.assistantMessageId == message.id,
                                        liveStatusLabel = if (uiState.activeRun?.assistantMessageId == message.id) uiState.liveStatusLabel else null,
                                        showRegenerate = isLastAssistant && uiState.activeRun == null && !uiState.isExternalRunning,
                                        onEditResend = { text -> inputText = text },
                                        onRegenerate = vm::regenerateLastTurn,
                                    )
                                }
                            }
                        }
                    }

                    if (displayedMessages.isNotEmpty() && !isNearBottom) {
                        SmallFloatingActionButton(
                            onClick = {
                                scope.launch {
                                    val targetIdx = displayedMessages.lastIndex + if (hiddenOlderCount > 0) 1 else 0
                                    listState.animateScrollToItem(targetIdx)
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp),
                            shape = CircleShape,
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "滚动到底部")
                        }
                    }
                }

                if (matchingCommands.isNotEmpty()) {
                    CommandSuggestionPopup(
                        commands = matchingCommands,
                        onSelect = { cmd ->
                            val idx = inputText.lastIndexOf('/')
                            inputText = if (idx >= 0) inputText.substring(0, idx) + cmd.name + " " else "${cmd.name} "
                        },
                    )
                }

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

                if (uiState.queuedMessages.isNotEmpty()) {
                    QueuedMessagesStrip(
                        queued = uiState.queuedMessages,
                        onSendNow = { qid ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            vm.sendQueuedMessageNow(qid)
                        },
                        onRemove = vm::removeQueuedMessage,
                    )
                }

                if (uiState.pendingAttachments.isNotEmpty() || uiState.isUploadingAttachment) {
                    PendingAttachmentsStrip(
                        attachments = uiState.pendingAttachments,
                        thumbnails = uiState.pendingAttachmentThumbnails,
                        isUploading = uiState.isUploadingAttachment,
                        onRemove = vm::removePendingAttachment,
                    )
                }

                val modelShortLabel = remember(
                    uiState.currentModel,
                    uiState.availableModels,
                    uiState.serverDefaultModelId,
                    uiState.serverDefaultModelLabel,
                ) {
                    formatShortModelLabel(
                        selectedModelId = uiState.currentModel,
                        availableModels = uiState.availableModels,
                        serverDefaultModelId = uiState.serverDefaultModelId,
                        serverDefaultModelLabel = uiState.serverDefaultModelLabel,
                    )
                }

                val modeShort = uiState.currentMode.ifBlank { uiState.serverDefaultMode.ifBlank { "auto" } }
                FloatingPillComposer(
                    text = inputText,
                    onTextChange = { inputText = it },
                    isGenerating = uiState.activeRun != null || uiState.isSending,
                    contextChipLabel = "$modelShortLabel · $modeShort",
                    onOpenAttachMenu = { showAttachMenu = true },
                    onOpenParams = vm::openModelPicker,
                    onSend = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val toSend = inputText
                        inputText = ""
                        vm.sendMessage(toSend, queueIfBusy = false)
                    },
                    onQueue = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val toSend = inputText
                        inputText = ""
                        vm.sendMessage(toSend, queueIfBusy = true)
                    },
                    onStop = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.stopGeneration()
                    },
                )
            }
        }
    }

    if (showAttachMenu) {
        ModalBottomSheet(onDismissRequest = { showAttachMenu = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("添加上下文与附件", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                AttachOptionRow(
                    icon = Icons.Default.PhotoLibrary,
                    title = "相册图片",
                    subtitle = "选择手机截图或图片发给 Antigravity 分析",
                    onClick = {
                        showAttachMenu = false
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                )
                AttachOptionRow(
                    icon = Icons.Default.UploadFile,
                    title = "本地文件 / 文档",
                    subtitle = "上传代码、PDF、日志或 CSV（最大 25MB）",
                    onClick = {
                        showAttachMenu = false
                        docPicker.launch(arrayOf("*/*"))
                    },
                )
                AttachOptionRow(
                    icon = Icons.Default.Folder,
                    title = "切换 / 新建服务器运行目录",
                    subtitle = uiState.currentWorkdir.ifBlank { "默认工作目录" },
                    onClick = {
                        showAttachMenu = false
                        vm.openFolderPicker(FolderPickerTarget.SESSION_WORKDIR)
                    },
                )
                AttachOptionRow(
                    icon = Icons.Default.Tune,
                    title = "切换模型与执行模式",
                    subtitle = "二级快捷选择模型档位与 Auto / Plan 模式",
                    onClick = {
                        showAttachMenu = false
                        vm.openModelPicker()
                    },
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    FolderPickerDialog(
        state = uiState.folderPicker,
        onNavigate = vm::navigateFolderPicker,
        onCreateFolder = vm::createFolderInPicker,
        onSelect = vm::confirmFolderSelection,
        onDismiss = vm::dismissFolderPicker,
    )

    ModelPickerSheet(
        visible = uiState.showModelPicker,
        selectedModelId = uiState.currentModel,
        selectedMode = uiState.currentMode,
        serverDefaultModelId = uiState.serverDefaultModelId,
        serverDefaultModelLabel = uiState.serverDefaultModelLabel,
        serverDefaultMode = uiState.serverDefaultMode,
        availableModels = uiState.availableModels,
        onSelectModel = vm::selectModelQuick,
        onSelectMode = vm::selectModeQuick,
        onOpenAdvancedParams = vm::openParamsSheet,
        onDismiss = vm::dismissModelPicker,
    )

    SessionParamsSheet(
        visible = uiState.showParamsSheet,
        title = uiState.currentSessionTitle,
        workdir = uiState.currentWorkdir,
        addDirs = uiState.currentAddDirs,
        selectedModel = uiState.currentModel,
        selectedMode = uiState.currentMode,
        serverDefaultModelLabel = uiState.serverDefaultModelLabel,
        sandbox = uiState.currentSandbox,
        pinned = uiState.currentPinned,
        hasActiveSession = uiState.currentSessionId != null,
        availableModels = uiState.availableModels,
        onOpenModelPicker = vm::openModelPicker,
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
private fun AttachOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FloatingPillComposer(
    text: String,
    onTextChange: (String) -> Unit,
    isGenerating: Boolean,
    contextChipLabel: String,
    onOpenAttachMenu: () -> Unit,
    onOpenParams: () -> Unit,
    onSend: () -> Unit,
    onQueue: () -> Unit,
    onStop: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.8f),
                    shape = RoundedCornerShape(26.dp),
                ),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TextField(
                    value = text,
                    onValueChange = onTextChange,
                    placeholder = {
                        Text(
                            text = if (isGenerating) "输入追问可加入队列..." else "发送消息给 agy... (/ 命令 · @ 文件)",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 6,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onOpenAttachMenu,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "添加附件与选项",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Spacer(Modifier.width(4.dp))

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(onClick = onOpenParams),
                    ) {
                        Text(
                            text = contextChipLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    if (isGenerating) {
                        if (text.isNotBlank()) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .clickable(onClick = onQueue),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.QueueMusic,
                                        contentDescription = "加入队列",
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onStop),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Stop,
                                    contentDescription = "停止生成",
                                    tint = MaterialTheme.colorScheme.background,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        val canSend = text.isNotBlank()
                        Surface(
                            shape = CircleShape,
                            color = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable(enabled = canSend, onClick = onSend),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "发送",
                                    tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyChatWelcome(
    workdir: String,
    onPickDir: () -> Unit,
    onPickPrompt: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = CircleShape,
            color = Color.White,
            shadowElevation = 4.dp,
            modifier = Modifier
                .size(64.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), CircleShape),
        ) {
            Image(
                painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                contentDescription = "Antigravity Logo",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Spacer(Modifier.height(14.dp))

        Text(
            text = "今天想一起做什么？",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(10.dp))

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onPickDir),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = workdir.ifBlank { "默认工作目录" },
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 220.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("切换", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }

        Spacer(Modifier.height(22.dp))

        val starters = listOf(
            Triple(Icons.Default.Terminal, "巡检服务器", "帮我检查当前服务器磁盘、内存与负载情况"),
            Triple(Icons.Default.Code, "梳理项目结构", "总结当前目录下的项目结构和最近的 git 提交"),
            Triple(Icons.Default.Description, "规划新功能", "/plan 帮我规划一个新功能模块并列出步骤"),
            Triple(Icons.Default.Image, "分析代码问题", "帮我检查当前工作区潜在的 bug 或性能瓶颈"),
        )

        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            starters.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowItems.forEach { (icon, title, prompt) ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .weight(1f)
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onPickPrompt(prompt) },
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Text(title, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
                                Text(
                                    text = prompt,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageItem(
    message: MessageDto,
    isActiveStreaming: Boolean,
    liveStatusLabel: String? = null,
    showRegenerate: Boolean,
    onEditResend: (String) -> Unit,
    onRegenerate: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current

    if (message.role == "user") {
        var menuOpen by remember { mutableStateOf(false) }
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
        ) {
            Box {
                Surface(
                    shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                        .clickable { menuOpen = true },
                ) {
                    Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp)) {
                        if (message.attachments.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(bottom = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                message.attachments.forEach { att ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            text = "📎 ${att.name}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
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

                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("复制消息") },
                        onClick = {
                            menuOpen = false
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            clipboard.setText(AnnotatedString(message.content))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("编辑并重发") },
                        onClick = {
                            menuOpen = false
                            onEditResend(message.content)
                        },
                    )
                }
            }
        }
    } else {
        var copiedAll by remember { mutableStateOf(false) }
        LaunchedEffect(copiedAll) {
            if (copiedAll) {
                delay(1600)
                copiedAll = false
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            // Editorial assistant header with HD Antigravity brand icon
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier
                        .size(26.dp)
                        .border(
                            width = if (isActiveStreaming) 1.5.dp else 0.75.dp,
                            color = if (isActiveStreaming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = CircleShape,
                        ),
                ) {
                    Image(
                        painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                        contentDescription = "Antigravity",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Antigravity",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (isActiveStreaming) {
                    Spacer(Modifier.width(8.dp))
                    BreathingDot(color = MaterialTheme.colorScheme.primary, sizeDp = 7)
                } else if (message.status == "cancelled") {
                    Spacer(Modifier.width(8.dp))
                    Text("已中断", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (message.status == "error") {
                    Spacer(Modifier.width(8.dp))
                    Text("执行出错", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }

            // Animated Web-grade Agent Steps Card (Thinking + Tool Calls + Outputs)
            if (message.thinking.isNotBlank() || message.toolCalls.isNotEmpty()) {
                AgentStepCard(
                    messageId = message.id,
                    thinking = message.thinking,
                    toolCalls = message.toolCalls,
                    isStreaming = isActiveStreaming,
                    isWaitingForText = message.content.isBlank(),
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }

            if (message.content.isBlank() && isActiveStreaming) {
                StreamingWaitIndicator(
                    messageId = message.id,
                    statusLabel = liveStatusLabel ?: "正在思考与生成...",
                )
            } else {
                MarkdownText(
                    markdown = message.content,
                    isStreaming = isActiveStreaming,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Subtle bottom action bar & usage telemetry (only when turn is finished)
            if (!isActiveStreaming && message.content.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            clipboard.setText(AnnotatedString(message.content))
                            copiedAll = true
                        },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = if (copiedAll) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = "复制整条回复",
                            tint = if (copiedAll) Color(0xFF22C55E) else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    if (showRegenerate) {
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onRegenerate()
                            },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "重新生成",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    val usageText = formatUsageBadge(message.usage)
                    if (usageText.isNotBlank()) {
                        Text(
                            text = usageText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        )
                    }
                }
            }
        }
    }
}

private fun formatUsageBadge(usage: MessageUsage?): String {
    if (usage == null) return ""
    val parts = mutableListOf<String>()
    val total = if (usage.totalTokens > 0) usage.totalTokens else (usage.inputTokens + usage.outputTokens)
    if (total > 0) {
        val tokStr = if (total >= 1000) String.format(Locale.US, "%.1fk tok", total / 1000.0) else "$total tok"
        parts.add(tokStr)
    }
    if (usage.durationSeconds > 0.05) {
        parts.add(String.format(Locale.US, "%.1fs", usage.durationSeconds))
    }
    return parts.joinToString(" · ")
}

@Composable
private fun PendingAttachmentsStrip(
    attachments: List<AttachmentDto>,
    thumbnails: Map<String, ByteArray>,
    isUploading: Boolean,
    onRemove: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isUploading) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("上传中...", style = MaterialTheme.typography.labelSmall)
        }
        attachments.forEach { att ->
            val thumbBytes = thumbnails[att.path]
            val bmp = remember(thumbBytes) {
                thumbBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
            ) {
                Row(
                    modifier = Modifier.padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = att.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.width(6.dp))
                    } else {
                        Icon(
                            Icons.Default.Description,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = att.name,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 120.dp),
                    )
                    IconButton(onClick = { onRemove(att.path) }, modifier = Modifier.size(22.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "移除", modifier = Modifier.size(13.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandSuggestionPopup(commands: List<CommandItem>, onSelect: (CommandItem) -> Unit) {
    Surface(
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
            .heightIn(max = 210.dp),
    ) {
        LazyColumn {
            itemsIndexed(commands, key = { _, c -> c.name }) { _, cmd ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(cmd) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
private fun FileMentionPopup(files: List<FileSearchItem>, onSelect: (FileSearchItem) -> Unit) {
    Surface(
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
            .heightIn(max = 210.dp),
    ) {
        LazyColumn {
            itemsIndexed(files, key = { _, f -> f.path }) { _, item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(item) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
private fun QueuedMessagesStrip(
    queued: List<QueuedMessageDto>,
    onSendNow: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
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
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = q.content,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onSendNow(q.id) }, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "立即发送",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    IconButton(onClick = { onRemove(q.id) }, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "取消排队", modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingWaitIndicator(
    messageId: String,
    statusLabel: String,
) {
    var elapsedMs by remember(messageId) { mutableStateOf(0L) }
    LaunchedEffect(messageId) {
        val started = SystemClock.elapsedRealtime()
        while (true) {
            elapsedMs = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
            delay(50L)
        }
    }
    val elapsedStr = remember(elapsedMs / 100L) {
        val tenths = elapsedMs / 100L
        if (tenths >= 600L) {
            val totalSec = tenths / 10L
            String.format(Locale.US, "%dm %02ds", totalSec / 60L, totalSec % 60L)
        } else {
            String.format(Locale.US, "%.1fs", tenths / 10.0)
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 6.dp),
    ) {
        BreathingDot(color = MaterialTheme.colorScheme.primary, sizeDp = 8)
        Spacer(Modifier.width(10.dp))
        Text(
            text = statusLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = elapsedStr,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        )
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
