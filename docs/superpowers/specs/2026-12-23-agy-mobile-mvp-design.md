# AGY Mobile MVP Design Spec

- **Date:** 2026-12-23
- **Goal:** Self-hosted Linux backend + native Android client MVP to access local official `agy` CLI over Tailscale with ChatGPT-mobile-like UX and resilient background task recovery.

## 1. Architecture Overview

- **Backend:** Python 3.14 + FastAPI + Uvicorn + SQLite (`aiosqlite`), binding to configurable `HOST` (e.g. Tailscale IP) and `PORT` (default `8787`), protected by static Bearer Token (`Authorization: Bearer <TOKEN>`).
- **CLI Integration:** Spawns official local `agy` CLI as normal user via `asyncio.create_subprocess_exec`:
  - `agy -p <prompt> --output-format stream-json [--resume <agy_conversation_id>] [--mode <mode>] [--model <model>] [--sandbox] [--dangerously-skip-permissions]`
  - Default mode: `--mode auto` (configurable via `AGY_MODE`), configurable working directory (`AGY_WORKDIR`), optional env knobs for `--sandbox`, `--dangerously-skip-permissions`, `--model`, `--disable-slash-commands`.
  - Verified live NDJSON stdout schema:
    - `{"event": "init", "conversation_id": "..."}`
    - `{"event": "step_update", "step_update": {"conversation_id": "...", "step_type": "agent_response", "state": "ACTIVE"|"DONE", "text_delta": "..."}}`
    - `{"event": "result", "result": {"conversation_id": "...", "status": "SUCCESS", "response": "...", "usage": {...}}}`
  - `stderr` is captured separately (AppArmor warnings or CLI errors do not pollute stdout NDJSON).
- **Android Client:** Kotlin + Jetpack Compose + Material 3 + OkHttp / `okhttp-sse` + `kotlinx.serialization` + Preferences DataStore.

## 2. Background Execution & State Recovery Contract

1. **Decoupled execution:** `POST /api/sessions/{session_id}/messages` persists the user message + placeholder assistant message + `run` row (`status = "running"`), launches an `asyncio.Task` managed by `RunManager`, and immediately returns HTTP 202 `{user_message, assistant_message, run}`.
2. **Sequenced event log:** Every emitted event (`status`, `delta`, `done`, `error`, `cancelled`) is written to `run_events(run_id, seq, event_type, payload_json)` with monotonic `seq >= 1` AND updates `messages.content` / `runs.last_seq` in SQLite.
3. **Lossless SSE replay + live tail:** `GET /api/runs/{run_id}/stream?after_seq=N` first replays persisted events with `seq > N`, then streams live events from an in-memory subscriber queue (deduplicated by `seq`), ending cleanly once a terminal event (`done` / `error` / `cancelled`) is sent. Periodic SSE comment heartbeats (`: keep-alive`) keep connections healthy across mobile NAT/Tailscale transitions.
4. **App resume / cold restart recovery:** On launch or `Lifecycle.Event.ON_RESUME`, Android calls `GET /api/sessions/{session_id}` to fetch the persisted messages and `active_run` (if any). If `active_run.status == "running"`, Android automatically opens SSE `GET /api/runs/{run_id}/stream?after_seq={active_run.last_seq}` and appends new deltas seamlessly.
5. **Concurrency & crash hygiene:** At most one active `running` run per session (`409 Conflict` if already running). On backend startup, any stale `running` runs from a prior crashed server instance are transitioned to `error` with an explanatory message.

## 3. REST & SSE API Surface

All `/api/*` endpoints require `Authorization: Bearer <AUTH_TOKEN>`. Only `GET /healthz` is unauthenticated.

| Method & Path | Purpose |
|---|---|
| `GET /healthz` | Health & version probe (also `GET /api/ping` for authenticated token verification) |
| `GET /api/sessions` | List sessions ordered by `updated_at DESC` (with active run summary) |
| `POST /api/sessions` | Create a new session (`{title?}`) |
| `DELETE /api/sessions/{id}` | Delete session (cancels active run if running) |
| `GET /api/sessions/{id}` | Get session metadata, ordered `messages[]`, and `active_run` (or `null`) |
| `POST /api/sessions/{id}/messages` | Persist user message, start background `agy` run, return `202` |
| `GET /api/runs/{run_id}/stream?after_seq=0` | SSE stream (`id: <seq>`, `event: delta\|status\|done\|error\|cancelled`, `data: <json>`) |
| `POST /api/runs/{run_id}/cancel` | Terminate running `agy` subprocess and mark run `cancelled` |

## 4. SQLite Schema

- `sessions(id TEXT PRIMARY KEY, title TEXT, agy_conversation_id TEXT, created_at TEXT, updated_at TEXT)`
- `messages(id TEXT PRIMARY KEY, session_id TEXT, role TEXT, content TEXT, status TEXT, run_id TEXT, created_at TEXT, updated_at TEXT)`
- `runs(id TEXT PRIMARY KEY, session_id TEXT, assistant_message_id TEXT, status TEXT, last_seq INTEGER, error TEXT, created_at TEXT, updated_at TEXT, finished_at TEXT)`
- `run_events(run_id TEXT, seq INTEGER, event_type TEXT, payload_json TEXT, created_at TEXT, PRIMARY KEY (run_id, seq))`

## 5. Android Client Design

- **SettingsScreen:** Edit `Server URL` (e.g. `http://100.x.y.z:8787`) and `Auth Token` persisted via DataStore, plus "Test Connection" button calling `GET /api/ping` (validates both reachability and Bearer token).
- **ChatScreen:**
  - `ModalNavigationDrawer` for session list, "New Chat", and delete session.
  - Edge-to-edge layout (`enableEdgeToEdge()`) with proper `imePadding()` + `navigationBarsPadding()` so soft keyboard pushes the composer cleanly without hiding messages.
  - Message list (`LazyColumn`) with clean ChatGPT-like visual hierarchy: user bubble on right, assistant full-width Markdown document on left with fenced code block cards (language label + one-tap Copy button), inline code, headings, bold/italic, bullet/numbered lists, and links.
  - Live streaming indicator ("生成中..." / "重连同步中..." / tool status), Stop button during active run, retry/error banner, and automatic `ON_RESUME` sync.
- **Network Security:** `network_security_config.xml` permits cleartext HTTP (needed for direct Tailscale IP `http://100.x.y.z:8787` connections where WireGuard encrypts transport) while allowing HTTPS as well.

## 6. Verification Strategy

- **Backend Automated Tests (`pytest`):**
  1. Auth enforcement (`401` missing/wrong token, `200` with valid Bearer token, `/healthz` open).
  2. Session CRUD & message lifecycle with a deterministic fake `agy` script (simulating `init`, multi-chunk `step_update`, `result`, and stderr warnings).
  3. Background survival & cursor replay: start run, read partial events (`seq 1..2`), disconnect, reconnect with `after_seq=2` while run finishes, verify lossless ordered completion and persisted final message.
  4. Cancellation (`POST /api/runs/{id}/cancel`) terminates subprocess and emits `cancelled`.
  5. Concurrent send rejection (`409`) and startup orphan recovery.
  6. One real end-to-end smoke test against local `agy` verifying two-turn `--resume` continuity through FastAPI.
- **Android Static & Build Readiness Check:**
  - Complete Gradle Kotlin DSL configuration (`settings.gradle.kts`, root `build.gradle.kts`, `app/build.gradle.kts`, Gradle wrapper properties, Manifest, resources, unit tests for SSE/DTO parsing & Markdown block parser) carefully verified for Kotlin/Compose API compatibility.
