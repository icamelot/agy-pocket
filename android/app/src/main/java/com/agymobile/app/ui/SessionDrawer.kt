package com.agymobile.app.ui

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.app.data.ProjectDto
import com.agymobile.app.data.SessionSummary

enum class SessionFilter { ALL, RUNNING, PINNED }

@Composable
fun SessionDrawerContent(
    projects: List<ProjectDto>,
    sessions: List<SessionSummary>,
    currentSessionId: String?,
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
    onDeleteSession: (String) -> Unit,
    onTogglePin: (SessionSummary) -> Unit,
    onOpenUsageEnv: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val collapsedProjects = remember { mutableStateMapOf<String, Boolean>() }

    // Group sessions by workdir/project path cleanly, preserving pinned/custom projects even if empty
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
                    .thenByDescending { pair -> pair.second.maxOfOrNull { it.updatedAt } ?: pair.first.lastActivity }
            )
    }

    ModalDrawerSheet(
        modifier = Modifier
            .widthIn(max = 330.dp)
            .fillMaxHeight(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "AGY Pocket",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                )
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onNewSessionInProject(null) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "新对话",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }

            // Search bar (FTS5 + local filter)
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("搜索电脑与手机会话...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            )

            // Filter chips + Add project button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = activeFilter == SessionFilter.ALL,
                    onClick = { onFilterChange(SessionFilter.ALL) },
                    label = { Text("全部") },
                )
                FilterChip(
                    selected = activeFilter == SessionFilter.RUNNING,
                    onClick = { onFilterChange(SessionFilter.RUNNING) },
                    label = { Text("运行中") },
                )
                FilterChip(
                    selected = activeFilter == SessionFilter.PINNED,
                    onClick = { onFilterChange(SessionFilter.PINNED) },
                    label = { Text("收藏") },
                )
                FilterChip(
                    selected = includeSubagents,
                    onClick = onToggleSubagents,
                    label = { Text("含子任务") },
                )
            }

            OutlinedButton(
                onClick = onAddProjectFolder,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            ) {
                Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("选择目录 / 新建项目文件夹")
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            // Project-grouped session tree
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                grouped.forEach { (project, projectSessions) ->
                    val projectKey = project.path.ifBlank { "__default__" }
                    val isCollapsed = collapsedProjects[projectKey] == true
                    val hasRunning = projectSessions.any { it.isExternalRunning || it.activeRunStatus == "running" }

                    item(key = "proj_$projectKey") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { collapsedProjects[projectKey] = !isCollapsed }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (isCollapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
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
                            Spacer(Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${project.name} (${projectSessions.size})",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (project.path.isNotBlank()) {
                                    Text(
                                        text = project.path,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onNewSessionInProject(project.path.ifBlank { null }) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = "在该项目下新建对话",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    if (!isCollapsed) {
                        items(projectSessions, key = { it.id }) { session ->
                            SessionRowItem(
                                session = session,
                                selected = session.id == currentSessionId,
                                onSelect = { onSelectSession(session.id) },
                                onTogglePin = { onTogglePin(session) },
                                onDelete = { onDeleteSession(session.id) },
                            )
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            // Bottom quick actions: Usage/Env + Settings
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onOpenUsageEnv),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.DataUsage, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("额度/环境", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onOpenSettings),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (serverUrl.isBlank()) "未配置" else "设置",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionRowItem(
    session: SessionSummary,
    selected: Boolean,
    onSelect: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    val isRunning = session.isExternalRunning || session.activeRunStatus == "running"
    val isDesktop = session.source == "desktop"

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp)
            .clickable(onClick = onSelect),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isRunning) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF22C55E)),
                )
                Spacer(Modifier.width(6.dp))
            } else {
                Icon(
                    imageVector = if (isDesktop) Icons.Default.Computer else Icons.Default.Smartphone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                )
                val subtitle = when {
                    session.isExternalRunning -> "电脑端运行中 · 点开实时观看"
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

            IconButton(onClick = onTogglePin, modifier = Modifier.size(28.dp)) {
                Icon(
                    Icons.Default.PushPin,
                    contentDescription = "置顶",
                    tint = if (session.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.size(15.dp),
                )
            }

            if (!isDesktop) {
                IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = "删除会话",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
