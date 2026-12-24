from __future__ import annotations

import asyncio
from datetime import datetime, timezone
import json
import re
import sqlite3
import time
from pathlib import Path
from typing import Any
from urllib.parse import unquote, urlparse

from app.config import Settings

USER_REQUEST_RE = re.compile(r"<USER_REQUEST>\s*(.*?)\s*</USER_REQUEST>", re.DOTALL)
SAFE_CONV_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")


def _validate_conv_id(conv_id: str) -> str:
    clean = (conv_id or "").strip()
    if not clean or clean in {".", ".."} or ".." in clean or not SAFE_CONV_ID_RE.match(clean):
        raise ValueError(f"Invalid conversation_id: {conv_id!r}")
    return clean

BUILTIN_COMMANDS: list[dict[str, str]] = [
    {"name": "/plan", "description": "先制定详细实现计划再动代码", "source": "builtin"},
    {"name": "/goal", "description": "长任务自主目标模式，直到彻底完成", "source": "builtin"},
    {"name": "/compact", "description": "压缩精简当前对话上下文", "source": "builtin"},
    {"name": "/brainstorming", "description": "先探索需求、方案对比与设计再编码", "source": "builtin"},
    {"name": "/grill-me", "description": "通过互动问答快速对齐关键设计决策", "source": "builtin"},
    {"name": "/boost", "description": "复杂工程任务的深度思考与多维度验证", "source": "builtin"},
    {"name": "/teamwork", "description": "多智能体协作并行推进大型项目", "source": "builtin"},
    {"name": "/learn", "description": "将本次经验沉淀为可复用的持久化规则", "source": "builtin"},
    {"name": "/schedule", "description": "创建定时巡检或延迟提醒任务", "source": "builtin"},
]

ARTIFACT_IMAGE_EXTS = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg"}
ARTIFACT_TEXT_EXTS = {".md", ".txt", ".json", ".yaml", ".yml", ".csv", ".log", ".py", ".sh", ".kt", ".ts", ".js", ".html"}


def parse_workspace_uris(raw: str) -> list[str]:
    if not raw or not raw.strip():
        return []
    try:
        items = json.loads(raw)
        if not isinstance(items, list):
            return []
    except json.JSONDecodeError:
        return []
    paths: list[str] = []
    for uri in items:
        if not isinstance(uri, str) or not uri.strip():
            continue
        if uri.startswith("file://"):
            parsed = urlparse(uri)
            decoded = unquote(parsed.path)
            if decoded:
                paths.append(decoded)
        else:
            paths.append(uri)
    return paths


def normalize_agy_status(raw_status: str, not_fully_idle: Any = 0) -> str:
    s = (raw_status or "").upper()
    if "RUNNING" in s or "CANCELLING" in s:
        return "running"
    if "ERROR" in s or "FAILED" in s:
        return "error"
    return "idle"


def strip_user_request_tags(raw: str) -> str:
    m = USER_REQUEST_RE.search(raw)
    if m:
        return m.group(1).strip()
    return raw.strip()


def _safe_int(val: Any, default: int = 0) -> int:
    try:
        return int(val)
    except (TypeError, ValueError):
        return default


def _summarize_tool_call(tc: dict[str, Any]) -> dict[str, str]:
    name = str(tc.get("name") or "tool")
    args = tc.get("args")
    summary = ""
    if isinstance(args, dict):
        for key in ("CommandLine", "Path", "TargetFile", "Query", "query", "toolSummary", "Description", "Url"):
            val = args.get(key)
            if val is not None:
                s = str(val).strip().strip('"')
                if s:
                    summary = s[:160]
                    break
        if not summary and args:
            first_k = next(iter(args.keys()))
            summary = f"{first_k}={str(args[first_k]).strip()[:120]}"
    elif args is not None:
        summary = str(args)[:140]
    return {"name": name, "summary": summary, "output": ""}


def project_name_from_path(path: str | None) -> str:
    if not path:
        return "Default Workspace"
    p = Path(path)
    return p.name or str(p)


class AgyLocalStore:
    """Read-only bridge to official local `agy` SQLite summaries, transcripts, artifacts, and CLI metadata."""

    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self._cache: dict[str, tuple[float, Any]] = {}
        self._locks: dict[str, asyncio.Lock] = {}

    def _lock_for(self, key: str) -> asyncio.Lock:
        lock = self._locks.get(key)
        if lock is None:
            lock = asyncio.Lock()
            self._locks[key] = lock
        return lock

    def _read_cli_settings_json(self) -> dict[str, Any]:
        settings_path = self.settings.agy_data_dir / "settings.json"
        if not settings_path.exists():
            return {}
        try:
            data = json.loads(settings_path.read_text(encoding="utf-8", errors="replace"))
            return data if isinstance(data, dict) else {}
        except (OSError, json.JSONDecodeError):
            return {}

    def resolve_default_model(self, models: list[dict[str, str]] | None = None) -> dict[str, str]:
        """Resolve real effective default model (id + human label) & mode from env override or agy settings.json."""
        cli_cfg = self._read_cli_settings_json()
        raw_model = (self.settings.agy_model or str(cli_cfg.get("model") or "")).strip()
        raw_mode = (self.settings.agy_mode or str(cli_cfg.get("agentMode") or "auto")).strip() or "auto"

        if models is None:
            cached = self._cache.get("models")
            models = cached[1] if cached else []

        def _norm_label(s: str) -> str:
            return re.sub(r"\s+", " ", s.lower().replace("gemini 4 ", "gemini ")).strip()

        resolved_id = ""
        resolved_label = raw_model
        if raw_model and models:
            raw_low = raw_model.lower()
            raw_norm = _norm_label(raw_model)
            for m in models:
                mid = (m.get("id") or "").strip()
                mlabel = (m.get("label") or "").strip()
                if mid.lower() == raw_low or mlabel.lower() == raw_low or _norm_label(mlabel) == raw_norm:
                    resolved_id = mid
                    resolved_label = mlabel or mid
                    break
            if not resolved_id and not any(ch.isspace() for ch in raw_model):
                resolved_id = raw_model

        return {
            "default_model_id": resolved_id,
            "default_model_label": resolved_label or "default",
            "default_mode": raw_mode,
        }

    @property
    def summaries_db_path(self) -> Path:
        return self.settings.agy_data_dir / "conversation_summaries.db"

    @property
    def brain_dir(self) -> Path:
        return self.settings.agy_data_dir / "brain"

    def _open_summaries_ro(self) -> sqlite3.Connection | None:
        if not self.summaries_db_path.exists():
            return None
        try:
            conn = sqlite3.connect(
                f"file:{self.summaries_db_path}?mode=ro",
                uri=True,
                timeout=2.0,
            )
            conn.row_factory = sqlite3.Row
            return conn
        except sqlite3.Error:
            return None

    def _row_to_summary(self, row: sqlite3.Row) -> dict[str, Any]:
        workspaces = parse_workspace_uris(row["workspace_uris"] or "")
        primary_workdir = workspaces[0] if workspaces else ""
        conv_id = str(row["conversation_id"])
        status = normalize_agy_status(row["status"], row["not_fully_idle"])
        title = (row["title"] or "").strip() or (row["preview"] or "").strip()[:48] or "(未命名会话)"
        preview = " ".join((row["preview"] or "").split())
        if len(preview) > 100:
            preview = preview[:99].rstrip() + "…"
        return {
            "id": f"agy:{conv_id}",
            "agy_conversation_id": conv_id,
            "title": title,
            "preview": preview,
            "workdir": primary_workdir,
            "workspace_uris": workspaces,
            "project_id": row["project_id"] or "",
            "project_name": project_name_from_path(primary_workdir),
            "status": status,
            "step_count": int(row["step_count"] or 0),
            "updated_at": str(row["last_modified_time"] or ""),
            "parent_conversation_id": row["parent_conversation_id"] or "",
            "nesting_depth": int(row["nesting_depth"] or 0),
            "source": "desktop",
            "is_external_running": status == "running",
        }

    def list_conversations(
        self,
        *,
        query: str | None = None,
        workspace: str | None = None,
        include_subagents: bool = False,
        limit: int = 120,
    ) -> list[dict[str, Any]]:
        conn = self._open_summaries_ro()
        if conn is None:
            return []
        try:
            matching_ids: set[str] | None = None
            q = (query or "").strip()
            if q:
                # Safe FTS5 phrase match first; fallback to LIKE below
                safe_fts = '"' + q.replace('"', '""') + '"'
                try:
                    fts_rows = conn.execute(
                        "SELECT DISTINCT conversation_id FROM conversations_fts WHERE conversations_fts MATCH ? LIMIT 200",
                        (safe_fts,),
                    ).fetchall()
                    matching_ids = {str(r[0]) for r in fts_rows}
                except sqlite3.Error:
                    matching_ids = None

            sql = """
                SELECT conversation_id, title, preview, step_count, last_modified_time,
                       workspace_uris, status, project_id, parent_conversation_id,
                       nesting_depth, not_fully_idle
                FROM conversation_summaries
            """
            where: list[str] = []
            params: list[Any] = []
            if not include_subagents:
                where.append("(parent_conversation_id = '' OR parent_conversation_id IS NULL)")
            if where:
                sql += " WHERE " + " AND ".join(where)
            sql += " ORDER BY last_modified_time DESC LIMIT ?"
            params.append(max(limit * 2, 250))

            rows = conn.execute(sql, params).fetchall()
            out: list[dict[str, Any]] = []
            norm_ws = str(Path(workspace).expanduser().resolve()) if workspace else None
            q_lower = q.lower()

            for row in rows:
                item = self._row_to_summary(row)
                if norm_ws and item["workdir"] != norm_ws:
                    continue
                if q:
                    in_fts = matching_ids is not None and item["agy_conversation_id"] in matching_ids
                    in_meta = (
                        q_lower in item["title"].lower()
                        or q_lower in item["preview"].lower()
                        or q_lower in item["workdir"].lower()
                    )
                    if not (in_fts or in_meta):
                        continue
                out.append(item)
                if len(out) >= limit:
                    break
            return out
        finally:
            conn.close()

    def resolve_project_id(self, *, workdir: str = "", conv_id: str | None = None) -> str:
        """Resolve official Antigravity project_id so mobile sessions appear in the same Web Project."""
        conn = self._open_summaries_ro()
        if conn is None:
            return ""
        try:
            if conv_id:
                row = conn.execute(
                    "SELECT project_id FROM conversation_summaries WHERE conversation_id = ?",
                    (conv_id,),
                ).fetchone()
                if row is not None:
                    pid = (row["project_id"] or "").strip()
                    if pid and pid != "default-cli-project":
                        return pid

            if workdir:
                try:
                    norm = str(Path(workdir).expanduser().resolve())
                except (OSError, ValueError):
                    norm = workdir
                rows = conn.execute(
                    """
                    SELECT project_id, workspace_uris
                    FROM conversation_summaries
                    WHERE project_id IS NOT NULL
                      AND project_id != ''
                      AND project_id != 'default-cli-project'
                      AND (parent_conversation_id = '' OR parent_conversation_id IS NULL)
                    ORDER BY last_modified_time DESC
                    LIMIT 200
                    """
                ).fetchall()
                for row in rows:
                    uris = parse_workspace_uris(row["workspace_uris"] or "")
                    for u in uris:
                        try:
                            if str(Path(u).expanduser().resolve()) == norm:
                                return str(row["project_id"]).strip()
                        except (OSError, ValueError):
                            if u == norm:
                                return str(row["project_id"]).strip()
            return ""
        except (sqlite3.Error, ValueError, OSError):
            return ""
        finally:
            conn.close()

    def get_conversation_meta(self, conv_id: str) -> dict[str, Any] | None:
        conn = self._open_summaries_ro()
        if conn is None:
            return None
        try:
            row = conn.execute(
                """
                SELECT conversation_id, title, preview, step_count, last_modified_time,
                       workspace_uris, status, project_id, parent_conversation_id,
                       nesting_depth, not_fully_idle
                FROM conversation_summaries
                WHERE conversation_id = ?
                """,
                (conv_id,),
            ).fetchone()
            return self._row_to_summary(row) if row is not None else None
        finally:
            conn.close()

    def list_subagents(self, conv_id: str) -> list[dict[str, Any]]:
        conn = self._open_summaries_ro()
        if conn is None:
            return []
        try:
            rows = conn.execute(
                """
                SELECT conversation_id, title, preview, step_count, last_modified_time,
                       workspace_uris, status, project_id, parent_conversation_id,
                       nesting_depth, not_fully_idle
                FROM conversation_summaries
                WHERE parent_conversation_id = ?
                ORDER BY last_modified_time DESC
                """,
                (conv_id,),
            ).fetchall()
            return [self._row_to_summary(r) for r in rows]
        finally:
            conn.close()

    def discover_workspaces(self) -> list[dict[str, Any]]:
        conversations = self.list_conversations(include_subagents=False, limit=300)
        by_path: dict[str, dict[str, Any]] = {}
        for c in conversations:
            path = c["workdir"]
            if not path:
                continue
            existing = by_path.get(path)
            if existing is None:
                by_path[path] = {
                    "path": path,
                    "name": project_name_from_path(path),
                    "session_count": 1,
                    "running_count": 1 if c["is_external_running"] else 0,
                    "last_activity": c["updated_at"],
                }
            else:
                existing["session_count"] += 1
                if c["is_external_running"]:
                    existing["running_count"] += 1
                if c["updated_at"] > existing["last_activity"]:
                    existing["last_activity"] = c["updated_at"]
        return sorted(by_path.values(), key=lambda x: x["last_activity"], reverse=True)

    def _conversation_brain_root(self, conv_id: str) -> Path:
        safe_id = _validate_conv_id(conv_id)
        brain_root = self.brain_dir.resolve()
        candidate = (brain_root / safe_id).resolve()
        if candidate.parent != brain_root:
            raise ValueError(f"Conversation directory escapes brain root: {conv_id!r}")
        return candidate

    def transcript_path(self, conv_id: str) -> Path:
        root = self._conversation_brain_root(conv_id)
        return root / ".system_generated" / "logs" / "transcript.jsonl"

    def read_transcript(self, conv_id: str, *, session_id: str | None = None) -> tuple[list[dict[str, Any]], int]:
        """Parse `transcript.jsonl` into clean user/assistant turns with grouped thinking & tool_calls."""
        path = self.transcript_path(conv_id)
        if not path.exists():
            return [], 0

        raw_lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
        sid = session_id or f"agy:{conv_id}"
        messages: list[dict[str, Any]] = []
        current_asst: dict[str, Any] | None = None

        def flush_assistant() -> None:
            nonlocal current_asst
            if current_asst is None:
                return
            if current_asst["content"] or current_asst["thinking"] or current_asst["tool_calls"]:
                messages.append(current_asst)
            current_asst = None

        pending_tool_indices: list[int] = []

        for idx, raw in enumerate(raw_lines):
            if not raw.strip():
                continue
            try:
                obj = json.loads(raw)
            except json.JSONDecodeError:
                continue

            step_type = obj.get("type")
            created_at = str(obj.get("created_at") or "")
            step_index = obj.get("step_index", idx)

            if step_type == "USER_INPUT":
                flush_assistant()
                pending_tool_indices.clear()
                text = strip_user_request_tags(str(obj.get("content") or ""))
                if not text:
                    continue
                messages.append(
                    {
                        "id": f"tr-{conv_id}-{step_index}-{idx}",
                        "session_id": sid,
                        "role": "user",
                        "content": text,
                        "thinking": "",
                        "tool_calls": [],
                        "attachments": [],
                        "usage": None,
                        "status": "done",
                        "run_id": None,
                        "created_at": created_at,
                        "updated_at": created_at,
                    }
                )
            elif step_type == "PLANNER_RESPONSE":
                if current_asst is None:
                    current_asst = {
                        "id": f"tr-{conv_id}-{step_index}-{idx}",
                        "session_id": sid,
                        "role": "assistant",
                        "content": "",
                        "thinking": "",
                        "tool_calls": [],
                        "attachments": [],
                        "usage": {"input_tokens": 0, "output_tokens": 0, "model": ""},
                        "status": "done",
                        "run_id": None,
                        "created_at": created_at,
                        "updated_at": created_at,
                    }
                thinking = str(obj.get("thinking") or "").strip()
                if thinking:
                    if current_asst["thinking"]:
                        current_asst["thinking"] += "\n\n" + thinking
                    else:
                        current_asst["thinking"] = thinking

                tcs = obj.get("tool_calls")
                if isinstance(tcs, list):
                    for tc in tcs:
                        if isinstance(tc, dict):
                            current_asst["tool_calls"].append(_summarize_tool_call(tc))
                            pending_tool_indices.append(len(current_asst["tool_calls"]) - 1)

                usage = current_asst["usage"]
                if obj.get("model"):
                    usage["model"] = str(obj["model"])
                if obj.get("input_tokens") is not None:
                    usage["input_tokens"] = _safe_int(obj["input_tokens"], usage.get("input_tokens", 0))
                if obj.get("output_tokens") is not None:
                    usage["output_tokens"] = usage.get("output_tokens", 0) + _safe_int(obj["output_tokens"], 0)

                text = str(obj.get("content") or "").strip()
                if text:
                    if current_asst["content"]:
                        current_asst["content"] += "\n\n" + text
                    else:
                        current_asst["content"] = text

                if created_at:
                    current_asst["updated_at"] = created_at
                st = str(obj.get("status") or "").upper()
                if st in {"ACTIVE", "RUNNING", "PENDING"}:
                    current_asst["status"] = "streaming"
            elif step_type == "GENERIC" and current_asst is not None and pending_tool_indices:
                # Attach concise tool output snippet to the corresponding preceding tool call
                tc_idx = pending_tool_indices.pop(0)
                raw_out = str(obj.get("content") or "").strip()
                if raw_out and tc_idx < len(current_asst["tool_calls"]):
                    # Strip leading Created At / Completed At metadata headers if present
                    cleaned_lines = [
                        ln for ln in raw_out.splitlines()
                        if not ln.startswith("Created At:") and not ln.startswith("Completed At:")
                    ]
                    snippet = "\n".join(cleaned_lines).strip()
                    if len(snippet) > 420:
                        snippet = snippet[:419].rstrip() + "…"
                    current_asst["tool_calls"][tc_idx]["output"] = snippet

        flush_assistant()
        return messages, len(raw_lines)

    def list_artifacts(self, conv_id: str) -> list[dict[str, Any]]:
        try:
            root = self._conversation_brain_root(conv_id)
        except ValueError:
            return []
        if not root.exists() or not root.is_dir():
            return []

        artifacts: list[dict[str, Any]] = []
        for path in sorted(root.rglob("*")):
            if not path.is_file():
                continue
            rel = path.relative_to(root)
            parts = rel.parts
            if any(p.startswith(".") or p == "scratch" for p in parts):
                continue
            if path.name.endswith(".metadata.json"):
                continue

            ext = path.suffix.lower()
            if ext in ARTIFACT_IMAGE_EXTS:
                kind = "image"
            elif ext == ".md":
                kind = "markdown"
            elif ext in ARTIFACT_TEXT_EXTS:
                kind = "text"
            else:
                kind = "binary"

            summary = ""
            meta_file = path.with_name(path.name + ".metadata.json")
            if meta_file.exists():
                try:
                    meta = json.loads(meta_file.read_text(encoding="utf-8", errors="replace"))
                    summary = str(meta.get("summary") or meta.get("Summary") or "")[:200]
                except Exception:
                    pass

            stat = path.stat()
            artifacts.append(
                {
                    "name": path.name,
                    "rel_path": rel.as_posix(),
                    "kind": kind,
                    "size": int(stat.st_size),
                    "summary": summary,
                }
            )
        return artifacts

    def resolve_artifact_file(self, conv_id: str, rel_path: str) -> Path:
        try:
            root = self._conversation_brain_root(conv_id)
        except ValueError as exc:
            raise FileNotFoundError(f"Artifact not found: {rel_path}") from exc
        target = (root / rel_path).resolve()
        if root not in target.parents or not target.exists() or not target.is_file():
            raise FileNotFoundError(f"Artifact not found: {rel_path}")
        return target

    def list_commands(self) -> list[dict[str, str]]:
        commands = list(BUILTIN_COMMANDS)
        seen = {c["name"] for c in commands}

        skill_roots = [
            Path.home() / ".gemini" / "skills",
            Path.home() / ".gemini" / "config" / "skills",
            self.settings.agy_data_dir / "builtin" / "skills",
        ]
        for sroot in skill_roots:
            if not sroot.exists() or not sroot.is_dir():
                continue
            for skill_md in sorted(sroot.glob("*/SKILL.md")):
                name = skill_md.parent.name
                desc = ""
                try:
                    head = skill_md.read_text(encoding="utf-8", errors="replace")[:1500]
                    m_name = re.search(r"^name:\s*['\"]?([^\n'\"]+)['\"]?", head, re.MULTILINE)
                    if m_name:
                        name = m_name.group(1).strip()
                    m_desc = re.search(r"^description:\s*['\"]?([^\n'\"]+)['\"]?", head, re.MULTILINE)
                    if m_desc:
                        desc = m_desc.group(1).strip()[:120]
                except OSError:
                    continue
                cmd_name = f"/{name}" if not name.startswith("/") else name
                if cmd_name not in seen:
                    seen.add(cmd_name)
                    commands.append({"name": cmd_name, "description": desc, "source": "skill"})
        return commands

    async def _run_agy_cli(self, *args: str, timeout: float = 20.0) -> tuple[int, str, str]:
        proc = await asyncio.create_subprocess_exec(
            self.settings.agy_bin,
            *args,
            cwd=str(self.settings.agy_workdir),
            env=self.settings.subprocess_env(),
            stdin=asyncio.subprocess.DEVNULL,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        try:
            out_b, err_b = await asyncio.wait_for(proc.communicate(), timeout=timeout)
        except asyncio.TimeoutError:
            proc.kill()
            await proc.wait()
            return 124, "", "Timed out"
        return proc.returncode or 0, out_b.decode("utf-8", errors="replace"), err_b.decode("utf-8", errors="replace")

    async def get_models(self, *, force_refresh: bool = False) -> list[dict[str, str]]:
        now = time.monotonic()
        cached = self._cache.get("models")
        if not force_refresh and cached and now - cached[0] < 300:
            return cached[1]

        async with self._lock_for("models"):
            now = time.monotonic()
            cached = self._cache.get("models")
            if not force_refresh and cached and now - cached[0] < 300:
                return cached[1]

            try:
                rc, out, _ = await self._run_agy_cli("models", timeout=20.0)
            except OSError:
                rc, out = 127, ""
            models: list[dict[str, str]] = []
            if rc == 0:
                for line in out.splitlines():
                    if "\t" in line:
                        mid, label = line.split("\t", 1)
                        mid = mid.strip()
                        label = label.strip()
                        if mid:
                            models.append({"id": mid, "label": label or mid})
            if models:
                self._cache["models"] = (time.monotonic(), models)
                return models
            return cached[1] if cached else []

    async def get_usage(self, *, force_refresh: bool = False) -> dict[str, Any]:
        now = time.monotonic()
        cached = self._cache.get("usage")
        if not force_refresh and cached and now - cached[0] < 120:
            return cached[1]

        async with self._lock_for("usage"):
            now = time.monotonic()
            cached = self._cache.get("usage")
            if not force_refresh and cached and now - cached[0] < 120:
                return cached[1]

            try:
                rc, out, err = await self._run_agy_cli("usage", "--json", timeout=20.0)
            except OSError as exc:
                rc, out, err = 127, "", str(exc)
            fetched_at = datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")
            if rc != 0:
                if cached and not force_refresh:
                    return cached[1]
                return {"ok": False, "error": err.strip() or f"agy usage exited {rc}", "groups": [], "fetched_at": fetched_at}
            try:
                parsed = json.loads(out)
                cmd_data = (parsed.get("command") or {}).get("data") or {}
                result = {
                    "ok": True,
                    "description": cmd_data.get("description", ""),
                    "groups": cmd_data.get("groups", []),
                    "raw_text": parsed.get("response", ""),
                    "fetched_at": fetched_at,
                }
                self._cache["usage"] = (time.monotonic(), result)
                return result
            except json.JSONDecodeError:
                return {"ok": True, "description": "", "groups": [], "raw_text": out.strip(), "fetched_at": fetched_at}

    async def get_remote_control_status(self, *, force_refresh: bool = False) -> dict[str, Any]:
        now = time.monotonic()
        cached = self._cache.get("remote_control")
        if not force_refresh and cached and now - cached[0] < 45:
            return cached[1]

        async with self._lock_for("remote_control"):
            now = time.monotonic()
            cached = self._cache.get("remote_control")
            if not force_refresh and cached and now - cached[0] < 45:
                return cached[1]

            active = False
            instance_name = ""
            signed_in_as = ""
            try:
                rc, out, _ = await self._run_agy_cli("remote-control", "status", timeout=10.0)
            except OSError:
                rc, out = 127, ""
            if rc == 0 and out:
                for line in out.splitlines():
                    low = line.lower().strip()
                    if low.startswith("daemon status:"):
                        status_val = low.split(":", 1)[1].strip()
                        active = status_val == "active"
                    elif low.startswith("instance name:"):
                        val = line.split(":", 1)[1].strip()
                        if "(" in val:
                            val = val.split("(", 1)[0].strip()
                        if not val.lower().startswith("not assigned"):
                            instance_name = val
                    elif low.startswith("signed in as:"):
                        signed_in_as = line.split(":", 1)[1].strip()
            result = {
                "active": active,
                "instance_name": instance_name,
                "signed_in_as": signed_in_as,
            }
            self._cache["remote_control"] = (time.monotonic(), result)
            return result

    async def get_environment(self, *, force_refresh: bool = False) -> dict[str, Any]:
        now = time.monotonic()
        cached = self._cache.get("environment")
        if not force_refresh and cached and now - cached[0] < 60:
            return cached[1]

        async with self._lock_for("environment"):
            now = time.monotonic()
            cached = self._cache.get("environment")
            if not force_refresh and cached and now - cached[0] < 60:
                return cached[1]

            async def _safe_cli(*args: str, timeout: float = 15.0) -> tuple[int, str, str]:
                try:
                    return await self._run_agy_cli(*args, timeout=timeout)
                except OSError:
                    return 127, "", ""

            (mcp_rc, mcp_out, _), (plug_rc, plug_out, _), rc_status = await asyncio.gather(
                _safe_cli("mcp", "list", timeout=15.0),
                _safe_cli("plugin", "list", timeout=15.0),
                self.get_remote_control_status(force_refresh=force_refresh),
            )
            skills = await asyncio.to_thread(lambda: [c for c in self.list_commands() if c["source"] == "skill"])
            defaults = self.resolve_default_model()
            fetched_at = datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")
            result = {
                "mcp_text": mcp_out.strip() if mcp_rc == 0 else "Unavailable",
                "plugins_text": plug_out.strip() if plug_rc == 0 else "Unavailable",
                "skills": skills,
                "allowed_roots": [str(r) for r in self.settings.resolved_allowed_roots()],
                "default_workdir": str(self.settings.agy_workdir),
                "default_mode": defaults["default_mode"],
                "default_model": defaults["default_model_label"],
                "default_model_id": defaults["default_model_id"],
                "remote_control": rc_status,
                "remote_control_active": bool(rc_status.get("active")),
                "remote_control_instance": rc_status.get("instance_name") or "",
                "fetched_at": fetched_at,
            }
            self._cache["environment"] = (time.monotonic(), result)
            return result

    async def warmup(self) -> None:
        """Background cache warmup on startup so mobile sheets open instantly."""
        try:
            await asyncio.gather(
                self.get_models(),
                self.get_environment(),
                self.get_usage(),
                return_exceptions=True,
            )
        except asyncio.CancelledError:
            raise
        except Exception:
            pass
