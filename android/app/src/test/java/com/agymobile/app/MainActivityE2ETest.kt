package com.agymobile.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
            private var createdFolder = false

            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization")
                if (auth != "Bearer test-mobile-token") {
                    return MockResponse().setResponseCode(401).setBody("""{"detail":"Invalid auth token"}""")
                }
                val path = request.path.orEmpty()
                return when {
                    path == "/api/ping" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"version":"0.2.0","agy_mode":"auto","agy_model":"default","default_workdir":"/home/demo"}""")

                    path.startsWith("/api/meta/models") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"models":[{"id":"gemini-4-neon-high","label":"Gemini Neon (High)"}]}""")

                    path.startsWith("/api/meta/commands") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"commands":[{"name":"/plan","description":"Plan first","source":"builtin"}]}""")

                    path.startsWith("/api/projects") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"projects":[{"id":"p1","name":"demo","path":"/home/demo","pinned":true,"session_count":1}],"default_workdir":"/home/demo"}""")

                    path.startsWith("/api/fs/list") -> {
                        val entries = if (createdFolder) {
                            """[{"name":"my-app","path":"/home/demo/my-app","is_dir":true}]"""
                        } else {
                            "[]"
                        }
                        val curPath = if (path.contains("my-app")) "/home/demo/my-app" else "/home/demo"
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"path":"$curPath","parent":null,"roots":["/home/demo"],"entries":$entries}""")
                    }

                    path == "/api/fs/mkdir" && request.method == "POST" -> {
                        createdFolder = true
                        MockResponse()
                            .setResponseCode(201)
                            .setBody("""{"entry":{"name":"my-app","path":"/home/demo/my-app","is_dir":true}}""")
                    }

                    path.startsWith("/api/sessions") && !path.contains("/messages") && request.method == "GET" && !path.startsWith("/api/sessions/sess-1") -> {
                        val listJson = if (createdSession) {
                            """{"sessions":[{"id":"sess-1","title":"Hello AGY","workdir":"/home/demo","project_name":"demo","source":"mobile","last_message_preview":"Done"}]}"""
                        } else {
                            """{"sessions":[]}"""
                        }
                        MockResponse().setResponseCode(200).setBody(listJson)
                    }

                    path == "/api/sessions" && request.method == "POST" -> {
                        createdSession = true
                        MockResponse()
                            .setResponseCode(201)
                            .setBody("""{"session":{"id":"sess-1","title":"New Chat","workdir":"/home/demo","project_name":"demo","source":"mobile"}}""")
                    }

                    path == "/api/sessions/sess-1/messages" && request.method == "POST" -> {
                        sentMessage = true
                        MockResponse()
                            .setResponseCode(202)
                            .setBody(
                                """{
                                  "queued":false,
                                  "session_id":"sess-1",
                                  "user_message":{"id":"m-user-1","session_id":"sess-1","role":"user","content":"Hello AGY","status":"done"},
                                  "assistant_message":{"id":"m-asst-1","session_id":"sess-1","role":"assistant","content":"","status":"streaming","run_id":"run-1"},
                                  "run":{"id":"run-1","session_id":"sess-1","assistant_message_id":"m-asst-1","status":"running","last_seq":0}
                                }""".trimIndent()
                            )
                    }

                    path.startsWith("/api/runs/run-1/stream") -> {
                        val sseBody = buildString {
                            append("id: 1\nevent: thinking\ndata: {\"seq\":1,\"text\":\"Planning answer\"}\n\n")
                            append("id: 2\nevent: tool\ndata: {\"seq\":2,\"name\":\"read_file\",\"summary\":\"README.md\",\"label\":\"read_file\"}\n\n")
                            append("id: 3\nevent: delta\ndata: {\"seq\":3,\"text\":\"Here is a snippet:\\n\\n```python\\nprint('ok')\\n```\"}\n\n")
                            append("id: 4\nevent: done\ndata: {\"seq\":4}\n\n")
                        }
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "text/event-stream")
                            .setBody(sseBody)
                    }

                    path == "/api/sessions/sess-1" && request.method == "GET" -> {
                        val msgs = if (sentMessage) {
                            """[
                                {"id":"m-user-1","session_id":"sess-1","role":"user","content":"Hello AGY","status":"done"},
                                {"id":"m-asst-1","session_id":"sess-1","role":"assistant","content":"Here is a snippet:\\n\\n```python\\nprint('ok')\\n```","thinking":"Planning answer","tool_calls":[{"name":"read_file","summary":"README.md"}],"status":"done","run_id":"run-1"}
                            ]"""
                        } else {
                            "[]"
                        }
                        MockResponse()
                            .setResponseCode(200)
                            .setBody(
                                """{
                                  "session":{"id":"sess-1","title":"Hello AGY","workdir":"/home/demo","project_name":"demo","source":"mobile"},
                                  "messages":$msgs,
                                  "active_run":null,
                                  "queued_messages":[],
                                  "is_external_running":false,
                                  "artifacts_count":0,
                                  "subagents_count":0
                                }""".trimIndent()
                            )
                    }

                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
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
    fun configureBackendSendPromptAndRenderThinkingToolsAndCodeBlock() {
        val baseUrl = server.url("").toString().trimEnd('/')

        // 1. Fresh launch opens SettingsScreen
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("后端连接与外观设置").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("后端地址 (Tailscale IP:端口)").performTextInput(baseUrl)
        composeRule.onNodeWithText("Auth Token").performTextInput("test-mobile-token")

        // 2. Test connection verifies /api/ping + Bearer auth
        composeRule.onNodeWithText("测试连接").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("连接成功", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // 3. Save settings transitions to ChatScreen
        composeRule.onNodeWithText("保存并进入").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("发送消息给 agy...", substring = true).fetchSemanticsNodes().isNotEmpty()
        }

        // 4. Send message and verify streamed Thinking/Tools collapsible card + Python code card renders cleanly
        composeRule.onNodeWithText("发送消息给 agy...", substring = true).performTextInput("Hello AGY")
        composeRule.onNodeWithContentDescription("发送").performClick()

        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithText("print('ok')", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("python").assertIsDisplayed()
        composeRule.onNodeWithText("思考过程 · 1 次工具调用").assertIsDisplayed()
    }
}
