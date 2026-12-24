from __future__ import annotations

import asyncio
import json
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import aiosqlite


class SessionNotFoundError(Exception):
    pass


class SessionBusyError(Exception):
    pass


class RunNotFoundError(Exception):
    pass


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def derive_session_title(prompt: str, max_len: int = 42) -> str:
    clean = " ".join(prompt.strip().split())
    if not clean:
        return "New Chat"
    if len(clean) <= max_len:
        return clean
    return clean[: max_len - 1].rstrip() + "…"


def _loads_json_list(raw: str | None) -> list[Any]:
    if not raw:
        return []
    try:
        val = json.loads(raw)
        return val if isinstance(val, list) else []
    except json.JSONDecodeError:
        return []


class Database:
    def __init__(self, db_path: Path) -> None:
        self.db_path = db_path
        self._conn: aiosqlite.Connection | None = None
        self._write_lock = asyncio.Lock()

    async def init(self) -> None:
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._conn = await aiosqlite.connect(str(self.db_path))
        self._conn.row_factory = aiosqlite.Row
        await self._conn.execute("PRAGMA journal_mode=WAL;")
        await self._conn.execute("PRAGMA synchronous=NORMAL;")
        await self._conn.execute("PRAGMA foreign_keys=ON;")
        await self._conn.execute("PRAGMA busy_timeout=5000;")
        await self._conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS projects (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                path TEXT NOT NULL UNIQUE,
                pinned INTEGER NOT NULL DEFAULT 1,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS sessions (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                agy_conversation_id TEXT,
                workdir TEXT NOT NULL DEFAULT '',
                add_dirs_json TEXT NOT NULL DEFAULT '[]',
                model TEXT NOT NULL DEFAULT '',
                effort TEXT NOT NULL DEFAULT '',
                mode TEXT NOT NULL DEFAULT '',
                sandbox INTEGER,
                pinned INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS messages (
                id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                thinking TEXT NOT NULL DEFAULT '',
                tool_calls_json TEXT NOT NULL DEFAULT '[]',
                attachments_json TEXT NOT NULL DEFAULT '[]',
                usage_json TEXT,
                status TEXT NOT NULL,
                run_id TEXT,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_messages_session_created
                ON messages(session_id, created_at);

            CREATE TABLE IF NOT EXISTS runs (
                id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
                assistant_message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
                status TEXT NOT NULL,
                last_seq INTEGER NOT NULL DEFAULT 0,
                error TEXT,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                finished_at TEXT
            );

            CREATE INDEX IF NOT EXISTS idx_runs_session_status
                ON runs(session_id, status);

            CREATE TABLE IF NOT EXISTS run_events (
                run_id TEXT NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
                seq INTEGER NOT NULL,
                event_type TEXT NOT NULL,
                payload_json TEXT NOT NULL,
                created_at TEXT NOT NULL,
                PRIMARY KEY (run_id, seq)
            );

            CREATE TABLE IF NOT EXISTS queued_messages (
                id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
                content TEXT NOT NULL,
                attachments_json TEXT NOT NULL DEFAULT '[]',
                overrides_json TEXT NOT NULL DEFAULT '{}',
                created_at TEXT NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_queued_session_created
                ON queued_messages(session_id, created_at);
            """
        )
        await self._migrate_schema()
        await self._conn.commit()

    async def _migrate_schema(self) -> None:
        session_cols = {
            row["name"]
            for row in await (await self.conn.execute("PRAGMA table_info(sessions)")).fetchall()
        }
        session_additions = [
            ("workdir", "TEXT NOT NULL DEFAULT ''"),
            ("add_dirs_json", "TEXT NOT NULL DEFAULT '[]'"),
            ("model", "TEXT NOT NULL DEFAULT ''"),
            ("effort", "TEXT NOT NULL DEFAULT ''"),
            ("mode", "TEXT NOT NULL DEFAULT ''"),
            ("sandbox", "INTEGER"),
            ("pinned", "INTEGER NOT NULL DEFAULT 0"),
            ("archived", "INTEGER NOT NULL DEFAULT 0"),
        ]
        for col, ddl in session_additions:
            if col not in session_cols:
                await self.conn.execute(f"ALTER TABLE sessions ADD COLUMN {col} {ddl}")

        msg_cols = {
            row["name"]
            for row in await (await self.conn.execute("PRAGMA table_info(messages)")).fetchall()
        }
        msg_additions = [
            ("thinking", "TEXT NOT NULL DEFAULT ''"),
            ("tool_calls_json", "TEXT NOT NULL DEFAULT '[]'"),
            ("attachments_json", "TEXT NOT NULL DEFAULT '[]'"),
            ("usage_json", "TEXT"),
        ]
        for col, ddl in msg_additions:
            if col not in msg_cols:
                await self.conn.execute(f"ALTER TABLE messages ADD COLUMN {col} {ddl}")

    async def close(self) -> None:
        if self._conn is not None:
            await self._conn.close()
            self._conn = None

    @property
    def conn(self) -> aiosqlite.Connection:
        if self._conn is None:
            raise RuntimeError("Database is not initialized")
        return self._conn

    def _serialize_session_row(self, row: aiosqlite.Row) -> dict[str, Any]:
        d = dict(row)
        d["add_dirs"] = _loads_json_list(d.pop("add_dirs_json", "[]"))
        d["sandbox"] = None if d.get("sandbox") is None else bool(d["sandbox"])
        d["pinned"] = bool(d.get("pinned", 0))
        d["archived"] = bool(d.get("archived", 0))
        d.setdefault("source", "mobile")
        return d

    def _serialize_message_row(self, row: aiosqlite.Row) -> dict[str, Any]:
        d = dict(row)
        d["tool_calls"] = _loads_json_list(d.pop("tool_calls_json", "[]"))
        d["attachments"] = _loads_json_list(d.pop("attachments_json", "[]"))
        raw_usage = d.pop("usage_json", None)
        d["usage"] = None
        if raw_usage:
            try:
                u = json.loads(raw_usage)
                if isinstance(u, dict):
                    d["usage"] = u
            except json.JSONDecodeError:
                pass
        return d

    async def recover_orphaned_runs(self) -> int:
        now = utc_now_iso()
        err_msg = "Backend restarted while task was still running"
        async with self._write_lock:
            try:
                cursor = await self.conn.execute(
                    "SELECT id, assistant_message_id, last_seq FROM runs WHERE status = 'running'"
                )
                rows = await cursor.fetchall()
                for row in rows:
                    next_seq = int(row["last_seq"]) + 1
                    payload = json.dumps({"message": err_msg}, ensure_ascii=False)
                    await self.conn.execute(
                        "INSERT INTO run_events(run_id, seq, event_type, payload_json, created_at) VALUES (?, ?, ?, ?, ?)",
                        (row["id"], next_seq, "error", payload, now),
                    )
                    await self.conn.execute(
                        "UPDATE runs SET status = 'error', error = ?, last_seq = ?, updated_at = ?, finished_at = ? WHERE id = ?",
                        (err_msg, next_seq, now, now, row["id"]),
                    )
                    await self.conn.execute(
                        "UPDATE messages SET status = 'error', updated_at = ? WHERE id = ?",
                        (now, row["assistant_message_id"]),
                    )
                await self.conn.commit()
                return len(rows)
            except BaseException:
                await self.conn.rollback()
                raise

    # --- Projects ---

    async def list_projects(self) -> list[dict[str, Any]]:
        cursor = await self.conn.execute(
            "SELECT id, name, path, pinned, created_at, updated_at FROM projects ORDER BY pinned DESC, updated_at DESC"
        )
        rows = await cursor.fetchall()
        return [
            {
                "id": r["id"],
                "name": r["name"],
                "path": r["path"],
                "pinned": bool(r["pinned"]),
                "created_at": r["created_at"],
                "updated_at": r["updated_at"],
            }
            for r in rows
        ]

    async def upsert_project(self, path: str, name: str | None = None, pinned: bool = True) -> dict[str, Any]:
        now = utc_now_iso()
        norm_path = str(Path(path).expanduser().resolve())
        clean_name = (name or "").strip() or Path(norm_path).name or norm_path
        async with self._write_lock:
            try:
                cur = await self.conn.execute("SELECT id, created_at FROM projects WHERE path = ?", (norm_path,))
                existing = await cur.fetchone()
                if existing is not None:
                    pid = existing["id"]
                    created_at = existing["created_at"]
                    await self.conn.execute(
                        "UPDATE projects SET name = ?, pinned = ?, updated_at = ? WHERE id = ?",
                        (clean_name, 1 if pinned else 0, now, pid),
                    )
                else:
                    pid = uuid.uuid4().hex
                    created_at = now
                    await self.conn.execute(
                        "INSERT INTO projects(id, name, path, pinned, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)",
                        (pid, clean_name, norm_path, 1 if pinned else 0, created_at, now),
                    )
                await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise
        return {
            "id": pid,
            "name": clean_name,
            "path": norm_path,
            "pinned": pinned,
            "created_at": created_at,
            "updated_at": now,
        }

    async def delete_project(self, project_id: str) -> bool:
        async with self._write_lock:
            cur = await self.conn.execute("DELETE FROM projects WHERE id = ?", (project_id,))
            await self.conn.commit()
            return cur.rowcount > 0

    # --- Sessions ---

    async def create_session(
        self,
        title: str | None = None,
        *,
        workdir: str = "",
        agy_conversation_id: str | None = None,
        model: str = "",
        effort: str = "",
        mode: str = "",
        sandbox: bool | None = None,
        add_dirs: list[str] | None = None,
    ) -> dict[str, Any]:
        now = utc_now_iso()
        session_id = uuid.uuid4().hex
        clean_title = (title or "").strip() or "New Chat"
        add_dirs_list = [d for d in (add_dirs or []) if d]
        sandbox_int = None if sandbox is None else (1 if sandbox else 0)
        async with self._write_lock:
            try:
                await self.conn.execute(
                    """
                    INSERT INTO sessions(
                        id, title, agy_conversation_id, workdir, add_dirs_json,
                        model, effort, mode, sandbox, pinned, archived, created_at, updated_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?)
                    """,
                    (
                        session_id,
                        clean_title,
                        agy_conversation_id,
                        workdir,
                        json.dumps(add_dirs_list, ensure_ascii=False),
                        model,
                        effort,
                        mode,
                        sandbox_int,
                        now,
                        now,
                    ),
                )
                await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise
        return {
            "id": session_id,
            "title": clean_title,
            "agy_conversation_id": agy_conversation_id,
            "workdir": workdir,
            "add_dirs": add_dirs_list,
            "model": model,
            "effort": effort,
            "mode": mode,
            "sandbox": sandbox,
            "pinned": False,
            "archived": False,
            "source": "mobile",
            "created_at": now,
            "updated_at": now,
            "active_run_id": None,
            "active_run_status": None,
            "last_message_preview": "",
        }

    async def list_sessions(self, *, include_archived: bool = False) -> list[dict[str, Any]]:
        where = "" if include_archived else "WHERE s.archived = 0"
        cursor = await self.conn.execute(
            f"""
            SELECT
                s.id, s.title, s.agy_conversation_id, s.workdir, s.add_dirs_json,
                s.model, s.effort, s.mode, s.sandbox, s.pinned, s.archived,
                s.created_at, s.updated_at,
                (
                    SELECT r.id FROM runs r
                    WHERE r.session_id = s.id AND r.status = 'running'
                    ORDER BY r.created_at DESC LIMIT 1
                ) AS active_run_id,
                (
                    SELECT r.status FROM runs r
                    WHERE r.session_id = s.id AND r.status = 'running'
                    ORDER BY r.created_at DESC LIMIT 1
                ) AS active_run_status,
                (
                    SELECT m.content FROM messages m
                    WHERE m.session_id = s.id
                    ORDER BY m.created_at DESC, m.rowid DESC LIMIT 1
                ) AS last_message_content
            FROM sessions s
            {where}
            ORDER BY s.pinned DESC, s.updated_at DESC
            """
        )
        rows = await cursor.fetchall()
        results: list[dict[str, Any]] = []
        for row in rows:
            item = self._serialize_session_row(row)
            preview = " ".join((item.pop("last_message_content", None) or "").split())
            if len(preview) > 100:
                preview = preview[:99].rstrip() + "…"
            item["last_message_preview"] = preview
            results.append(item)
        return results

    async def get_session(self, session_id: str) -> dict[str, Any]:
        cursor = await self.conn.execute(
            """
            SELECT id, title, agy_conversation_id, workdir, add_dirs_json,
                   model, effort, mode, sandbox, pinned, archived, created_at, updated_at
            FROM sessions WHERE id = ?
            """,
            (session_id,),
        )
        row = await cursor.fetchone()
        if row is None:
            raise SessionNotFoundError(session_id)
        return self._serialize_session_row(row)

    async def get_session_by_agy_id(self, agy_conversation_id: str) -> dict[str, Any] | None:
        cursor = await self.conn.execute(
            """
            SELECT id, title, agy_conversation_id, workdir, add_dirs_json,
                   model, effort, mode, sandbox, pinned, archived, created_at, updated_at
            FROM sessions WHERE agy_conversation_id = ? LIMIT 1
            """,
            (agy_conversation_id,),
        )
        row = await cursor.fetchone()
        return self._serialize_session_row(row) if row is not None else None

    async def update_session(self, session_id: str, updates: dict[str, Any]) -> dict[str, Any]:
        now = utc_now_iso()
        allowed_cols: list[tuple[str, Any]] = []
        if "title" in updates and updates["title"] is not None:
            allowed_cols.append(("title", str(updates["title"]).strip() or "New Chat"))
        if "workdir" in updates and updates["workdir"] is not None:
            allowed_cols.append(("workdir", str(updates["workdir"]).strip()))
        if "add_dirs" in updates and updates["add_dirs"] is not None:
            allowed_cols.append(("add_dirs_json", json.dumps(list(updates["add_dirs"]), ensure_ascii=False)))
        if "model" in updates and updates["model"] is not None:
            allowed_cols.append(("model", str(updates["model"]).strip()))
        if "effort" in updates and updates["effort"] is not None:
            allowed_cols.append(("effort", str(updates["effort"]).strip()))
        if "mode" in updates and updates["mode"] is not None:
            allowed_cols.append(("mode", str(updates["mode"]).strip()))
        if "sandbox" in updates:
            sb = updates["sandbox"]
            allowed_cols.append(("sandbox", None if sb is None else (1 if sb else 0)))
        if "pinned" in updates and updates["pinned"] is not None:
            allowed_cols.append(("pinned", 1 if updates["pinned"] else 0))
        if "archived" in updates and updates["archived"] is not None:
            allowed_cols.append(("archived", 1 if updates["archived"] else 0))

        async with self._write_lock:
            try:
                cur = await self.conn.execute("SELECT id FROM sessions WHERE id = ?", (session_id,))
                if await cur.fetchone() is None:
                    raise SessionNotFoundError(session_id)
                if allowed_cols:
                    set_sql = ", ".join(f"{col} = ?" for col, _ in allowed_cols) + ", updated_at = ?"
                    params = [val for _, val in allowed_cols] + [now, session_id]
                    await self.conn.execute(f"UPDATE sessions SET {set_sql} WHERE id = ?", params)
                    await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise
        return await self.get_session(session_id)

    async def delete_session(self, session_id: str) -> None:
        async with self._write_lock:
            cursor = await self.conn.execute("DELETE FROM sessions WHERE id = ?", (session_id,))
            await self.conn.commit()
            if cursor.rowcount == 0:
                raise SessionNotFoundError(session_id)

    async def set_agy_conversation_id(self, session_id: str, agy_conversation_id: str) -> None:
        now = utc_now_iso()
        async with self._write_lock:
            await self.conn.execute(
                "UPDATE sessions SET agy_conversation_id = ?, updated_at = ? WHERE id = ?",
                (agy_conversation_id, now, session_id),
            )
            await self.conn.commit()

    async def sync_transcript_messages(
        self,
        session_id: str,
        transcript_messages: list[dict[str, Any]],
        *,
        new_title: str | None = None,
        new_updated_at: str | None = None,
    ) -> list[dict[str, Any]]:
        """Replace non-streaming cached messages when authoritative `agy` transcript has newer turns."""
        async with self._write_lock:
            try:
                active = await self.conn.execute(
                    "SELECT id FROM runs WHERE session_id = ? AND status = 'running' LIMIT 1",
                    (session_id,),
                )
                if await active.fetchone() is not None:
                    return await self.get_messages(session_id)

                await self.conn.execute(
                    "DELETE FROM messages WHERE session_id = ? AND status != 'error'",
                    (session_id,),
                )
                for m in transcript_messages:
                    usage_val = m.get("usage")
                    usage_str = json.dumps(usage_val, ensure_ascii=False) if isinstance(usage_val, dict) else None
                    await self.conn.execute(
                        """
                        INSERT INTO messages(
                            id, session_id, role, content, thinking, tool_calls_json,
                            attachments_json, usage_json, status, run_id, created_at, updated_at
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)
                        """,
                        (
                            uuid.uuid4().hex,
                            session_id,
                            m["role"],
                            m.get("content", ""),
                            m.get("thinking", ""),
                            json.dumps(m.get("tool_calls", []), ensure_ascii=False),
                            json.dumps(m.get("attachments", []), ensure_ascii=False),
                            usage_str,
                            m.get("status", "done"),
                            m.get("created_at") or utc_now_iso(),
                            m.get("updated_at") or utc_now_iso(),
                        ),
                    )
                if new_title:
                    await self.conn.execute(
                        "UPDATE sessions SET title = ?, updated_at = COALESCE(?, updated_at) WHERE id = ?",
                        (new_title, new_updated_at, session_id),
                    )
                elif new_updated_at:
                    await self.conn.execute(
                        "UPDATE sessions SET updated_at = ? WHERE id = ?",
                        (new_updated_at, session_id),
                    )
                await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise
        return await self.get_messages(session_id)

    async def import_transcript_messages(self, session_id: str, transcript_messages: list[dict[str, Any]]) -> None:
        """Seed imported desktop transcript turns if the local session has no messages yet."""
        async with self._write_lock:
            try:
                cur = await self.conn.execute("SELECT COUNT(*) AS c FROM messages WHERE session_id = ?", (session_id,))
                row = await cur.fetchone()
                if row and int(row["c"]) > 0:
                    return
                for m in transcript_messages:
                    usage_val = m.get("usage")
                    usage_str = json.dumps(usage_val, ensure_ascii=False) if isinstance(usage_val, dict) else None
                    await self.conn.execute(
                        """
                        INSERT INTO messages(
                            id, session_id, role, content, thinking, tool_calls_json,
                            attachments_json, usage_json, status, run_id, created_at, updated_at
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)
                        """,
                        (
                            uuid.uuid4().hex,
                            session_id,
                            m["role"],
                            m.get("content", ""),
                            m.get("thinking", ""),
                            json.dumps(m.get("tool_calls", []), ensure_ascii=False),
                            json.dumps(m.get("attachments", []), ensure_ascii=False),
                            usage_str,
                            m.get("status", "done"),
                            m.get("created_at") or utc_now_iso(),
                            m.get("updated_at") or utc_now_iso(),
                        ),
                    )
                await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise

    async def get_messages(self, session_id: str) -> list[dict[str, Any]]:
        cursor = await self.conn.execute(
            """
            SELECT id, session_id, role, content, thinking, tool_calls_json,
                   attachments_json, usage_json, status, run_id, created_at, updated_at
            FROM messages
            WHERE session_id = ?
            ORDER BY created_at ASC, rowid ASC
            """,
            (session_id,),
        )
        rows = await cursor.fetchall()
        return [self._serialize_message_row(r) for r in rows]

    async def get_active_run(self, session_id: str) -> dict[str, Any] | None:
        cursor = await self.conn.execute(
            """
            SELECT id, session_id, assistant_message_id, status, last_seq, error, created_at, updated_at, finished_at
            FROM runs
            WHERE session_id = ? AND status = 'running'
            ORDER BY created_at DESC LIMIT 1
            """,
            (session_id,),
        )
        row = await cursor.fetchone()
        return dict(row) if row is not None else None

    async def get_run(self, run_id: str) -> dict[str, Any]:
        cursor = await self.conn.execute(
            """
            SELECT id, session_id, assistant_message_id, status, last_seq, error, created_at, updated_at, finished_at
            FROM runs
            WHERE id = ?
            """,
            (run_id,),
        )
        row = await cursor.fetchone()
        if row is None:
            raise RunNotFoundError(run_id)
        return dict(row)

    async def list_queued_messages(self, session_id: str) -> list[dict[str, Any]]:
        cursor = await self.conn.execute(
            """
            SELECT id, session_id, content, attachments_json, overrides_json, created_at
            FROM queued_messages
            WHERE session_id = ?
            ORDER BY created_at ASC, rowid ASC
            """,
            (session_id,),
        )
        rows = await cursor.fetchall()
        return [
            {
                "id": r["id"],
                "session_id": r["session_id"],
                "content": r["content"],
                "attachments": _loads_json_list(r["attachments_json"]),
                "overrides": json.loads(r["overrides_json"] or "{}"),
                "created_at": r["created_at"],
            }
            for r in rows
        ]

    async def enqueue_message(
        self,
        session_id: str,
        content: str,
        *,
        attachments: list[dict[str, Any]] | None = None,
        overrides: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        now = utc_now_iso()
        qid = uuid.uuid4().hex
        att = attachments or []
        ov = overrides or {}
        async with self._write_lock:
            try:
                cur = await self.conn.execute("SELECT id FROM sessions WHERE id = ?", (session_id,))
                if await cur.fetchone() is None:
                    raise SessionNotFoundError(session_id)
                await self.conn.execute(
                    """
                    INSERT INTO queued_messages(id, session_id, content, attachments_json, overrides_json, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    (
                        qid,
                        session_id,
                        content,
                        json.dumps(att, ensure_ascii=False),
                        json.dumps(ov, ensure_ascii=False),
                        now,
                    ),
                )
                await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise
        return {
            "id": qid,
            "session_id": session_id,
            "content": content,
            "attachments": att,
            "overrides": ov,
            "created_at": now,
        }

    async def pop_next_queued_message(self, session_id: str) -> dict[str, Any] | None:
        async with self._write_lock:
            try:
                cur = await self.conn.execute(
                    """
                    SELECT id, session_id, content, attachments_json, overrides_json, created_at
                    FROM queued_messages
                    WHERE session_id = ?
                    ORDER BY created_at ASC, rowid ASC
                    LIMIT 1
                    """,
                    (session_id,),
                )
                row = await cur.fetchone()
                if row is None:
                    return None
                await self.conn.execute("DELETE FROM queued_messages WHERE id = ?", (row["id"],))
                await self.conn.commit()
                return {
                    "id": row["id"],
                    "session_id": row["session_id"],
                    "content": row["content"],
                    "attachments": _loads_json_list(row["attachments_json"]),
                    "overrides": json.loads(row["overrides_json"] or "{}"),
                    "created_at": row["created_at"],
                }
            except BaseException:
                await self.conn.rollback()
                raise

    async def get_queued_message(self, session_id: str, queue_id: str) -> dict[str, Any] | None:
        cur = await self.conn.execute(
            """
            SELECT id, session_id, content, attachments_json, overrides_json, created_at
            FROM queued_messages
            WHERE session_id = ? AND id = ?
            LIMIT 1
            """,
            (session_id, queue_id),
        )
        row = await cur.fetchone()
        if row is None:
            return None
        return {
            "id": row["id"],
            "session_id": row["session_id"],
            "content": row["content"],
            "attachments": _loads_json_list(row["attachments_json"]),
            "overrides": json.loads(row["overrides_json"] or "{}"),
            "created_at": row["created_at"],
        }

    async def pop_and_create_queued_turn(
        self,
        session_id: str,
        *,
        queue_id: str | None = None,
    ) -> dict[str, Any] | None:
        """Atomically pop the oldest (or specified) queued message and create a turn in one SQLite transaction."""
        now = utc_now_iso()
        user_msg_id = uuid.uuid4().hex
        assistant_msg_id = uuid.uuid4().hex
        run_id = uuid.uuid4().hex

        async with self._write_lock:
            try:
                active_cur = await self.conn.execute(
                    "SELECT id FROM runs WHERE session_id = ? AND status = 'running' LIMIT 1",
                    (session_id,),
                )
                if await active_cur.fetchone() is not None:
                    return None

                if queue_id is not None:
                    q_cur = await self.conn.execute(
                        """
                        SELECT id, content, attachments_json, overrides_json
                        FROM queued_messages
                        WHERE session_id = ? AND id = ?
                        LIMIT 1
                        """,
                        (session_id, queue_id),
                    )
                else:
                    q_cur = await self.conn.execute(
                        """
                        SELECT id, content, attachments_json, overrides_json
                        FROM queued_messages
                        WHERE session_id = ?
                        ORDER BY created_at ASC, rowid ASC
                        LIMIT 1
                        """,
                        (session_id,),
                    )
                q_row = await q_cur.fetchone()
                if q_row is None:
                    return None

                s_cur = await self.conn.execute(
                    """
                    SELECT id, title, agy_conversation_id, workdir, add_dirs_json,
                           model, effort, mode, sandbox
                    FROM sessions WHERE id = ?
                    """,
                    (session_id,),
                )
                session_row = await s_cur.fetchone()
                if session_row is None:
                    return None

                prompt = q_row["content"]
                att_list = _loads_json_list(q_row["attachments_json"])
                overrides = json.loads(q_row["overrides_json"] or "{}")

                await self.conn.execute("DELETE FROM queued_messages WHERE id = ?", (q_row["id"],))
                if session_row["title"] in {"New Chat", "(未命名会话)"}:
                    new_title = derive_session_title(prompt)
                    await self.conn.execute(
                        "UPDATE sessions SET title = ?, updated_at = ? WHERE id = ?",
                        (new_title, now, session_id),
                    )
                else:
                    await self.conn.execute("UPDATE sessions SET updated_at = ? WHERE id = ?", (now, session_id))
                await self.conn.execute(
                    """
                    INSERT INTO messages(
                        id, session_id, role, content, thinking, tool_calls_json,
                        attachments_json, status, run_id, created_at, updated_at
                    )
                    VALUES (?, ?, 'user', ?, '', '[]', ?, 'done', NULL, ?, ?)
                    """,
                    (user_msg_id, session_id, prompt, json.dumps(att_list, ensure_ascii=False), now, now),
                )
                await self.conn.execute(
                    """
                    INSERT INTO messages(
                        id, session_id, role, content, thinking, tool_calls_json,
                        attachments_json, status, run_id, created_at, updated_at
                    )
                    VALUES (?, ?, 'assistant', '', '', '[]', '[]', 'streaming', ?, ?, ?)
                    """,
                    (assistant_msg_id, session_id, run_id, now, now),
                )
                await self.conn.execute(
                    """
                    INSERT INTO runs(id, session_id, assistant_message_id, status, last_seq, error, created_at, updated_at, finished_at)
                    VALUES (?, ?, ?, 'running', 0, NULL, ?, ?, NULL)
                    """,
                    (run_id, session_id, assistant_msg_id, now, now),
                )
                await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise

        return {
            "prompt": prompt,
            "attachments": att_list,
            "queued_overrides": overrides,
            "agy_conversation_id": session_row["agy_conversation_id"],
            "session_config": {
                "workdir": session_row["workdir"] or "",
                "add_dirs": _loads_json_list(session_row["add_dirs_json"]),
                "model": session_row["model"] or "",
                "effort": session_row["effort"] or "",
                "mode": session_row["mode"] or "",
                "sandbox": None if session_row["sandbox"] is None else bool(session_row["sandbox"]),
            },
            "user_message": {
                "id": user_msg_id,
                "session_id": session_id,
                "role": "user",
                "content": prompt,
                "thinking": "",
                "tool_calls": [],
                "attachments": att_list,
                "status": "done",
                "run_id": None,
                "created_at": now,
                "updated_at": now,
            },
            "assistant_message": {
                "id": assistant_msg_id,
                "session_id": session_id,
                "role": "assistant",
                "content": "",
                "thinking": "",
                "tool_calls": [],
                "attachments": [],
                "status": "streaming",
                "run_id": run_id,
                "created_at": now,
                "updated_at": now,
            },
            "run": {
                "id": run_id,
                "session_id": session_id,
                "assistant_message_id": assistant_msg_id,
                "status": "running",
                "last_seq": 0,
                "error": None,
                "created_at": now,
                "updated_at": now,
                "finished_at": None,
            },
        }

    async def delete_queued_message(self, session_id: str, queue_id: str) -> bool:
        async with self._write_lock:
            cur = await self.conn.execute(
                "DELETE FROM queued_messages WHERE session_id = ? AND id = ?",
                (session_id, queue_id),
            )
            await self.conn.commit()
            return cur.rowcount > 0

    async def get_session_detail(self, session_id: str) -> dict[str, Any]:
        # Hold _write_lock so session, messages, active_run.last_seq, and queue are read as one atomic snapshot.
        async with self._write_lock:
            session = await self.get_session(session_id)
            messages = await self.get_messages(session_id)
            active_run = await self.get_active_run(session_id)
            queued = await self.list_queued_messages(session_id)
        return {
            "session": session,
            "messages": messages,
            "active_run": active_run,
            "queued_messages": queued,
        }

    async def create_turn(
        self,
        session_id: str,
        prompt: str,
        *,
        attachments: list[dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        now = utc_now_iso()
        user_msg_id = uuid.uuid4().hex
        assistant_msg_id = uuid.uuid4().hex
        run_id = uuid.uuid4().hex
        att_list = attachments or []

        async with self._write_lock:
            try:
                cursor = await self.conn.execute(
                    """
                    SELECT id, title, agy_conversation_id, workdir, add_dirs_json,
                           model, effort, mode, sandbox
                    FROM sessions WHERE id = ?
                    """,
                    (session_id,),
                )
                session_row = await cursor.fetchone()
                if session_row is None:
                    raise SessionNotFoundError(session_id)

                active_cursor = await self.conn.execute(
                    "SELECT id FROM runs WHERE session_id = ? AND status = 'running' LIMIT 1",
                    (session_id,),
                )
                if await active_cursor.fetchone() is not None:
                    raise SessionBusyError("Session already has an active running task")

                if session_row["title"] in {"New Chat", "(未命名会话)"}:
                    new_title = derive_session_title(prompt)
                    await self.conn.execute(
                        "UPDATE sessions SET title = ?, updated_at = ? WHERE id = ?",
                        (new_title, now, session_id),
                    )
                else:
                    await self.conn.execute(
                        "UPDATE sessions SET updated_at = ? WHERE id = ?",
                        (now, session_id),
                    )

                await self.conn.execute(
                    """
                    INSERT INTO messages(
                        id, session_id, role, content, thinking, tool_calls_json,
                        attachments_json, status, run_id, created_at, updated_at
                    )
                    VALUES (?, ?, 'user', ?, '', '[]', ?, 'done', NULL, ?, ?)
                    """,
                    (user_msg_id, session_id, prompt, json.dumps(att_list, ensure_ascii=False), now, now),
                )
                await self.conn.execute(
                    """
                    INSERT INTO messages(
                        id, session_id, role, content, thinking, tool_calls_json,
                        attachments_json, status, run_id, created_at, updated_at
                    )
                    VALUES (?, ?, 'assistant', '', '', '[]', '[]', 'streaming', ?, ?, ?)
                    """,
                    (assistant_msg_id, session_id, run_id, now, now),
                )
                await self.conn.execute(
                    """
                    INSERT INTO runs(id, session_id, assistant_message_id, status, last_seq, error, created_at, updated_at, finished_at)
                    VALUES (?, ?, ?, 'running', 0, NULL, ?, ?, NULL)
                    """,
                    (run_id, session_id, assistant_msg_id, now, now),
                )
                await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise

        return {
            "agy_conversation_id": session_row["agy_conversation_id"],
            "session_config": {
                "workdir": session_row["workdir"] or "",
                "add_dirs": _loads_json_list(session_row["add_dirs_json"]),
                "model": session_row["model"] or "",
                "effort": session_row["effort"] or "",
                "mode": session_row["mode"] or "",
                "sandbox": None if session_row["sandbox"] is None else bool(session_row["sandbox"]),
            },
            "user_message": {
                "id": user_msg_id,
                "session_id": session_id,
                "role": "user",
                "content": prompt,
                "thinking": "",
                "tool_calls": [],
                "attachments": att_list,
                "status": "done",
                "run_id": None,
                "created_at": now,
                "updated_at": now,
            },
            "assistant_message": {
                "id": assistant_msg_id,
                "session_id": session_id,
                "role": "assistant",
                "content": "",
                "thinking": "",
                "tool_calls": [],
                "attachments": [],
                "status": "streaming",
                "run_id": run_id,
                "created_at": now,
                "updated_at": now,
            },
            "run": {
                "id": run_id,
                "session_id": session_id,
                "assistant_message_id": assistant_msg_id,
                "status": "running",
                "last_seq": 0,
                "error": None,
                "created_at": now,
                "updated_at": now,
                "finished_at": None,
            },
        }

    async def append_event(
        self,
        run_id: str,
        event_type: str,
        payload: dict[str, Any],
        *,
        delta_text: str | None = None,
        thinking_delta: str | None = None,
        tool_call: dict[str, str] | None = None,
        usage: dict[str, Any] | None = None,
        final_content: str | None = None,
        final_status: str | None = None,
        error: str | None = None,
    ) -> dict[str, Any] | None:
        now = utc_now_iso()
        async with self._write_lock:
            try:
                cursor = await self.conn.execute(
                    "SELECT id, session_id, assistant_message_id, status, last_seq FROM runs WHERE id = ?",
                    (run_id,),
                )
                run_row = await cursor.fetchone()
                if run_row is None or run_row["status"] != "running":
                    return None

                seq = int(run_row["last_seq"]) + 1
                enriched_payload = dict(payload)
                enriched_payload["seq"] = seq
                enriched_payload["run_id"] = run_id
                payload_json = json.dumps(enriched_payload, ensure_ascii=False)

                await self.conn.execute(
                    "INSERT INTO run_events(run_id, seq, event_type, payload_json, created_at) VALUES (?, ?, ?, ?, ?)",
                    (run_id, seq, event_type, payload_json, now),
                )

                assistant_msg_id = run_row["assistant_message_id"]
                session_id = run_row["session_id"]

                if delta_text:
                    await self.conn.execute(
                        "UPDATE messages SET content = content || ?, updated_at = ? WHERE id = ?",
                        (delta_text, now, assistant_msg_id),
                    )
                elif final_content is not None:
                    await self.conn.execute(
                        "UPDATE messages SET content = ?, updated_at = ? WHERE id = ?",
                        (final_content, now, assistant_msg_id),
                    )

                if thinking_delta:
                    await self.conn.execute(
                        "UPDATE messages SET thinking = thinking || ?, updated_at = ? WHERE id = ?",
                        (thinking_delta, now, assistant_msg_id),
                    )

                if tool_call is not None:
                    cur_tc = await self.conn.execute(
                        "SELECT tool_calls_json FROM messages WHERE id = ?",
                        (assistant_msg_id,),
                    )
                    tc_row = await cur_tc.fetchone()
                    existing_tcs = _loads_json_list(tc_row["tool_calls_json"] if tc_row else "[]")
                    step_idx = tool_call.get("step_index")
                    matched_idx: int | None = None
                    if step_idx is not None:
                        for i in range(len(existing_tcs) - 1, -1, -1):
                            if isinstance(existing_tcs[i], dict) and existing_tcs[i].get("step_index") == step_idx:
                                matched_idx = i
                                break
                    elif (
                        existing_tcs
                        and isinstance(existing_tcs[-1], dict)
                        and existing_tcs[-1].get("step_index") is None
                        and existing_tcs[-1].get("name") == tool_call.get("name")
                        and existing_tcs[-1].get("summary", "") == tool_call.get("summary", "")
                    ):
                        matched_idx = len(existing_tcs) - 1

                    if matched_idx is not None:
                        merged_tc = dict(existing_tcs[matched_idx])
                        if tool_call.get("output") is not None and tool_call.get("output") != "":
                            merged_tc["output"] = tool_call["output"]
                        if tool_call.get("summary"):
                            merged_tc["summary"] = tool_call["summary"]
                        existing_tcs[matched_idx] = merged_tc
                    else:
                        existing_tcs.append(tool_call)
                    await self.conn.execute(
                        "UPDATE messages SET tool_calls_json = ?, updated_at = ? WHERE id = ?",
                        (json.dumps(existing_tcs, ensure_ascii=False), now, assistant_msg_id),
                    )

                if usage is not None:
                    await self.conn.execute(
                        "UPDATE messages SET usage_json = ?, updated_at = ? WHERE id = ?",
                        (json.dumps(usage, ensure_ascii=False), now, assistant_msg_id),
                    )

                if final_status is not None:
                    await self.conn.execute(
                        """
                        UPDATE runs
                        SET status = ?, error = ?, last_seq = ?, updated_at = ?, finished_at = ?
                        WHERE id = ?
                        """,
                        (final_status, error, seq, now, now, run_id),
                    )
                    msg_status = "done" if final_status == "done" else final_status
                    await self.conn.execute(
                        "UPDATE messages SET status = ?, updated_at = ? WHERE id = ?",
                        (msg_status, now, assistant_msg_id),
                    )
                else:
                    await self.conn.execute(
                        "UPDATE runs SET last_seq = ?, updated_at = ? WHERE id = ?",
                        (seq, now, run_id),
                    )

                await self.conn.execute(
                    "UPDATE sessions SET updated_at = ? WHERE id = ?",
                    (now, session_id),
                )
                await self.conn.commit()
            except BaseException:
                await self.conn.rollback()
                raise

        return {
            "seq": seq,
            "event_type": event_type,
            "payload": enriched_payload,
            "created_at": now,
        }

    async def get_events_after(self, run_id: str, after_seq: int) -> list[dict[str, Any]]:
        cursor = await self.conn.execute(
            """
            SELECT seq, event_type, payload_json, created_at
            FROM run_events
            WHERE run_id = ? AND seq > ?
            ORDER BY seq ASC
            """,
            (run_id, after_seq),
        )
        rows = await cursor.fetchall()
        return [
            {
                "seq": int(row["seq"]),
                "event_type": row["event_type"],
                "payload": json.loads(row["payload_json"]),
                "created_at": row["created_at"],
            }
            for row in rows
        ]
