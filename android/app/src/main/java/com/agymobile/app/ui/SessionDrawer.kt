package com.agymobile.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.app.R
import com.agymobile.app.data.ProjectDto
import com.agymobile.app.data.SessionSummary

enum class SessionFilter { ALL, RUNNING, PINNED }

@Composable
fun SessionDrawerContent(
    projects: List<ProjectDto>,
    sessions: List<SessionSummary>,
    currentSessionId: String?,
    currentWorkdir: String,
    searchQuery: String,
    activeFilter: SessionFilter,
    includeSubagents: Boolean,
    serverUrl: String,
    onSearchChange: (String) -> Unit,
    onFilterChange: (SessionFilter) -> Unit,
    onToggleSubagents: () -> Unit,
    onNewSessionInProject: (workdir: String?) -> Unit,
    onAddProjectFolder: () -> Unit,
    onSelectSession: (String) -> Unit,
    onRenameSession: (String, String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onTogglePin: (SessionSummary) -> Unit,
    onRefresh: () -> Unit,
    onOpenUsageEnv: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    // Explicit user toggles override smart defaults (active project + running projects expanded; others collapsed!)
    val manualExpandState = remember { mutableStateMapOf<String, Boolean>() }
    var renamingSession by remember { mutableStateOf<SessionSummary?>(null) }
    var renameText by remember { mutableStateOf("") }

    val grouped: List<Pair<ProjectDto, List<SessionSummary>>> = remember(projects, sessions) {
        val byPath = linkedMapOf<String, MutableList<SessionSummary>>()
        projects.forEach { p -> byPath.putIfAbsent(p.path, mutableListOf()) }
        sessions.forEach { s ->
            val key = s.workdir.ifBlank { "__default__" }
            byPath.getOrPut(key) { mutableListOf() }.add(s)
        }
        val projectMeta = projects.associateBy { it.path }
        byPath.entries
            .filter { (path, list) -> list.isNotEmpty() || (projectMeta[path]?.pinned == true) }
            .map { (path, list) ->
                val meta = projectMeta[path] ?: ProjectDto(
                    name = list.firstOrNull()?.projectName?.ifBlank { null }
                        ?: if (path == "__default__") "Default Workspace" else path.substringAfterLast('/').ifBlank { path },
                    path = if (path == "__default__") "" else path,
                    sessionCount = list.size,
                    runningCount = list.count { it.isExternalRunning || it.activeRunStatus == "running" },
                )
                meta to list
            }
            .sortedWith(
                compareByDescending<Pair<ProjectDto, List<SessionSummary>>> { it.first.pinned }
                    .thenByDescending { pair -> pair.second.any { it.isExternalRunning || it.activeRunStatus == "running" } }
                    .thenByDescending { pair -> pair.second.any { it.id == currentSessionId } }
                    .thenByDescending { pair -> pair.second.maxOfOrNull { it.updatedAt } ?: pair.first.lastActivity }
            )
    }

    ModalDrawerSheet(
        modifier = Modifier
            .widthIn(max = 328.dp)
            .fillMaxHeight(),
        drawerContainerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            // Brand header with official Antigravity icon + New Chat + Refresh
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier
                        .size(28.dp)
                        .border(0.75.dp, MaterialTheme.colorScheme.outline, CircleShape),
                ) {
                    Image(
                        painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                        contentDescription = "AGY Pocket",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "AGY Pocket",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRefresh, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新", modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(4.dp))
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .clickable { onNewSessionInProject(null) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(3.dp))
                        Text("新对话", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Compact Search
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("搜索电脑与手机会话...", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(17.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(6.dp))

            // Filter pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = activeFilter == SessionFilter.ALL,
                    onClick = { onFilterChange(SessionFilter.ALL) },
                    label = { Text("全部", style = MaterialTheme.typography.labelSmall) },
                )
                FilterChip(
                    selected = activeFilter == SessionFilter.RUNNING,
                    onClick = { onFilterChange(SessionFilter.RUNNING) },
                    label = { Text("运行中", style = MaterialTheme.typography.labelSmall) },
                )
                FilterChip(
                    selected = activeFilter == SessionFilter.PINNED,
                    onClick = { onFilterChange(SessionFilter.PINNED) },
                    label = { Text("收藏", style = MaterialTheme.typography.labelSmall) },
                )
                FilterChip(
                    selected = includeSubagents,
                    onClick = onToggleSubagents,
                    label = { Text("含子任务", style = MaterialTheme.typography.labelSmall) },
                )
            }

            OutlinedButton(
                onClick = onAddProjectFolder,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            ) {
                Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("选择目录 / 新建项目", style = MaterialTheme.typography.labelLarge)
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            // Clean smart-collapsed Project Tree
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                grouped.forEachIndexed { projIdx, (project, projectSessions) ->
                    val projectKey = project.path.ifBlank { "__default__" }
                    val hasRunning = projectSessions.any { it.isExternalRunning || it.activeRunStatus == "running" }
                    val containsCurrent = projectSessions.any { it.id == currentSessionId } ||
                        (currentWorkdir.isNotBlank() && project.path == currentWorkdir)
                    val defaultExpanded = searchQuery.isNotBlank() ||
                        activeFilter != SessionFilter.ALL ||
                        containsCurrent ||
                        hasRunning ||
                        projIdx == 0
                    val isExpanded = manualExpandState[projectKey] ?: defaultExpanded

                    item(key = "proj_$projectKey") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { manualExpandState[projectKey] = !isExpanded }
                                .padding(horizontal = 6.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = null,
                                tint = if (hasRunning) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = project.name,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = "${projectSessions.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                            IconButton(
                                onClick = { onNewSessionInProject(project.path.ifBlank { null }) },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "在此项目新建对话", modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    if (isExpanded) {
                        items(projectSessions, key = { it.id }) { session ->
                            CleanSessionRow(
                                session = session,
                                selected = session.id == currentSessionId,
                                onSelect = { onSelectSession(session.id) },
                                onTogglePin = { onTogglePin(session) },
                                onRequestRename = {
                                    renamingSession = session
                                    renameText = session.title
                                },
                                onDelete = { onDeleteSession(session.id) },
                            )
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenUsageEnv),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.Default.DataUsage, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("额度/环境", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenSettings),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (serverUrl.isBlank()) "未配置" else "设置",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }

    val targetRename = renamingSession
    if (targetRename != null) {
        AlertDialog(
            onDismissRequest = { renamingSession = null },
            title = { Text("重命名会话") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("新标题") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameSession(targetRename.id, renameText)
                        renamingSession = null
                    },
                    enabled = renameText.isNotBlank(),
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renamingSession = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun CleanSessionRow(
    session: SessionSummary,
    selected: Boolean,
    onSelect: () -> Unit,
    onTogglePin: () -> Unit,
    onRequestRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val isRunning = session.isExternalRunning || session.activeRunStatus == "running"
    val isDesktop = session.source == "desktop"
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelect),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isRunning) {
                BreathingDot(color = Color(0xFF22C55E), sizeDp = 8)
                Spacer(Modifier.width(8.dp))
            } else {
                Icon(
                    imageVector = if (isDesktop) Icons.Default.Computer else Icons.Default.Smartphone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(8.dp))
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (session.pinned) {
                        Icon(
                            Icons.Default.PushPin,
                            contentDescription = "已收藏",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(12.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = session.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    )
                }
                val subtitle = when {
                    session.isExternalRunning -> "电脑端运行中 · 实时观看"
                    session.activeRunStatus == "running" -> "后台生成中..."
                    else -> session.lastMessagePreview
                }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isRunning) Color(0xFF22C55E) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "会话操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.size(16.dp),
                    )
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(if (session.pinned) "取消收藏" else "置顶收藏") },
                        onClick = {
                            menuExpanded = false
                            onTogglePin()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        onClick = {
                            menuExpanded = false
                            onRequestRename()
                        },
                    )
                    if (!isDesktop) {
                        DropdownMenuItem(
                            text = { Text("删除会话", color = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
    }
}
