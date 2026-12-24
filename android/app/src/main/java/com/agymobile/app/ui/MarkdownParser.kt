package com.agymobile.app.ui

sealed interface MarkdownBlock {
    data class CodeBlock(
        val language: String,
        val code: String,
        val isClosed: Boolean,
    ) : MarkdownBlock

    data class MathBlock(val expression: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class BulletItem(val text: String) : MarkdownBlock
    data class OrderedItem(val marker: String, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class Divider(val raw: String = "---") : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
}

object MarkdownParser {
    private val orderedRegex = Regex("^(\\d+\\.)\\s+(.*)$")
    private val headingRegex = Regex("^(#{1,4})\\s+(.*)$")
    private val dividerRegex = Regex("^([-*_]{3,})\\s*$")
    private val tableSepRegex = Regex("^\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)+\\|?$")

    private fun splitTableRow(line: String): List<String> {
        val trimmed = line.trim().removePrefix("|").removeSuffix("|")
        return trimmed.split("|").map { it.trim() }
    }

    fun parse(markdown: String): List<MarkdownBlock> {
        if (markdown.isEmpty()) return emptyList()
        val lines = markdown.replace("\r\n", "\n").split("\n")
        val blocks = mutableListOf<MarkdownBlock>()
        val paragraphLines = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                blocks.add(MarkdownBlock.Paragraph(paragraphLines.joinToString("\n")))
                paragraphLines.clear()
            }
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()

            // Fenced code block (tolerates unclosed fence while streaming)
            if (trimmed.startsWith("```")) {
                flushParagraph()
                val lang = trimmed.removePrefix("```").trim()
                val codeLines = mutableListOf<String>()
                var closed = false
                i++
                while (i < lines.size) {
                    if (lines[i].trimStart().startsWith("```")) {
                        closed = true
                        i++
                        break
                    }
                    codeLines.add(lines[i])
                    i++
                }
                blocks.add(
                    MarkdownBlock.CodeBlock(
                        language = lang,
                        code = codeLines.joinToString("\n"),
                        isClosed = closed,
                    )
                )
                continue
            }

            // Display math block $$...$$
            if (trimmed.startsWith("$$")) {
                flushParagraph()
                if (trimmed.length > 4 && trimmed.endsWith("$$")) {
                    blocks.add(MarkdownBlock.MathBlock(trimmed.removePrefix("$$").removeSuffix("$$").trim()))
                    i++
                } else {
                    val mathLines = mutableListOf<String>()
                    val firstRest = trimmed.removePrefix("$$").trim()
                    if (firstRest.isNotEmpty()) mathLines.add(firstRest)
                    i++
                    while (i < lines.size) {
                        val t = lines[i].trim()
                        if (t.endsWith("$$")) {
                            val before = t.removeSuffix("$$").trim()
                            if (before.isNotEmpty()) mathLines.add(before)
                            i++
                            break
                        }
                        mathLines.add(lines[i])
                        i++
                    }
                    blocks.add(MarkdownBlock.MathBlock(mathLines.joinToString("\n").trim()))
                }
                continue
            }

            if (line.isBlank()) {
                flushParagraph()
                i++
                continue
            }

            // Markdown table: header | header followed by |---|---|
            if (line.contains("|") && i + 1 < lines.size && tableSepRegex.matches(lines[i + 1].trim())) {
                flushParagraph()
                val headers = splitTableRow(line)
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].contains("|") && lines[i].isNotBlank()) {
                    rows.add(splitTableRow(lines[i]))
                    i++
                }
                blocks.add(MarkdownBlock.Table(headers = headers, rows = rows))
                continue
            }

            if (dividerRegex.matches(trimmed)) {
                flushParagraph()
                blocks.add(MarkdownBlock.Divider())
                i++
                continue
            }

            val headingMatch = headingRegex.matchEntire(trimmed)
            if (headingMatch != null) {
                flushParagraph()
                blocks.add(
                    MarkdownBlock.Heading(
                        level = headingMatch.groupValues[1].length,
                        text = headingMatch.groupValues[2].trim(),
                    )
                )
                i++
                continue
            }

            if (trimmed.startsWith(">")) {
                flushParagraph()
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    quoteLines.add(lines[i].trimStart().removePrefix(">").trimStart())
                    i++
                }
                blocks.add(MarkdownBlock.Quote(quoteLines.joinToString("\n")))
                continue
            }

            if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                flushParagraph()
                blocks.add(MarkdownBlock.BulletItem(trimmed.drop(2).trim()))
                i++
                continue
            }

            val orderedMatch = orderedRegex.matchEntire(trimmed)
            if (orderedMatch != null) {
                flushParagraph()
                blocks.add(
                    MarkdownBlock.OrderedItem(
                        marker = orderedMatch.groupValues[1],
                        text = orderedMatch.groupValues[2].trim(),
                    )
                )
                i++
                continue
            }

            paragraphLines.add(line)
            i++
        }

        flushParagraph()
        return blocks
    }
}
