package com.agymobile.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PingResponse(
    val ok: Boolean = false,
    @SerialName("agy_mode") val agyMode: String = "default",
    @SerialName("agy_model") val agyModel: String = "default",
)

@Serializable
data class SessionSummary(
    val id: String,
    val title: String,
    @SerialName("agy_conversation_id") val agyConversationId: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("active_run_id") val activeRunId: String? = null,
    @SerialName("active_run_status") val activeRunStatus: String? = null,
    @SerialName("last_message_preview") val lastMessagePreview: String = "",
)

@Serializable
data class SessionsResponse(
    val sessions: List<SessionSummary> = emptyList(),
)

@Serializable
data class CreateSessionRequest(
    val title: String? = null,
)

@Serializable
data class CreateSessionResponse(
    val session: SessionSummary,
)

@Serializable
data class MessageDto(
    val id: String,
    @SerialName("session_id") val sessionId: String,
    val role: String,
    val content: String,
    val status: String,
    @SerialName("run_id") val runId: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class RunDto(
    val id: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("assistant_message_id") val assistantMessageId: String,
    val status: String,
    @SerialName("last_seq") val lastSeq: Int = 0,
    val error: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("finished_at") val finishedAt: String? = null,
)

@Serializable
data class SessionDetailResponse(
    val session: SessionSummary,
    val messages: List<MessageDto> = emptyList(),
    @SerialName("active_run") val activeRun: RunDto? = null,
)

@Serializable
data class SendMessageRequest(
    val content: String,
)

@Serializable
data class SendMessageResponse(
    @SerialName("user_message") val userMessage: MessageDto,
    @SerialName("assistant_message") val assistantMessage: MessageDto,
    val run: RunDto,
)

@Serializable
data class CancelRunResponse(
    @SerialName("run_id") val runId: String,
    val cancelled: Boolean,
)

@Serializable
data class ErrorDetailResponse(
    val detail: String? = null,
)

@Serializable
internal data class SseDeltaPayload(
    val seq: Int = 0,
    val text: String = "",
)

@Serializable
internal data class SseStatusPayload(
    val seq: Int = 0,
    val label: String = "",
)

@Serializable
internal data class SseTerminalPayload(
    val seq: Int = 0,
    val message: String? = null,
)

sealed interface SseEvent {
    data class Delta(val seq: Int, val text: String) : SseEvent
    data class Status(val seq: Int, val label: String) : SseEvent
    data class Done(val seq: Int) : SseEvent
    data class Error(val seq: Int, val message: String) : SseEvent
    data class Cancelled(val seq: Int, val message: String) : SseEvent
    data class TransportFailure(val message: String) : SseEvent
}
