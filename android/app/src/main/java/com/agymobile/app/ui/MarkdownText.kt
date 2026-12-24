package com.agymobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Splits streaming markdown into a finalized prefix (blocks before the last blank line outside
 * an open fenced code/math block) and an active tail so Compose only re-parses the growing tail.
 */
private fun splitStableStreamingPrefix(markdown: String): Pair<String, String> {
    if (markdown.length < 180) return "" to markdown
    val norm = markdown.replace("\r\n", "\n")
    var inFence = false
    var inMath = false
    var lastSafeSplit = -1
    var pos = 0
    while (pos < norm.length) {
        val nextNl = norm.indexOf('\n', pos).let { if (it == -1) norm.length else it }
        val trimmed = norm.substring(pos, nextNl).trim()
        if (inMath) {
            if (trimmed.endsWith("$$")) {
                inMath = false
            }
        } else if (trimmed.startsWith("```")) {
            inFence = !inFence
        } else if (!inFence && trimmed.startsWith("$$")) {
            if (!(trimmed.length > 4 && trimmed.endsWith("$$"))) {
                inMath = true
            }
        } else if (!inFence && trimmed.isEmpty()) {
            // Safe paragraph boundary right after this blank line
            val candidate = if (nextNl < norm.length) nextNl + 1 else nextNl
            if (candidate < norm.length) {
                lastSafeSplit = candidate
            }
        }
        pos = nextNl + 1
    }
    if (lastSafeSplit <= 0) return "" to markdown
    return norm.substring(0, lastSafeSplit) to norm.substring(lastSafeSplit)
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false,
) {
    val inlineCodeBg = MaterialTheme.colorScheme.surfaceVariant
    val linkColor = MaterialTheme.colorScheme.primary

    val blocks: List<MarkdownBlock> = if (isStreaming) {
        val (stablePrefix, activeTail) = remember(markdown) { splitStableStreamingPrefix(markdown) }
        val stableBlocks = remember(stablePrefix) { MarkdownParser.parse(stablePrefix) }
        val tailBlocks = remember(activeTail) { MarkdownParser.parse(activeTail) }
        remember(stableBlocks, tailBlocks) { stableBlocks + tailBlocks }
    } else if (markdown.length > 2200) {
        // Parse large historical messages off the Android main UI thread to eliminate first-open freezes/ANRs
        val parsed by produceState<List<MarkdownBlock>?>(initialValue = null, key1 = markdown) {
            value = withContext(Dispatchers.Default) { MarkdownParser.parse(markdown) }
        }
        parsed ?: listOf(MarkdownBlock.Paragraph(markdown.take(1200) + if (markdown.length > 1200) "…" else ""))
    } else {
        remember(markdown) { MarkdownParser.parse(markdown) }
    }

    val content: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            blocks.forEachIndexed { index, block ->
                val isLast = index == blocks.lastIndex
                val cursor = if (isStreaming && isLast) " ▍" else ""
                when (block) {
                    is MarkdownBlock.CodeBlock -> CodeBlockCard(
                        language = block.language,
                        code = block.code,
                        showStreamingCursor = isStreaming && isLast && !block.isClosed,
                    )

                    is MarkdownBlock.MathBlock -> MathBlockCard(expression = block.expression)

                    is MarkdownBlock.Table -> MarkdownTableCard(
                        headers = block.headers,
                        rows = block.rows,
                        inlineCodeBg = inlineCodeBg,
                        linkColor = linkColor,
                    )

                    is MarkdownBlock.Divider -> {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
                        )
                    }

                    is MarkdownBlock.Heading -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                            2 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                        }
                        val annotated = remember(block.text, cursor, inlineCodeBg, linkColor) {
                            buildInlineAnnotatedString(block.text + cursor, inlineCodeBg, linkColor)
                        }
                        Text(
                            text = annotated,
                            style = style,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(top = if (index > 0) 4.dp else 0.dp),
                        )
                    }

                    is MarkdownBlock.BulletItem -> {
                        val annotated = remember(block.text, cursor, inlineCodeBg, linkColor) {
                            buildInlineAnnotatedString(block.text + cursor, inlineCodeBg, linkColor)
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "•",
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 4.dp, end = 10.dp),
                            )
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    is MarkdownBlock.OrderedItem -> {
                        val annotated = remember(block.text, cursor, inlineCodeBg, linkColor) {
                            buildInlineAnnotatedString(block.text + cursor, inlineCodeBg, linkColor)
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = block.marker,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 2.dp, end = 8.dp),
                            )
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    is MarkdownBlock.Quote -> {
                        val annotated = remember(block.text, cursor, inlineCodeBg, linkColor) {
                            buildInlineAnnotatedString(block.text + cursor, inlineCodeBg, linkColor)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(22.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    is MarkdownBlock.Paragraph -> {
                        val annotated = remember(block.text, cursor, inlineCodeBg, linkColor) {
                            buildInlineAnnotatedString(block.text + cursor, inlineCodeBg, linkColor)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }

    // SelectionContainer inside LazyColumn triggers severe main-thread layout stalls on huge multi-block messages;
    // enable free text selection for short finalized messages, while all messages & code blocks have 1-tap copy buttons.
    if (isStreaming || markdown.length > 2400 || blocks.size > 16) {
        Box(modifier = modifier) { content() }
    } else {
        SelectionContainer(modifier = modifier) { content() }
    }
}

@Composable
private fun MathBlockCard(expression: String) {
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }
    val formatted = remember(expression) { MathFormatter.format(expression) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(12.dp)),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
            ) {
                Text(
                    text = formatted,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = FontFamily.Serif,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    clipboard.setText(AnnotatedString(expression))
                    copied = true
                },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                    contentDescription = "复制公式",
                    tint = if (copied) Color(0xFF22C55E) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableCard(
    headers: List<String>,
    rows: List<List<String>>,
    inlineCodeBg: Color,
    linkColor: Color,
) {
    val borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
    val headerBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
    val altRowBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .horizontalScroll(rememberScrollState()),
    ) {
        Column {
            Row(modifier = Modifier.background(headerBg)) {
                headers.forEach { header ->
                    Text(
                        text = buildInlineAnnotatedString(header, inlineCodeBg, linkColor),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .widthIn(min = 104.dp, max = 240.dp)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }
            rows.forEachIndexed { rIdx, row ->
                HorizontalDivider(color = borderColor)
                Row(modifier = Modifier.background(if (rIdx % 2 == 1) altRowBg else Color.Transparent)) {
                    val colCount = maxOf(headers.size, row.size)
                    for (c in 0 until colCount) {
                        val cell = row.getOrElse(c) { "" }
                        Text(
                            text = buildInlineAnnotatedString(cell, inlineCodeBg, linkColor),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .widthIn(min = 104.dp, max = 240.dp)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(
    language: String,
    code: String,
    showStreamingCursor: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }
    val displayCode = if (showStreamingCursor) "${code}▍" else code
    val highlighted = remember(displayCode, language) { CodeHighlighter.highlight(displayCode, language) }
    val lineCount = remember(code) { if (code.isEmpty()) 0 else code.count { it == '\n' } + 1 }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF252B37), RoundedCornerShape(14.dp)),
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF0E1117),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF161B24))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = language.ifBlank { "code" },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFFB4BFCE),
                        fontFamily = FontFamily.Monospace,
                    )
                    if (lineCount > 1) {
                        Text(
                            text = "$lineCount 行",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF6B788E),
                        )
                    }
                }
                TextButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    },
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "Copy code",
                        tint = if (copied) Color(0xFF4ADE80) else Color(0xFFD0D6E2),
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (copied) "已复制" else "复制",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (copied) Color(0xFF4ADE80) else Color(0xFFD0D6E2),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                    ),
                )
            }
        }
    }
}

private val inlineTokenRegex = Regex(
    pattern = "(`[^`]+`|\\*\\*[^*]+\\*\\*|\\*[^*]+\\*|\\$[^$\\n]+\\$|\\[[^\\]]+\\]\\([^)]+\\))",
)

private fun buildInlineAnnotatedString(
    text: String,
    inlineCodeBg: Color,
    linkColor: Color,
): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    for (match in inlineTokenRegex.findAll(text)) {
        if (match.range.first > cursor) {
            append(text.substring(cursor, match.range.first))
        }
        val token = match.value
        when {
            token.startsWith("`") && token.endsWith("`") -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = inlineCodeBg,
                        fontSize = 13.5.sp,
                    )
                ) {
                    append(" ${token.substring(1, token.length - 1)} ")
                }
            }

            token.startsWith("**") && token.endsWith("**") -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                    append(token.substring(2, token.length - 2))
                }
            }

            token.startsWith("*") && token.endsWith("*") -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(token.substring(1, token.length - 1))
                }
            }

            token.startsWith("$") && token.endsWith("$") && token.length > 2 -> {
                withStyle(SpanStyle(fontFamily = FontFamily.Serif)) {
                    append(MathFormatter.format(token.substring(1, token.length - 1)))
                }
            }

            token.startsWith("[") -> {
                val closeBracket = token.indexOf("](")
                val label = if (closeBracket > 1) token.substring(1, closeBracket) else token
                val url = if (closeBracket > 1) token.substring(closeBracket + 2, token.length - 1) else ""
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline,
                                )
                            ),
                        )
                    ) {
                        append(label)
                    }
                } else {
                    withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) {
                        append(label)
                    }
                }
            }

            else -> append(token)
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        append(text.substring(cursor))
    }
}
