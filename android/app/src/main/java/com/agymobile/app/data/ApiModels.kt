package com.agymobile.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PingResponse(
    val ok: Boolean = false,
    val version: String = "",
    @SerialName("agy_mode") val agyMode: String = "default",
    @SerialName("agy_model") val agyModel: String = "default",
    @SerialName("default_model_id") val defaultModelId: String = "",
    @SerialName("default_model_label") val defaultModelLabel: String = "",
    @SerialName("default_workdir") val defaultWorkdir: String = "",
    @SerialName("remote_control_active") val remoteControlActive: Boolean = false,
    @SerialName("remote_control_instance") val remoteControlInstance: String = "",
)

@Serializable
data class ProjectDto(
    val id: String = "",
    val name: String,
    val path: String,
    val pinned: Boolean = false,
    @SerialName("session_count") val sessionCount: Int = 0,
    @SerialName("running_count") val runningCount: Int = 0,
    @SerialName("last_activity") val lastActivity: String = "",
)

@Serializable
data class ProjectsResponse(
    val projects: List<ProjectDto> = emptyList(),
    @SerialName("default_workdir") val defaultWorkdir: String = "",
)

@Serializable
data class CreateProjectRequest(
    val path: String,
    val name: String? = null,
    val pinned: Boolean = true,
)

@Serializable
data class CreateProjectResponse(
    val project: ProjectDto,
)

@Serializable
data class FsEntryDto(
    val name: String,
    val path: String,
    @SerialName("is_dir") val isDir: Boolean,
    val size: Long = 0,
    @SerialName("modified_at") val modifiedAt: String = "",
)

@Serializable
data class FsListResponse(
    val path: String,
    val parent: String? = null,
    val roots: List<String> = emptyList(),
    val entries: List<FsEntryDto> = emptyList(),
)

@Serializable
data class MkdirRequest(
    @SerialName("parent_path") val parentPath: String,
    val name: String,
)

@Serializable
data class MkdirResponse(
    val entry: FsEntryDto,
)

@Serializable
data class FileSearchItem(
    val name: String,
    @SerialName("rel_path") val relPath: String,
    val path: String,
    @SerialName("is_dir") val isDir: Boolean = false,
)

@Serializable
data class FileSearchResponse(
    val files: List<FileSearchItem> = emptyList(),
    val workdir: String = "",
)

@Serializable
data class GitFileStatus(
    val status: String,
    val path: String,
)

@Serializable
data class GitDiffResponse(
    @SerialName("is_git_repo") val isGitRepo: Boolean = false,
    val workdir: String = "",
    val branch: String = "",
    val files: List<GitFileStatus> = emptyList(),
    val diff: String = "",
    val truncated: Boolean = false,
)

@Serializable
data class ModelOption(
    val id: String,
    val label: String,
)

@Serializable
data class ModelsResponse(
    val models: List<ModelOption> = emptyList(),
    @SerialName("default_model_id") val defaultModelId: String = "",
    @SerialName("default_model_label") val defaultModelLabel: String = "",
    @SerialName("default_mode") val defaultMode: String = "",
)

@Serializable
data class UsageBucket(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val window: String = "",
    @SerialName("remaining_fraction") val remainingFraction: Double = 1.0,
    @SerialName("reset_time") val resetTime: String = "",
)

@Serializable
data class UsageGroup(
    val name: String = "",
    val description: String = "",
    val buckets: List<UsageBucket> = emptyList(),
)

@Serializable
data class UsageResponse(
    val ok: Boolean = false,
    val error: String = "",
    val description: String = "",
    val groups: List<UsageGroup> = emptyList(),
    @SerialName("raw_text") val rawText: String = "",
    @SerialName("fetched_at") val fetchedAt: String = "",
)

@Serializable
data class CommandItem(
    val name: String,
    val description: String = "",
    val source: String = "builtin",
)

@Serializable
data class CommandsResponse(
    val commands: List<CommandItem> = emptyList(),
)

@Serializable
data class EnvironmentResponse(
    @SerialName("mcp_text") val mcpText: String = "",
    @SerialName("plugins_text") val pluginsText: String = "",
    val skills: List<CommandItem> = emptyList(),
    @SerialName("allowed_roots") val allowedRoots: List<String> = emptyList(),
    @SerialName("default_workdir") val defaultWorkdir: String = "",
    @SerialName("default_mode") val defaultMode: String = "",
    @SerialName("default_model") val defaultModel: String = "",
    @SerialName("default_model_id") val defaultModelId: String = "",
    @SerialName("remote_control_active") val remoteControlActive: Boolean = false,
    @SerialName("remote_control_instance") val remoteControlInstance: String = "",
    @SerialName("fetched_at") val fetchedAt: String = "",
)

@Serializable
data class ToolCallSummary(
    val name: String,
    val summary: String = "",
    val output: String = "",
    @SerialName("step_index") val stepIndex: Int? = null,
)

@Serializable
data class MessageUsage(
    @SerialName("input_tokens") val inputTokens: Int = 0,
    @SerialName("output_tokens") val outputTokens: Int = 0,
    @SerialName("total_tokens") val totalTokens: Int = 0,
    @SerialName("duration_seconds") val durationSeconds: Double = 0.0,
    val model: String = "",
)

@Serializable
data class AttachmentDto(
    val name: String,
    val path: String,
    @SerialName("mime_type") val mimeType: String = "",
    val size: Long = 0,
)

@Serializable
data class UploadResponse(
    val attachment: AttachmentDto,
)

@Serializable
data class SessionSummary(
    val id: String,
    val title: String,
    @SerialName("agy_conversation_id") val agyConversationId: String? = null,
    val workdir: String = "",
    @SerialName("add_dirs") val addDirs: List<String> = emptyList(),
    val model: String = "",
    val effort: String = "",
    val mode: String = "",
    val sandbox: Boolean? = null,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val source: String = "mobile",
    @SerialName("project_name") val projectName: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("active_run_id") val activeRunId: String? = null,
    @SerialName("active_run_status") val activeRunStatus: String? = null,
    @SerialName("is_external_running") val isExternalRunning: Boolean = false,
    @SerialName("last_message_preview") val lastMessagePreview: String = "",
    @SerialName("parent_conversation_id") val parentConversationId: String = "",
)

@Serializable
data class SessionsResponse(
    val sessions: List<SessionSummary> = emptyList(),
)

@Serializable
data class CreateSessionRequest(
    val title: String? = null,
    val workdir: String? = null,
    val model: String? = null,
    val effort: String? = null,
    val mode: String? = null,
    val sandbox: Boolean? = null,
    @SerialName("add_dirs") val addDirs: List<String>? = null,
)

@Serializable
data class UpdateSessionRequest(
    val title: String? = null,
    val workdir: String? = null,
    val model: String? = null,
    val effort: String? = null,
    val mode: String? = null,
    val sandbox: Boolean? = null,
    @SerialName("add_dirs") val addDirs: List<String>? = null,
    val pinned: Boolean? = null,
    val archived: Boolean? = null,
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
    val thinking: String = "",
    @SerialName("tool_calls") val toolCalls: List<ToolCallSummary> = emptyList(),
    val attachments: List<AttachmentDto> = emptyList(),
    val usage: MessageUsage? = null,
    val status: String,
    @SerialName("run_id") val runId: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class QueuedMessageDto(
    val id: String,
    @SerialName("session_id") val sessionId: String = "",
    val content: String,
    val attachments: List<AttachmentDto> = emptyList(),
    @SerialName("created_at") val createdAt: String = "",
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
    @SerialName("queued_messages") val queuedMessages: List<QueuedMessageDto> = emptyList(),
    @SerialName("is_external_running") val isExternalRunning: Boolean = false,
    @SerialName("artifacts_count") val artifactsCount: Int = 0,
    @SerialName("subagents_count") val subagentsCount: Int = 0,
)

@Serializable
data class SendMessageRequest(
    val content: String,
    val attachments: List<AttachmentDto> = emptyList(),
    val workdir: String? = null,
    val model: String? = null,
    val effort: String? = null,
    val mode: String? = null,
    val sandbox: Boolean? = null,
    @SerialName("add_dirs") val addDirs: List<String>? = null,
    @SerialName("queue_if_busy") val queueIfBusy: Boolean = false,
)

@Serializable
data class SendMessageResponse(
    val queued: Boolean = false,
    @SerialName("session_id") val sessionId: String = "",
    @SerialName("user_message") val userMessage: MessageDto? = null,
    @SerialName("assistant_message") val assistantMessage: MessageDto? = null,
    val run: RunDto? = null,
    @SerialName("queued_message") val queuedMessage: QueuedMessageDto? = null,
)

@Serializable
data class CancelRunResponse(
    @SerialName("run_id") val runId: String,
    val cancelled: Boolean,
)

@Serializable
data class ArtifactItemDto(
    val name: String,
    @SerialName("rel_path") val relPath: String,
    val kind: String, // markdown | image | text | binary
    val size: Long = 0,
    val summary: String = "",
)

@Serializable
data class ArtifactsListResponse(
    @SerialName("conversation_id") val conversationId: String = "",
    val artifacts: List<ArtifactItemDto> = emptyList(),
)

@Serializable
data class ArtifactContentResponse(
    val name: String,
    @SerialName("rel_path") val relPath: String,
    @SerialName("mime_type") val mimeType: String = "",
    val content: String = "",
)

@Serializable
data class SubagentsResponse(
    @SerialName("conversation_id") val conversationId: String = "",
    val subagents: List<SessionSummary> = emptyList(),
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
internal data class SseToolPayload(
    val seq: Int = 0,
    val name: String = "",
    val summary: String = "",
    val output: String = "",
    val state: String = "",
    @SerialName("step_index") val stepIndex: Int? = null,
    val label: String = "",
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

@Serializable
internal data class SseExternalSnapshotPayload(
    @SerialName("conversation_id") val conversationId: String = "",
    @SerialName("is_external_running") val isExternalRunning: Boolean = false,
    @SerialName("line_count") val lineCount: Int = 0,
    val messages: List<MessageDto> = emptyList(),
)

sealed interface SseEvent {
    data class Delta(val seq: Int, val text: String) : SseEvent
    data class Thinking(val seq: Int, val text: String) : SseEvent
    data class Tool(
        val seq: Int,
        val name: String,
        val summary: String,
        val label: String,
        val output: String = "",
        val state: String = "",
        val stepIndex: Int? = null,
    ) : SseEvent
    data class Status(val seq: Int, val label: String) : SseEvent
    data class Done(val seq: Int) : SseEvent
    data class Error(val seq: Int, val message: String) : SseEvent
    data class Cancelled(val seq: Int, val message: String) : SseEvent
    data class ExternalSnapshot(
        val conversationId: String,
        val isExternalRunning: Boolean,
        val messages: List<MessageDto>,
    ) : SseEvent

    data class TransportFailure(val message: String) : SseEvent
}
