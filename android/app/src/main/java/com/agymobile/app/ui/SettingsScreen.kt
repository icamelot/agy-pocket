package com.agymobile.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.app.data.AppSettings
import com.agymobile.app.data.ServerProfile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    canNavigateBack: Boolean,
    testState: ConnectionTestState,
    onBack: () -> Unit,
    onTestConnection: (String, String) -> Unit,
    onSave: (String, String, String?) -> Unit,
    onSelectProfile: (ServerProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onSaveAppearance: (themeMode: String, fontScale: String, notifyOnComplete: Boolean) -> Unit,
) {
    var profileName by rememberSaveable { mutableStateOf("") }
    var serverUrl by rememberSaveable(settings.serverUrl) { mutableStateOf(settings.serverUrl) }
    var authToken by rememberSaveable(settings.authToken) { mutableStateOf(settings.authToken) }
    var showToken by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("后端连接与外观设置", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    if (canNavigateBack) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "通过 Tailscale 连接你的 Linux 自托管后端。提示：请仅在 Tailscale 内网（100.x.y.z）或局域网使用 HTTP，公网域名请配置 HTTPS。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = profileName,
                onValueChange = { profileName = it },
                label = { Text("服务器备注名（可选）") },
                placeholder = { Text("例如: 实验室工作站") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("后端地址 (Tailscale IP:端口)") },
                placeholder = { Text("http://100.x.y.z:8787") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = authToken,
                onValueChange = { authToken = it },
                label = { Text("Auth Token") },
                placeholder = { Text("与后端 .env 中的 AUTH_TOKEN 一致") },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showToken = !showToken }) {
                        Icon(
                            imageVector = if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (showToken) "隐藏 Token" else "显示 Token",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            when (testState) {
                ConnectionTestState.Idle -> Unit
                ConnectionTestState.Testing -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("正在测试连接与鉴权...", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                is ConnectionTestState.Success -> {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = testState.message,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                is ConnectionTestState.Failure -> {
                    Surface(
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = testState.message,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { onTestConnection(serverUrl, authToken) },
                    enabled = serverUrl.isNotBlank() && authToken.isNotBlank() && testState !is ConnectionTestState.Testing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("测试连接")
                }

                Button(
                    onClick = { onSave(serverUrl, authToken, profileName.ifBlank { null }) },
                    enabled = serverUrl.isNotBlank() && authToken.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("保存并进入")
                }
            }

            if (settings.profiles.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "已保存的服务器配置（点击一键切换）",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    settings.profiles.forEach { profile ->
                        val active = profile.serverUrl == settings.serverUrl
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectProfile(profile) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (active) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = "当前使用",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(profile.name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                                    Text(
                                        text = profile.serverUrl,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (settings.profiles.size > 1) {
                                    IconButton(onClick = { onDeleteProfile(profile.id) }, modifier = Modifier.size(30.dp)) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "删除配置", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            Text(
                text = "外观与提醒",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("主题模式", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色").forEach { (k, label) ->
                        FilterChip(
                            selected = settings.themeMode == k,
                            onClick = { onSaveAppearance(k, settings.fontScale, settings.notifyOnComplete) },
                            label = { Text(label) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("字体大小", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("small" to "小", "normal" to "标准", "large" to "大").forEach { (k, label) ->
                        FilterChip(
                            selected = settings.fontScale == k,
                            onClick = { onSaveAppearance(settings.themeMode, k, settings.notifyOnComplete) },
                            label = { Text(label) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("任务完成通知提醒", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "后台长任务生成完毕时发送系统通知",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.notifyOnComplete,
                    onCheckedChange = { onSaveAppearance(settings.themeMode, settings.fontScale, it) },
                )
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
