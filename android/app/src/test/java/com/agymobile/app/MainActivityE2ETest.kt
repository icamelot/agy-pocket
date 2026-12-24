package com.agymobile.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityE2ETest {

    private lateinit var server: MockWebServer

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            private var createdSession = false
            private var sentMessage = false
            private var streamCount = 0

            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization")
                if (auth != "Bearer test-mobile-token") {
                    return MockResponse().setResponseCode(401).setBody("""{"detail":"Invalid auth token"}""")
                }
                val path = request.path.orEmpty()
                return when {
                    path == "/api/ping" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"agy_mode":"auto","agy_model":"default"}""")

                    path == "/api/sessions" && request.method == "GET" -> {
                        val listJson = if (createdSession) {
                            """{"sessions":[{"id":"sess-1","title":"Hello AGY","created_at":"2026-12-23T00:00:00Z","updated_at":"2026-12-23T00:00:00Z","last_message_preview":"Recovered answer"}]}"""
                        } else {
                            """{"sessions":[]}"""
                        }
                        MockResponse().setResponseCode(200).setBody(listJson)
                    }

                    path == "/api/sessions" && request.method == "POST" -> {
                        createdSession = true
                        MockResponse()
                            .setResponseCode(201)
                            .setBody("""{"session":{"id":"sess-1","title":"New Chat","created_at":"2026-12-23T00:00:00Z","updated_at":"2026-12-23T00:00:00Z"}}""")
                    }

                    path == "/api/sessions/sess-1/messages" && request.method == "POST" -> {
                        sentMessage = true
                        MockResponse()
                            .setResponseCode(202)
                            .setBody(
                                """{
                                  "user_message":{"id":"m-user-1","session_id":"sess-1","role":"user","content":"Hello AGY","status":"done"},
                                  "assistant_message":{"id":"m-asst-1","session_id":"sess-1","role":"assistant","content":"","status":"streaming","run_id":"run-1"},
                                  "run":{"id":"run-1","session_id":"sess-1","assistant_message_id":"m-asst-1","status":"running","last_seq":0}
                                }""".trimIndent()
                            )
                    }

                    path.startsWith("/api/runs/run-1/stream") -> {
                        streamCount++
                        val sseBody = buildString {
                            append("id: 1\nevent: status\ndata: {\"seq\":1,\"label\":\"Thinking...\"}\n\n")
                            append("id: 2\nevent: delta\ndata: {\"seq\":2,\"text\":\"Here is a snippet:\\n\\n```python\\nprint('ok')\\n```\"}\n\n")
                            append("id: 3\nevent: done\ndata: {\"seq\":3}\n\n")
                        }
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "text/event-stream")
                            .setBody(sseBody)
                    }

                    path == "/api/sessions/sess-1" && request.method == "GET" -> {
                        val content = if (sentMessage) {
                            "Here is a snippet:\\n\\n```python\\nprint('ok')\\n```"
                        } else {
                            ""
                        }
                        val msgs = if (sentMessage) {
                            """[
                                {"id":"m-user-1","session_id":"sess-1","role":"user","content":"Hello AGY","status":"done"},
                                {"id":"m-asst-1","session_id":"sess-1","role":"assistant","content":"$content","status":"done","run_id":"run-1"}
                            ]"""
                        } else {
                            "[]"
                        }
                        MockResponse()
                            .setResponseCode(200)
                            .setBody(
                                """{
                                  "session":{"id":"sess-1","title":"Hello AGY"},
                                  "messages":$msgs,
                                  "active_run":null
                                }""".trimIndent()
                            )
                    }

                    else -> MockResponse().setResponseCode(404).setBody("""{"detail":"not found"}""")
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun configureBackendSendPromptAndRenderMarkdownCodeBlock() {
        val baseUrl = server.url("").toString().trimEnd('/')

        // 1. Fresh launch opens SettingsScreen
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("后端连接设置").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("后端地址 (Tailscale IP:端口)").performTextInput(baseUrl)
        composeRule.onNodeWithText("Auth Token").performTextInput("test-mobile-token")

        // 2. Test connection verifies /api/ping + Bearer auth
        composeRule.onNodeWithText("测试连接").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("连接成功", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // 3. Save settings transitions to ChatScreen
        composeRule.onNodeWithText("保存并进入").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("发送消息给 agy...").fetchSemanticsNodes().isNotEmpty()
        }

        // 4. Send message and verify streamed Markdown + Python code card renders cleanly
        composeRule.onNodeWithText("发送消息给 agy...").performTextInput("Hello AGY")
        composeRule.onNodeWithContentDescription("发送").performClick()

        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithText("print('ok')", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("python").assertIsDisplayed()
        composeRule.onNodeWithText("复制").assertIsDisplayed()
    }
}
