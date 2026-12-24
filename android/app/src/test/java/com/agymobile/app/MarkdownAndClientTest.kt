package com.agymobile.app

import com.agymobile.app.data.AgyApiClient
import com.agymobile.app.data.SseEvent
import com.agymobile.app.data.normalizeServerUrl
import com.agymobile.app.ui.MarkdownBlock
import com.agymobile.app.ui.MarkdownParser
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
    fun markdownParserHandlesStreamingUnclosedCodeBlockAndLists() {
        val sample = """
            # Title
            Intro paragraph with **bold**.

            - First item
            1. Step one

            ```kotlin
            fun main() {
                println("hello")
        """.trimIndent()

        val blocks = MarkdownParser.parse(sample)
        assertEquals(5, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Heading)
        assertTrue(blocks[1] is MarkdownBlock.Paragraph)
        assertTrue(blocks[2] is MarkdownBlock.BulletItem)
        assertTrue(blocks[3] is MarkdownBlock.OrderedItem)
        val codeBlock = blocks[4] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", codeBlock.language)
        assertEquals(false, codeBlock.isClosed)
        assertTrue(codeBlock.code.contains("println(\"hello\")"))
    }

    @Test
    fun apiClientParsesSseReplayStreamAndPing() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val client = AgyApiClient()

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"ok":true,"agy_mode":"auto","agy_model":"default"}""")
            )
            val ping = client.ping(baseUrl, "secret-token").getOrThrow()
            assertTrue(ping.ok)
            assertEquals("auto", ping.agyMode)
            assertEquals("Bearer secret-token", server.takeRequest().getHeader("Authorization"))

            val sseBody = buildString {
                append(": keep-alive\n\n")
                append("id: 3\nevent: status\ndata: {\"seq\":3,\"label\":\"Thinking...\"}\n\n")
                append("id: 4\nevent: delta\ndata: {\"seq\":4,\"text\":\"Hello \"}\n\n")
                append("id: 5\nevent: delta\ndata: {\"seq\":5,\"text\":\"world\"}\n\n")
                append("id: 6\nevent: done\ndata: {\"seq\":6}\n\n")
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody)
            )

            val events = client.streamRun(baseUrl, "secret-token", "run-1", afterSeq = 2).toList()
            val req = server.takeRequest()
            assertEquals("/api/runs/run-1/stream?after_seq=2", req.path)
            assertEquals(4, events.size)
            assertEquals(SseEvent.Status(3, "Thinking..."), events[0])
            assertEquals(SseEvent.Delta(4, "Hello "), events[1])
            assertEquals(SseEvent.Delta(5, "world"), events[2])
            assertEquals(SseEvent.Done(6), events[3])
        } finally {
            server.shutdown()
        }
    }
}
