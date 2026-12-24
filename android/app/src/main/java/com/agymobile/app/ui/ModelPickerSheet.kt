package com.agymobile.app.ui

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agymobile.app.data.ModelOption

data class ModelVariant(
    val id: String,
    val tierLabel: String,
    val fullLabel: String,
)

data class ModelFamily(
    val name: String,
    val variants: List<ModelVariant>,
)

private val TIER_ORDER = mapOf(
    "low" to 1,
    "medium" to 2,
    "high" to 3,
    "xhigh" to 4,
    "max" to 5,
    "neon" to 1,
    "carbon" to 2,
)

private val PAREN_TIER_REGEX = Regex("""^(.*?)\s*\(([^()]+)\)\s*$""")

/**
 * Groups flat `agy models` entries like "Gemini Neon (High)" / "Claude Opus 5.5 (Medium)"
 * into clean Model Families with their exact supported effort/variant sub-options.
 */
fun groupModelFamilies(models: List<ModelOption>): List<ModelFamily> {
    if (models.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, MutableList<ModelVariant>>()
    for (opt in models) {
        val label = opt.label.ifBlank { opt.id }.trim()
        val m = PAREN_TIER_REGEX.matchEntire(label)
        val familyName = m?.groupValues?.get(1)?.trim()?.ifBlank { label } ?: label
        val tier = m?.groupValues?.get(2)?.trim() ?: ""
        grouped.getOrPut(familyName) { mutableListOf() }
            .add(ModelVariant(id = opt.id, tierLabel = tier, fullLabel = label))
    }
    return grouped.map { (name, list) ->
        val sorted = list.sortedWith(
            compareBy<ModelVariant> { TIER_ORDER[it.tierLabel.lowercase()] ?: 50 }
                .thenBy { it.tierLabel.lowercase() }
        )
        ModelFamily(name = name, variants = sorted)
    }
}

fun formatShortModelLabel(
    selectedModelId: String,
    availableModels: List<ModelOption>,
    serverDefaultModelId: String,
    serverDefaultModelLabel: String,
): String {
    if (selectedModelId.isNotBlank()) {
        val label = availableModels.firstOrNull { it.id == selectedModelId }?.label
            ?: selectedModelId
        return label.replace("Gemini 4 ", "").replace("Gemini ", "").replace("Claude ", "")
    }
    val defLabel = availableModels.firstOrNull { it.id == serverDefaultModelId }?.label
        ?: serverDefaultModelLabel.takeIf { it.isNotBlank() && it != "default" }
    return if (defLabel != null) {
        val compact = defLabel.replace("Gemini 4 ", "").replace("Gemini ", "").replace("Claude ", "")
        "$compact · 默认"
    } else {
        "服务端默认"
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ModelPickerSheet(
    visible: Boolean,
    selectedModelId: String,
    selectedMode: String,
    serverDefaultModelId: String,
    serverDefaultModelLabel: String,
    serverDefaultMode: String,
    availableModels: List<ModelOption>,
    onSelectModel: (String) -> Unit,
    onSelectMode: (String) -> Unit,
    onOpenAdvancedParams: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptic = LocalHapticFeedback.current
    val families = remember(availableModels) { groupModelFamilies(availableModels) }

    val effectiveSelectedId = selectedModelId.ifBlank { serverDefaultModelId }
    val initialExpandedFamily = remember(families, effectiveSelectedId) {
        families.firstOrNull { fam -> fam.variants.any { it.id == effectiveSelectedId } }?.name
    }
    var expandedFamily by remember(visible, initialExpandedFamily) {
        mutableStateOf(initialExpandedFamily)
    }

    val effectiveMode = selectedMode.ifBlank { serverDefaultMode.ifBlank { "auto" } }
    val resolvedDefaultDisplay = remember(availableModels, serverDefaultModelId, serverDefaultModelLabel) {
        availableModels.firstOrNull { it.id == serverDefaultModelId }?.label
            ?: serverDefaultModelLabel.takeIf { it.isNotBlank() && it != "default" }
            ?: "跟随服务端配置"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 16.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "模型与执行模式",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        onOpenAdvancedParams()
                    },
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("会话高级设置", style = MaterialTheme.typography.labelLarge)
                }
            }

            // Compact Mode Segmented Strip at top of model sheet
            val modeOptions = listOf(
                "auto" to "Auto",
                "accept-edits" to "Accept Edits",
                "plan" to "Plan",
            )
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    modeOptions.forEach { (key, label) ->
                        val active = effectiveMode == key
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(
                                    if (active) MaterialTheme.colorScheme.surface else Color.Transparent
                                )
                                .then(
                                    if (active) {
                                        Modifier.border(
                                            width = 0.8.dp,
                                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
                                            shape = RoundedCornerShape(9.dp),
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectMode(key)
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (active) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Spacer(Modifier.height(8.dp))

            // Scrollable 2-level Model Family -> Tier list
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Server default shortcut row showing the REAL default model name
                val isUsingDefault = selectedModelId.isBlank()
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isUsingDefault) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            width = 1.dp,
                            color = if (isUsingDefault) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                            } else {
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                            },
                            shape = RoundedCornerShape(14.dp),
                        )
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectModel("")
                            onDismiss()
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "跟随服务端默认",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = "当前默认：$resolvedDefaultDisplay",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (isUsingDefault) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "已选中",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                // Grouped Model Families with inline expandable tier sub-menu
                families.forEach { family ->
                    val activeVariant = family.variants.firstOrNull { it.id == selectedModelId }
                    val defaultVariant = family.variants.firstOrNull { it.id == serverDefaultModelId }
                    val isSingleDirect = family.variants.size == 1 && family.variants.first().tierLabel.isBlank()
                    val isExpanded = !isSingleDirect && expandedFamily == family.name
                    val isSelectedFamily = activeVariant != null

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelectedFamily) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = if (isSelectedFamily) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                } else {
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                                },
                                shape = RoundedCornerShape(14.dp),
                            )
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (isSingleDirect) {
                                    onSelectModel(family.variants.first().id)
                                    onDismiss()
                                } else {
                                    expandedFamily = if (isExpanded) null else family.name
                                }
                            },
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = family.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isSelectedFamily) FontWeight.Bold else FontWeight.SemiBold,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                if (activeVariant != null && activeVariant.tierLabel.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                    ) {
                                        Text(
                                            text = activeVariant.tierLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                } else if (defaultVariant != null && isUsingDefault) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                    ) {
                                        Text(
                                            text = "默认 · ${defaultVariant.tierLabel}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                }

                                if (isSingleDirect) {
                                    if (isSelectedFamily) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "已选中",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = if (isExpanded) "收起档位" else "展开档位",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = isExpanded,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut(),
                            ) {
                                FlowRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    family.variants.forEach { v ->
                                        val isPicked = v.id == selectedModelId
                                        val isDefaultTier = v.id == serverDefaultModelId
                                        val chipText = buildString {
                                            append(v.tierLabel.ifBlank { v.fullLabel })
                                            if (isDefaultTier) append(" · 默认")
                                        }
                                        FilterChip(
                                            selected = isPicked,
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onSelectModel(v.id)
                                                onDismiss()
                                            },
                                            label = {
                                                Text(
                                                    text = chipText,
                                                    style = MaterialTheme.typography.labelLarge,
                                                )
                                            },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}
