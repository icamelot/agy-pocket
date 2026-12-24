package com.agymobile.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agymobile.app.data.ArtifactItemDto
import com.agymobile.app.data.GitDiffResponse
import com.agymobile.app.data.SessionSummary

data class OpenedArtifact(
    val item: ArtifactItemDto,
    val textContent: String? = null,
    val imageBytes: ByteArray? = null,
    val error: String? = null,
)

data class AuxiliaryState(
    val visible: Boolean = false,
    val isLoadingArtifacts: Boolean = false,
    val isLoadingDiff: Boolean = false,
    val isLoadingSubagents: Boolean = false,
    val isOpeningArtifact: Boolean = false,
    val artifactsLoaded: Boolean = false,
    val subagentsLoaded: Boolean = false,
    val artifacts: List<ArtifactItemDto> = emptyList(),
    val openedArtifact: OpenedArtifact? = null,
    val gitDiff: GitDiffResponse? = null,
    val subagents: List<SessionSummary> = emptyList(),
    val error: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuxiliarySheet(
    state: AuxiliaryState,
    onRefresh: () -> Unit,
    onOpenArtifact: (ArtifactItemDto) -> Unit,
    onCloseArtifact: () -> Unit,
    onSelectSubagent: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableIntStateOf(0) }
    val isCurrentTabRefreshing = when (selectedTab) {
        0 -> state.isLoadingArtifacts || state.isOpeningArtifact
        1 -> state.isLoadingDiff
        else -> state.isLoadingSubagents
    }
    val showCurrentTabSpinner = when (selectedTab) {
        0 -> (state.isLoadingArtifacts && !state.artifactsLoaded) || (state.isOpeningArtifact && state.openedArtifact == null)
        1 -> state.isLoadingDiff && state.gitDiff == null
        else -> state.isLoadingSubagents && !state.subagentsLoaded
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.82f)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "产物、变更与子任务",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                )
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新")
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("产物 (${state.artifacts.size})") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("变更 (${state.gitDiff?.files?.size ?: 0})") },
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("子任务 (${state.subagents.size})") },
                )
            }

            if (isCurrentTabRefreshing && !showCurrentTabSpinner) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                )
            } else {
                Spacer(Modifier.height(2.dp))
            }

            Spacer(Modifier.height(8.dp))

            if (showCurrentTabSpinner) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = when (selectedTab) {
                                0 -> "正在读取产物..."
                                1 -> "正在扫描 Git 变更..."
                                else -> "正在加载子任务..."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                when (selectedTab) {
                    0 -> ArtifactsTab(
                        artifacts = state.artifacts,
                        opened = state.openedArtifact,
                        onOpen = onOpenArtifact,
                        onCloseOpened = onCloseArtifact,
                    )

                    1 -> GitDiffTab(gitDiff = state.gitDiff)
                    2 -> SubagentsTab(
                        subagents = state.subagents,
                        onSelect = { id ->
                            onDismiss()
                            onSelectSubagent(id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtifactsTab(
    artifacts: List<ArtifactItemDto>,
    opened: OpenedArtifact?,
    onOpen: (ArtifactItemDto) -> Unit,
    onCloseOpened: () -> Unit,
) {
    if (opened != null) {
        val clipboard = LocalClipboardManager.current
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCloseOpened) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回列表")
                }
                Text(
                    text = opened.item.relPath,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!opened.textContent.isNullOrBlank()) {
                    IconButton(onClick = { clipboard.setText(AnnotatedString(opened.textContent)) }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "复制内容", modifier = Modifier.size(18.dp))
                    }
                }
            }
            HorizontalDivider()
            if (opened.imageBytes != null) {
                val bmp = remember(opened.imageBytes) {
                    BitmapFactory.decodeByteArray(opened.imageBytes, 0, opened.imageBytes.size)
                }
                if (bmp != null) {
                    var scale by remember { mutableFloatStateOf(1f) }
                    var offset by remember { mutableStateOf(Offset.Zero) }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                            .pointerInput(Unit) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    scale = (scale * zoom).coerceIn(1f, 5f)
                                    offset = if (scale > 1f) offset + pan else Offset.Zero
                                }
                            }
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        scale = if (scale > 1.2f) 1f else 2.4f
                                        offset = Offset.Zero
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = opened.item.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offset.x,
                                    translationY = offset.y,
                                ),
                        )
                    }
                } else {
                    Text("无法解码该图片格式", modifier = Modifier.padding(16.dp))
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp),
                ) {
                    when {
                        opened.error != null -> {
                            Text(opened.error, color = MaterialTheme.colorScheme.error)
                        }

                        opened.item.kind == "markdown" -> {
                            MarkdownText(markdown = opened.textContent.orEmpty(), modifier = Modifier.fillMaxWidth())
                        }

                        else -> {
                            Text(
                                text = opened.textContent.orEmpty(),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            )
                        }
                    }
                }
            }
        }
        return
    }

    if (artifacts.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("当前会话暂无 Artifacts 产物", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(artifacts, key = { it.relPath }) { item ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(item) },
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (item.kind == "image") Icons.Default.Image else Icons.Default.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.relPath, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                        if (item.summary.isNotBlank()) {
                            Text(
                                text = item.summary,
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

@Composable
private fun GitDiffTab(gitDiff: GitDiffResponse?) {
    if (gitDiff == null || !gitDiff.isGitRepo) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("当前工作目录不是 Git 仓库", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AccountTree, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = "分支: ${gitDiff.branch} · ${gitDiff.workdir}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (gitDiff.files.isEmpty()) {
            Text("工作区干净，暂无未提交变更。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            return
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                gitDiff.files.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = f.status,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(28.dp),
                        )
                        Text(
                            text = f.path,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (gitDiff.diff.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF14171D),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    gitDiff.diff.lines().forEach { line ->
                        val bg = when {
                            line.startsWith("+") && !line.startsWith("+++") -> Color(0x2822C55E)
                            line.startsWith("-") && !line.startsWith("---") -> Color(0x28EF4444)
                            line.startsWith("@@") -> Color(0x283B82F6)
                            else -> Color.Transparent
                        }
                        val fg = when {
                            line.startsWith("+") && !line.startsWith("+++") -> Color(0xFF86EFAC)
                            line.startsWith("-") && !line.startsWith("---") -> Color(0xFFFCA5A5)
                            line.startsWith("@@") -> Color(0xFF93C5FD)
                            else -> Color(0xFFD6DCE5)
                        }
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            ),
                            color = fg,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(bg)
                                .padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SubagentsTab(
    subagents: List<SessionSummary>,
    onSelect: (String) -> Unit,
) {
    if (subagents.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("当前会话暂无派生子任务", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(subagents, key = { it.id }) { sub ->
            val running = sub.isExternalRunning || sub.activeRunStatus == "running"
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(sub.id) },
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (running) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF22C55E)),
                        )
                        Spacer(Modifier.width(10.dp))
                    } else {
                        Icon(
                            Icons.Default.Code,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(sub.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                        if (sub.lastMessagePreview.isNotBlank()) {
                            Text(
                                text = sub.lastMessagePreview,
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
