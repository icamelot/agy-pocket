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
        await self._conn.execute("PRAGMA foreign_keys=ON;")
        await self._conn.execute("PRAGMA busy_timeout=5000;")
        await self._conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS sessions (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                agy_conversation_id TEXT,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS messages (
                id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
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
            """
        )
        await self._conn.commit()

    async def close(self) -> None:
        if self._conn is not None:
            await self._conn.close()
            self._conn = None

    @property
    def conn(self) -> aiosqlite.Connection:
        if self._conn is None:
            raise RuntimeError("Database is not initialized")
        return self._conn

    async def recover_orphaned_runs(self) -> int:
        """Mark runs left in 'running' state after an unclean server restart as 'error'."""
        now = utc_now_iso()
        err_msg = "Backend restarted while task was still running"
        async with self._write_lock:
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

    async def create_session(self, title: str | None = None) -> dict[str, Any]:
        now = utc_now_iso()
        session_id = uuid.uuid4().hex
        clean_title = (title or "").strip() or "New Chat"
        async with self._write_lock:
            await self.conn.execute(
                "INSERT INTO sessions(id, title, agy_conversation_id, created_at, updated_at) VALUES (?, ?, NULL, ?, ?)",
                (session_id, clean_title, now, now),
            )
            await self.conn.commit()
        return {
            "id": session_id,
            "title": clean_title,
            "agy_conversation_id": None,
            "created_at": now,
            "updated_at": now,
            "active_run_id": None,
            "active_run_status": None,
            "last_message_preview": "",
        }

    async def list_sessions(self) -> list[dict[str, Any]]:
        cursor = await self.conn.execute(
            """
            SELECT
                s.id,
                s.title,
                s.agy_conversation_id,
                s.created_at,
                s.updated_at,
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
            ORDER BY s.updated_at DESC
            """
        )
        rows = await cursor.fetchall()
        results: list[dict[str, Any]] = []
        for row in rows:
            preview = " ".join((row["last_message_content"] or "").split())
            if len(preview) > 80:
                preview = preview[:79].rstrip() + "…"
            results.append(
                {
                    "id": row["id"],
                    "title": row["title"],
                    "agy_conversation_id": row["agy_conversation_id"],
                    "created_at": row["created_at"],
                    "updated_at": row["updated_at"],
                    "active_run_id": row["active_run_id"],
                    "active_run_status": row["active_run_status"],
                    "last_message_preview": preview,
                }
            )
        return results

    async def get_session(self, session_id: str) -> dict[str, Any]:
        cursor = await self.conn.execute(
            "SELECT id, title, agy_conversation_id, created_at, updated_at FROM sessions WHERE id = ?",
            (session_id,),
        )
        row = await cursor.fetchone()
        if row is None:
            raise SessionNotFoundError(session_id)
        return dict(row)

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

    async def get_messages(self, session_id: str) -> list[dict[str, Any]]:
        cursor = await self.conn.execute(
            """
            SELECT id, session_id, role, content, status, run_id, created_at, updated_at
            FROM messages
            WHERE session_id = ?
            ORDER BY created_at ASC, rowid ASC
            """,
            (session_id,),
        )
        rows = await cursor.fetchall()
        return [dict(r) for r in rows]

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

    async def get_session_detail(self, session_id: str) -> dict[str, Any]:
        # Hold _write_lock so session, messages, and active_run.last_seq are read as one atomic snapshot.
        async with self._write_lock:
            session = await self.get_session(session_id)
            messages = await self.get_messages(session_id)
            active_run = await self.get_active_run(session_id)
        return {
            "session": session,
            "messages": messages,
            "active_run": active_run,
        }

    async def create_turn(self, session_id: str, prompt: str) -> dict[str, Any]:
        now = utc_now_iso()
        user_msg_id = uuid.uuid4().hex
        assistant_msg_id = uuid.uuid4().hex
        run_id = uuid.uuid4().hex

        async with self._write_lock:
            cursor = await self.conn.execute(
                "SELECT id, title, agy_conversation_id FROM sessions WHERE id = ?",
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

            # Auto-title if still default
            if session_row["title"] == "New Chat":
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
                INSERT INTO messages(id, session_id, role, content, status, run_id, created_at, updated_at)
                VALUES (?, ?, 'user', ?, 'done', NULL, ?, ?)
                """,
                (user_msg_id, session_id, prompt, now, now),
            )
            await self.conn.execute(
                """
                INSERT INTO messages(id, session_id, role, content, status, run_id, created_at, updated_at)
                VALUES (?, ?, 'assistant', '', 'streaming', ?, ?, ?)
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

        return {
            "agy_conversation_id": session_row["agy_conversation_id"],
            "user_message": {
                "id": user_msg_id,
                "session_id": session_id,
                "role": "user",
                "content": prompt,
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
        final_content: str | None = None,
        final_status: str | None = None,
        error: str | None = None,
    ) -> dict[str, Any] | None:
        """Atomically persist a sequenced event and update message/run state.

        Returns the persisted event record, or None if the run no longer exists or is already terminal.
        """
        now = utc_now_iso()
        async with self._write_lock:
            try:
                cursor = await self.conn.execute(
                    "SELECT id, session_id, assistant_message_id, status, last_seq FROM runs WHERE id = ?",
                    (run_id,),
                )
                run_row = await cursor.fetchone()
                if run_row is None:
                    return None
                if run_row["status"] != "running":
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
        events: list[dict[str, Any]] = []
        for row in rows:
            events.append(
                {
                    "seq": int(row["seq"]),
                    "event_type": row["event_type"],
                    "payload": json.loads(row["payload_json"]),
                    "created_at": row["created_at"],
                }
            )
        return events
