package com.agymobile.app

import com.agymobile.app.data.AgyApiClient
import com.agymobile.app.data.ModelOption
import com.agymobile.app.data.SseEvent
import com.agymobile.app.data.normalizeServerUrl
import com.agymobile.app.ui.CodeHighlighter
import com.agymobile.app.ui.MarkdownBlock
import com.agymobile.app.ui.MarkdownParser
import com.agymobile.app.ui.MathFormatter
import com.agymobile.app.ui.formatShortModelLabel
import com.agymobile.app.ui.groupModelFamilies
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownAndClientTest {

    @Test
    fun normalizeServerUrlHandlesBareIpAndTrailingSlash() {
        assertEquals("http://100.64.1.2:8787", normalizeServerUrl("100.64.1.2:8787/"))
        assertEquals("https://agy.tailnet.ts.net", normalizeServerUrl("https://agy.tailnet.ts.net///"))
        assertEquals("", normalizeServerUrl("   "))
    }

    @Test
    fun markdownParserHandlesTableMathCodeBlockAndLists() {
        val sample = """
            # Title
            Intro paragraph with **bold**.

            | Col A | Col B |
            | --- | --- |
            | 1 | 2 |

            $$
            E = mc^2
            $$

            - First item
            1. Step one

            ```kotlin
            fun main() {
                println("hello")
        """.trimIndent()

        val blocks = MarkdownParser.parse(sample)
        assertTrue(blocks.any { it is MarkdownBlock.Heading })
        assertTrue(blocks.any { it is MarkdownBlock.Table && it.headers == listOf("Col A", "Col B") && it.rows.size == 1 })
        assertTrue(blocks.any { it is MarkdownBlock.MathBlock && it.expression == "E = mc^2" })
        assertTrue(blocks.any { it is MarkdownBlock.BulletItem })
        assertTrue(blocks.any { it is MarkdownBlock.OrderedItem })
        val codeBlock = blocks.last() as MarkdownBlock.CodeBlock
        assertEquals("kotlin", codeBlock.language)
        assertEquals(false, codeBlock.isClosed)

        val formattedMath = MathFormatter.format("""\alpha + \frac{1}{2} \le x^2""")
        assertTrue(formattedMath.contains("α"))
        assertTrue(formattedMath.contains("≤"))
        assertTrue(formattedMath.contains("²"))

        val highlighted = CodeHighlighter.highlight("def add(a, b):\n    return a + b # sum", "python")
        assertTrue(highlighted.spanStyles.size >= 4)
    }

    @Test
    fun apiClientParsesV02SseEventsAndMkdir() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val client = AgyApiClient()

            server.enqueue(
                MockResponse()
                    .setResponseCode(201)
                    .setBody("""{"entry":{"name":"demo","path":"/home/u/demo","is_dir":true}}""")
            )
            val created = client.createDirectory(baseUrl, "secret-token", "/home/u", "demo").getOrThrow()
            assertEquals("/home/u/demo", created.path)
            assertEquals("Bearer secret-token", server.takeRequest().getHeader("Authorization"))

            val sseBody = buildString {
                append(": keep-alive\n\n")
                append("id: 2\nevent: thinking\ndata: {\"seq\":2,\"text\":\"Checking files\"}\n\n")
                append("id: 3\nevent: tool\ndata: {\"seq\":3,\"name\":\"run_command\",\"summary\":\"ls\",\"label\":\"run_command (active)\"}\n\n")
                append("id: 4\nevent: delta\ndata: {\"seq\":4,\"text\":\"Hello world\"}\n\n")
                append("id: 5\nevent: done\ndata: {\"seq\":5}\n\n")
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody)
            )

            val events = client.streamRun(baseUrl, "secret-token", "run-1", afterSeq = 1).toList()
            val req = server.takeRequest()
            assertEquals("/api/runs/run-1/stream?after_seq=1", req.path)
            assertEquals(4, events.size)
            assertEquals(SseEvent.Thinking(2, "Checking files"), events[0])
            assertEquals(SseEvent.Tool(3, "run_command", "ls", "run_command (active)"), events[1])
            assertEquals(SseEvent.Delta(4, "Hello world"), events[2])
            assertEquals(SseEvent.Done(5), events[3])
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun modelFamilyGroupingAndDefaultLabelFormatting() {
        val raw = listOf(
            ModelOption("gemini-4-neon-high", "Gemini Neon (High)"),
            ModelOption("gemini-4-neon-low", "Gemini Neon (Low)"),
            ModelOption("gemini-4-neon-xhigh", "Gemini Neon (XHigh)"),
            ModelOption("claude-opus-5-5-medium", "Claude Opus 5.5 (Medium)"),
            ModelOption("claude-opus-5-5-low", "Claude Opus 5.5 (Low)"),
        )
        val families = groupModelFamilies(raw)
        assertEquals(2, families.size)
        assertEquals("Gemini Neon", families[0].name)
        assertEquals(listOf("Low", "High", "XHigh"), families[0].variants.map { it.tierLabel })
        assertEquals("Claude Opus 5.5", families[1].name)
        assertEquals(listOf("Low", "Medium"), families[1].variants.map { it.tierLabel })

        val defLabel = formatShortModelLabel(
            selectedModelId = "",
            availableModels = raw,
            serverDefaultModelId = "gemini-4-neon-high",
            serverDefaultModelLabel = "Gemini 4 Neon (High)",
        )
        assertEquals("Neon (High) · 默认", defLabel)

        val pickedLabel = formatShortModelLabel(
            selectedModelId = "claude-opus-5-5-medium",
            availableModels = raw,
            serverDefaultModelId = "gemini-4-neon-high",
            serverDefaultModelLabel = "Gemini 4 Neon (High)",
        )
        assertEquals("Opus 5.5 (Medium)", pickedLabel)
    }
}
