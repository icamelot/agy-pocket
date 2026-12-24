package com.agymobile.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agymobile.app.data.ToolCallSummary

@Composable
fun BreathingDot(
    color: Color = MaterialTheme.colorScheme.primary,
    sizeDp: Int = 8,
) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseAlpha",
    )
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun AgentStepCard(
    messageId: String,
    thinking: String,
    toolCalls: List<ToolCallSummary>,
    isStreaming: Boolean,
    isWaitingForText: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (thinking.isBlank() && toolCalls.isEmpty()) return

    var userToggled by remember(messageId) { mutableStateOf<Boolean?>(null) }
    val expanded = userToggled ?: (isStreaming && isWaitingForText)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.65f),
                shape = RoundedCornerShape(14.dp),
            )
            .clip(RoundedCornerShape(14.dp))
            .clickable { userToggled = !expanded },
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isStreaming) {
                    BreathingDot(color = MaterialTheme.colorScheme.primary, sizeDp = 8)
                } else {
                    Icon(
                        imageVector = if (toolCalls.isNotEmpty()) Icons.Default.Terminal else Icons.Default.Psychology,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                val summary = buildString {
                    if (isStreaming && isWaitingForText && toolCalls.isNotEmpty()) {
                        val last = toolCalls.last()
                        append("正在执行 ${last.name}")
                        if (toolCalls.size > 1) append(" (共 ${toolCalls.size} 步)")
                    } else {
                        if (thinking.isNotBlank()) append("思考过程")
                        if (thinking.isNotBlank() && toolCalls.isNotEmpty()) append(" · ")
                        if (toolCalls.isNotEmpty()) append("${toolCalls.size} 次工具调用")
                    }
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起步骤" else "展开步骤",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

                    if (thinking.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = thinking,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    if (toolCalls.isNotEmpty()) {
                        var showAllTools by remember(messageId) { mutableStateOf(false) }
                        val maxInitialTools = 15
                        val hiddenCount = (toolCalls.size - maxInitialTools).coerceAtLeast(0)
                        val visibleTools = if (showAllTools || hiddenCount == 0) {
                            toolCalls
                        } else {
                            toolCalls.takeLast(maxInitialTools)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!showAllTools && hiddenCount > 0) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { showAllTools = true },
                                ) {
                                    Text(
                                        text = "展开更早的 $hiddenCount 次工具调用 (共 ${toolCalls.size} 次)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    )
                                }
                            }
                            visibleTools.forEachIndexed { idx, tc ->
                                ToolCallStepRow(index = idx, toolCall = tc)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolCallStepRow(
    index: Int,
    toolCall: ToolCallSummary,
) {
    var showOutput by remember(index, toolCall.name) { mutableStateOf(false) }
    val hasOutput = toolCall.output.isNotBlank()

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (hasOutput) Modifier.clickable { showOutput = !showOutput } else Modifier),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = iconForTool(toolCall.name),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = toolCall.name,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (toolCall.summary.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = toolCall.summary,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (hasOutput) {
                    Icon(
                        imageVector = if (showOutput) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            AnimatedVisibility(visible = showOutput && hasOutput) {
                Column {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF0E1117),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = toolCall.output,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                            ),
                            color = Color(0xFFCBD5E1),
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun iconForTool(name: String): ImageVector {
    val n = name.lowercase()
    return when {
        "command" in n || "bash" in n || "exec" in n || "shell" in n -> Icons.Default.Terminal
        "search" in n || "grep" in n || "find" in n -> Icons.Default.Search
        "file" in n || "read" in n || "write" in n || "edit" in n -> Icons.Default.Description
        else -> Icons.Default.Build
    }
}
