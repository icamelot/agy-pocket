package com.agymobile.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.app.data.ModelOption

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionParamsSheet(
    visible: Boolean,
    title: String,
    workdir: String,
    addDirs: List<String>,
    selectedModel: String,
    selectedMode: String,
    serverDefaultModelLabel: String,
    sandbox: Boolean?,
    pinned: Boolean,
    hasActiveSession: Boolean,
    availableModels: List<ModelOption>,
    onOpenModelPicker: () -> Unit,
    onPickWorkdir: () -> Unit,
    onPickAddDir: () -> Unit,
    onRemoveAddDir: (String) -> Unit,
    onApply: (
        title: String,
        sandbox: Boolean?,
        pinned: Boolean,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editTitle by remember(title) { mutableStateOf(title) }
    var sb by remember(sandbox) { mutableStateOf(sandbox) }
    var pin by remember(pinned) { mutableStateOf(pinned) }

    val modelSummary = remember(selectedModel, availableModels, serverDefaultModelLabel) {
        if (selectedModel.isNotBlank()) {
            availableModels.firstOrNull { it.id == selectedModel }?.label ?: selectedModel
        } else {
            val def = serverDefaultModelLabel.takeIf { it.isNotBlank() && it != "default" } ?: "服务端默认"
            "$def (默认)"
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "会话设置与运行路径",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            )

            if (hasActiveSession) {
                OutlinedTextField(
                    value = editTitle,
                    onValueChange = { editTitle = it },
                    label = { Text("会话名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Quick link to lightweight Model & Mode Picker
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("模型与执行模式", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "$modelSummary · ${selectedMode.ifBlank { "auto" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenModelPicker()
                    },
                ) {
                    Text("切换模型")
                }
            }

            HorizontalDivider()

            // Working directory selector
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("运行目录 (cwd)", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = workdir.ifBlank { "默认目录" },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = onPickWorkdir) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("选择 / 新建")
                    }
                }
            }

            // Extra --add-dir directories
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("附加目录 (--add-dir)", style = MaterialTheme.typography.labelLarge)
                    OutlinedButton(onClick = onPickAddDir) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("挂载目录")
                    }
                }
                addDirs.forEach { dir ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = dir,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onRemoveAddDir(dir) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "移除", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            HorizontalDivider()

            // Sandbox policy (inherit server default | force on | force off)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("沙箱模式 (--sandbox)", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = sb == null,
                        onClick = { sb = null },
                        label = { Text("跟随服务端默认") },
                    )
                    FilterChip(
                        selected = sb == true,
                        onClick = { sb = true },
                        label = { Text("开启沙箱") },
                    )
                    FilterChip(
                        selected = sb == false,
                        onClick = { sb = false },
                        label = { Text("关闭沙箱") },
                    )
                }
            }

            if (hasActiveSession) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("置顶 / 收藏此会话", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = pin, onCheckedChange = { pin = it })
                }
            }

            Button(
                onClick = {
                    onApply(editTitle, sb, pin)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("保存设置")
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}
