# AGY Pocket v0.2 — Full Web-Parity Feature Spec

- **Date:** 2026-12-23
- **Goal:** Upgrade AGY Pocket from basic Chat MVP to full Antigravity web/desktop feature parity on Android, plus HD official Antigravity launcher icon.

## 1. Major Capabilities Added in v0.2

### A. Projects, Workspace Browser & Folder Creation
- `GET /api/projects`, `POST /api/projects`, `DELETE /api/projects/{id}`: combines pinned/custom projects with auto-discovered workspaces from local `agy` `conversation_summaries.db`.
- `GET /api/fs/list?path=...`: safe directory listing constrained to configured `ALLOWED_ROOTS` (default: user home + optional `/data/<user>` if present).
- `POST /api/fs/mkdir`: validates single clean folder name (rejects `/`, `\`, `..`, NUL) and creates folder inside an allowed parent path.
- `GET /api/fs/search?workdir=...&q=...`: bounded workspace file search powering `@` file mentions.

### B. Unified Desktop + Mobile Session Discovery, Live Watch & Resume
- Read-only bridge (`backend/app/agy_store.py`) reading `<AGY_DATA_DIR>/conversation_summaries.db` (`mode=ro`) and `brain/<conv_id>/.system_generated/logs/transcript.jsonl`.
- Unified `GET /api/sessions?q=&project_path=&status=&include_subagents=`: merges mobile DB sessions and desktop `agy` sessions (deduplicated by `agy_conversation_id`), supporting SQLite FTS5 full-text search, project grouping, pinning, renaming, and archiving.
- `GET /api/sessions/{id}` supports both mobile session IDs and `agy:<conversation_id>` IDs; hydrates full parsed transcript (user prompts, assistant Markdown, thinking blocks, tool call summaries) and detects whether an external desktop process is actively running it.
- `GET /api/external/{conv_id}/watch`: SSE live tail of `transcript.jsonl` for sessions currently running on the desktop until idle.
- Resuming any desktop session from mobile automatically creates/links the local session record with its original `agy_conversation_id` and `workdir`, then invokes `agy -p ... --resume <conv_id>` in that workspace.

### C. Model, Effort, Mode, Sandbox & Add-Dir Controls
- `GET /api/meta/models`, `GET /api/meta/usage`, `GET /api/meta/commands`, `GET /api/meta/environment` (Skills, MCP, Plugins, Agents).
- Per-session and per-turn overrides for `model`, `effort`, `mode`, `sandbox`, `workdir`, and `add_dirs`.

### D. Rich Chat, Attachments, Thinking/Tools & Message Queue
- Streamed & persisted `thinking` and `tool_calls` rendered in collapsible step cards.
- Slash (`/`) command autocomplete + `@` workspace file mention autocomplete.
- `POST /api/uploads`: multipart image/file upload saved safely into backend upload storage and attached to prompts.
- Enhanced Markdown renderer: tables, code blocks with Copy, inline code, links, formatted math blocks, full-message Copy.
- `POST /api/sessions/{id}/queue` + `DELETE /api/sessions/{id}/queue/{qid}`: queue follow-up messages while a run is active; `RunManager` auto-dispatches queued turns sequentially on completion.

### E. Auxiliary Pane (Artifacts, Files Changed / Git Diff, Subagents)
- `GET /api/conversations/{conv_id}/artifacts` & `GET /api/conversations/{conv_id}/artifacts/content?path=...`
- `GET /api/git/diff?workdir=...`
- `GET /api/conversations/{conv_id}/subagents`

### F. Mobile Polish & HD Antigravity Icon
- Official high-resolution Antigravity adaptive launcher icon rendered from `https://antigravity.google/favicon.svg` across `mdpi`–`xxxhdpi` + adaptive foreground/background.
- Multi-server profiles, theme override (System/Light/Dark), font scale selector, and completion haptic/notification feedback.
