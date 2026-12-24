package com.agymobile.app.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agymobile.app.data.EnvironmentResponse
import com.agymobile.app.data.UsageResponse
import kotlin.math.roundToInt

data class UsageEnvState(
    val visible: Boolean = false,
    val isLoadingUsage: Boolean = false,
    val isLoadingEnv: Boolean = false,
    val usage: UsageResponse? = null,
    val env: EnvironmentResponse? = null,
    val error: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageAndEnvSheet(
    state: UsageEnvState,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by remember { mutableIntStateOf(0) }
    val isActiveTabRefreshing = if (tab == 0) state.isLoadingUsage else state.isLoadingEnv
    val showFullSpinner = if (tab == 0) {
        state.isLoadingUsage && state.usage == null
    } else {
        state.isLoadingEnv && state.env == null
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.78f)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "额度与运行环境",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                )
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新")
                }
            }

            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("账号额度") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Skills / MCP / 环境") })
            }

            if (isActiveTabRefreshing && !showFullSpinner) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                )
            } else {
                Spacer(Modifier.height(2.dp))
            }

            Spacer(Modifier.height(10.dp))

            if (showFullSpinner) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = if (tab == 0) "正在拉取实时配额..." else "正在读取运行环境...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (tab == 0) {
                        val usage = state.usage
                        if (usage == null || (!usage.ok && usage.groups.isEmpty())) {
                            Text(
                                text = usage?.error?.ifBlank { "暂未获取到额度信息" } ?: "暂未获取到额度信息",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            usage.groups.forEach { group ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Text(
                                            text = group.name,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        )
                                        group.buckets.forEach { b ->
                                            val pct = (b.remainingFraction.coerceIn(0.0, 1.0) * 100.0).roundToInt()
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    Text(b.name, style = MaterialTheme.typography.bodyMedium)
                                                    Text(
                                                        text = "剩余 $pct%",
                                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                                LinearProgressIndicator(
                                                    progress = { b.remainingFraction.toFloat().coerceIn(0f, 1f) },
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(6.dp),
                                                )
                                                if (b.description.isNotBlank()) {
                                                    Text(
                                                        text = b.description,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val env = state.env
                        if (env == null) {
                            Text("暂未加载到环境信息", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            val rcLabel = if (env.remoteControlActive) {
                                "已连接 (${env.remoteControlInstance.ifBlank { "antigravity.google" }})"
                            } else {
                                "未启动（可在服务器运行 agy remote-control start）"
                            }
                            EnvCard(
                                title = "网页端同步 & 默认配置",
                                body = "Remote Control 同步: $rcLabel\n默认目录: ${env.defaultWorkdir}\n默认模式: ${env.defaultMode}\n默认模型: ${env.defaultModel}\n允许根目录: ${env.allowedRoots.joinToString(", ")}",
                            )
                            EnvCard(title = "MCP Servers", body = env.mcpText.ifBlank { "无" })
                            EnvCard(title = "Plugins", body = env.pluginsText.ifBlank { "无" })
                            EnvCard(
                                title = "已安装 Skills (${env.skills.size})",
                                body = env.skills.joinToString("\n") { "${it.name} — ${it.description}" }
                                    .ifBlank { "无" },
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun EnvCard(title: String, body: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
