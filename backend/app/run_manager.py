from __future__ import annotations

import asyncio
import logging
import os
from collections import deque
from collections.abc import AsyncIterator
from typing import Any

from app.agy_runner import build_agy_command, parse_stream_json_line
from app.config import Settings
from app.db import Database

logger = logging.getLogger("agy_mobile.run_manager")

TERMINAL_EVENT_TYPES = {"done", "error", "cancelled"}
TERMINAL_RUN_STATUSES = {"done", "error", "cancelled"}


class RunManager:
    """Manages detached background `agy` runs and lossless SSE replay/tailing."""

    def __init__(self, settings: Settings, db: Database) -> None:
        self.settings = settings
        self.db = db
        self._tasks: dict[str, asyncio.Task[None]] = {}
        self._procs: dict[str, asyncio.subprocess.Process] = {}
        self._cancel_requested: set[str] = set()
        self._subscribers: dict[str, set[asyncio.Queue[dict[str, Any] | None]]] = {}
        self._session_locks: dict[str, asyncio.Lock] = {}

    def session_lock(self, session_id: str) -> asyncio.Lock:
        lock = self._session_locks.get(session_id)
        if lock is None:
            lock = asyncio.Lock()
            self._session_locks[session_id] = lock
        return lock

    def release_session_lock(self, session_id: str) -> None:
        lock = self._session_locks.get(session_id)
        if lock is not None and not lock.locked():
            self._session_locks.pop(session_id, None)

    def start_run(
        self,
        *,
        session_id: str,
        run_id: str,
        prompt: str,
        agy_conversation_id: str | None,
    ) -> None:
        task = asyncio.create_task(
            self._execute_run(
                session_id=session_id,
                run_id=run_id,
                prompt=prompt,
                agy_conversation_id=agy_conversation_id,
            ),
            name=f"agy-run-{run_id}",
        )
        self._tasks[run_id] = task

    async def _publish(self, run_id: str, event: dict[str, Any] | None) -> None:
        queues = list(self._subscribers.get(run_id, ()))
        for queue in queues:
            await queue.put(event)

    async def _emit(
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
        record = await self.db.append_event(
            run_id,
            event_type,
            payload,
            delta_text=delta_text,
            final_content=final_content,
            final_status=final_status,
            error=error,
        )
        if record is not None:
            await self._publish(run_id, record)
        return record

    async def _drain_stderr(
        self,
        stderr: asyncio.StreamReader | None,
        tail: deque[str],
    ) -> None:
        if stderr is None:
            return
        while True:
            raw = await stderr.readline()
            if not raw:
                break
            line = raw.decode("utf-8", errors="replace").rstrip()
            if line:
                tail.append(line)
                logger.debug("agy stderr: %s", line)

    async def _terminate_proc(self, proc: asyncio.subprocess.Process) -> None:
        if proc.returncode is not None:
            return
        try:
            proc.terminate()
        except ProcessLookupError:
            return
        try:
            await asyncio.wait_for(proc.wait(), timeout=3.0)
        except asyncio.TimeoutError:
            try:
                proc.kill()
            except ProcessLookupError:
                return
            await proc.wait()

    async def _execute_run(
        self,
        *,
        session_id: str,
        run_id: str,
        prompt: str,
        agy_conversation_id: str | None,
    ) -> None:
        cmd = build_agy_command(self.settings, prompt, agy_conversation_id)
        stderr_tail: deque[str] = deque(maxlen=50)
        accumulated_parts: list[str] = []
        saved_conv_id = agy_conversation_id
        terminal_emitted = False
        stderr_task: asyncio.Task[None] | None = None
        proc: asyncio.subprocess.Process | None = None

        try:
            await self._emit(run_id, "status", {"label": "Starting agy..."})

            proc_env = os.environ.copy()
            # Under headless systemd services on Linux, desktop GNOME/XFCE keyrings are typically locked.
            # Marking the session as headless/SSH makes agy use its file-based OAuth token storage.
            if self.settings.agy_headless_file_auth and not proc_env.get("SSH_CONNECTION"):
                proc_env["SSH_CONNECTION"] = "127.0.0.1 0 127.0.0.1 22"

            proc = await asyncio.create_subprocess_exec(
                *cmd,
                cwd=str(self.settings.agy_workdir),
                env=proc_env,
                stdin=asyncio.subprocess.DEVNULL,
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
                limit=4 * 1024 * 1024,  # 4 MiB line buffer for large stream-json lines
            )
            self._procs[run_id] = proc
            stderr_task = asyncio.create_task(self._drain_stderr(proc.stderr, stderr_tail))

            assert proc.stdout is not None
            while True:
                raw_line = await proc.stdout.readline()
                if not raw_line:
                    break
                if run_id in self._cancel_requested:
                    break

                parsed = parse_stream_json_line(raw_line.decode("utf-8", errors="replace"))
                if parsed is None:
                    continue

                if parsed.conversation_id and parsed.conversation_id != saved_conv_id:
                    saved_conv_id = parsed.conversation_id
                    await self.db.set_agy_conversation_id(session_id, saved_conv_id)

                if parsed.kind == "init":
                    await self._emit(
                        run_id,
                        "status",
                        {"label": "Thinking...", "conversation_id": saved_conv_id},
                    )
                elif parsed.kind == "delta" and parsed.text:
                    accumulated_parts.append(parsed.text)
                    await self._emit(
                        run_id,
                        "delta",
                        {"text": parsed.text},
                        delta_text=parsed.text,
                    )
                elif parsed.kind == "status" and parsed.status_label:
                    await self._emit(
                        run_id,
                        "status",
                        {
                            "label": parsed.status_label,
                            "step_type": parsed.step_type,
                            "state": parsed.step_state,
                        },
                    )
                elif parsed.kind == "error":
                    msg = parsed.error_message or "agy reported an error"
                    err_content = "".join(accumulated_parts) or f"执行失败：{msg}"
                    await self._emit(
                        run_id,
                        "error",
                        {"message": msg},
                        final_content=err_content if not accumulated_parts else None,
                        final_status="error",
                        error=msg,
                    )
                    terminal_emitted = True
                elif parsed.kind == "result":
                    status_upper = (parsed.result_status or "SUCCESS").upper()
                    if status_upper == "SUCCESS":
                        accumulated = "".join(accumulated_parts)
                        final_text = accumulated
                        if parsed.final_response:
                            if not accumulated:
                                final_text = parsed.final_response
                                await self._emit(
                                    run_id,
                                    "delta",
                                    {"text": parsed.final_response},
                                    delta_text=parsed.final_response,
                                )
                            elif (
                                parsed.final_response.startswith(accumulated)
                                and len(parsed.final_response) > len(accumulated)
                            ):
                                missing_tail = parsed.final_response[len(accumulated) :]
                                final_text = parsed.final_response
                                await self._emit(
                                    run_id,
                                    "delta",
                                    {"text": missing_tail},
                                    delta_text=missing_tail,
                                )
                            elif len(parsed.final_response) > len(accumulated):
                                # Fallback if CLI final_response diverged from partial deltas
                                final_text = parsed.final_response
                                await self._emit(
                                    run_id,
                                    "done",
                                    {
                                        "conversation_id": saved_conv_id,
                                        "usage": parsed.usage,
                                        "length": len(final_text),
                                    },
                                    final_content=final_text,
                                    final_status="done",
                                )
                                terminal_emitted = True
                        if not terminal_emitted:
                            await self._emit(
                                run_id,
                                "done",
                                {
                                    "conversation_id": saved_conv_id,
                                    "usage": parsed.usage,
                                    "length": len(final_text),
                                },
                                final_status="done",
                            )
                            terminal_emitted = True
                    else:
                        msg = parsed.error_message or f"agy finished with status {status_upper}"
                        err_content = "".join(accumulated_parts) or f"执行失败：{msg}"
                        await self._emit(
                            run_id,
                            "error",
                            {"message": msg, "status": status_upper},
                            final_content=err_content if not accumulated_parts else None,
                            final_status="error",
                            error=msg,
                        )
                        terminal_emitted = True

            if run_id in self._cancel_requested:
                await self._terminate_proc(proc)
                if not terminal_emitted:
                    await self._emit(
                        run_id,
                        "cancelled",
                        {"message": "Cancelled by user"},
                        final_status="cancelled",
                    )
                    terminal_emitted = True
            else:
                return_code = await proc.wait()
                if stderr_task is not None:
                    await stderr_task
                    stderr_task = None
                if not terminal_emitted:
                    if return_code == 0:
                        await self._emit(
                            run_id,
                            "done",
                            {"conversation_id": saved_conv_id},
                            final_status="done",
                        )
                    else:
                        detail = "\n".join(list(stderr_tail)[-5:]).strip()
                        msg = f"agy exited with code {return_code}" + (f": {detail}" if detail else "")
                        err_content = "".join(accumulated_parts) or f"执行失败：{msg}"
                        await self._emit(
                            run_id,
                            "error",
                            {"message": msg, "exit_code": return_code},
                            final_content=err_content if not accumulated_parts else None,
                            final_status="error",
                            error=msg,
                        )
                    terminal_emitted = True

        except asyncio.CancelledError:
            if proc is not None:
                await self._terminate_proc(proc)
            if not terminal_emitted:
                await self._emit(
                    run_id,
                    "cancelled",
                    {"message": "Cancelled"},
                    final_status="cancelled",
                )
        except FileNotFoundError:
            msg = f"agy binary not found: {self.settings.agy_bin}"
            logger.error(msg)
            await self._emit(run_id, "error", {"message": msg}, final_status="error", error=msg)
        except Exception as exc:
            logger.exception("Unhandled error during agy run %s", run_id)
            msg = f"Backend execution error: {exc}"
            if not terminal_emitted:
                await self._emit(run_id, "error", {"message": msg}, final_status="error", error=msg)
        finally:
            if proc is not None and proc.returncode is None:
                await self._terminate_proc(proc)
            if stderr_task is not None and not stderr_task.done():
                stderr_task.cancel()
                try:
                    await stderr_task
                except asyncio.CancelledError:
                    pass
            self._procs.pop(run_id, None)
            self._tasks.pop(run_id, None)
            self._cancel_requested.discard(run_id)
            await self._publish(run_id, None)

    async def cancel_run(self, run_id: str) -> bool:
        """Request cancellation of a running task. Returns True if run was active."""
        run = await self.db.get_run(run_id)
        if run["status"] != "running":
            return False

        self._cancel_requested.add(run_id)
        proc = self._procs.get(run_id)
        if proc is not None:
            await self._terminate_proc(proc)

        task = self._tasks.get(run_id)
        if task is not None and not task.done():
            # Wait briefly for graceful loop exit before hard-cancelling the task (avoids mid-DB interrupts).
            try:
                await asyncio.wait_for(asyncio.shield(task), timeout=2.0)
            except asyncio.TimeoutError:
                task.cancel()
                try:
                    await asyncio.wait_for(asyncio.shield(task), timeout=3.0)
                except (asyncio.CancelledError, asyncio.TimeoutError):
                    pass
            except asyncio.CancelledError:
                pass
        else:
            # No live task found even though DB says running; clean up DB state directly.
            await self._emit(
                run_id,
                "cancelled",
                {"message": "Cancelled"},
                final_status="cancelled",
            )
            await self._publish(run_id, None)
        return True

    async def cancel_session_active_run(self, session_id: str) -> None:
        active = await self.db.get_active_run(session_id)
        if active is not None:
            await self.cancel_run(active["id"])

    async def subscribe(self, run_id: str, after_seq: int = 0) -> AsyncIterator[dict[str, Any]]:
        """Yield sequenced events after `after_seq`, seamlessly transitioning from DB replay to live tail."""
        # Verify run exists first
        await self.db.get_run(run_id)

        queue: asyncio.Queue[dict[str, Any] | None] = asyncio.Queue()
        self._subscribers.setdefault(run_id, set()).add(queue)
        last_sent_seq = after_seq

        try:
            # 1. Replay persisted events after cursor
            historical = await self.db.get_events_after(run_id, after_seq)
            for ev in historical:
                if ev["seq"] > last_sent_seq:
                    last_sent_seq = ev["seq"]
                    yield ev
                    if ev["event_type"] in TERMINAL_EVENT_TYPES:
                        return

            # 2. Check if run already finished before subscription attached
            current = await self.db.get_run(run_id)
            if current["status"] in TERMINAL_RUN_STATUSES:
                catchup = await self.db.get_events_after(run_id, last_sent_seq)
                for ev in catchup:
                    if ev["seq"] > last_sent_seq:
                        last_sent_seq = ev["seq"]
                        yield ev
                return

            # 3. Tail live queue with periodic heartbeat
            while True:
                try:
                    ev = await asyncio.wait_for(
                        queue.get(),
                        timeout=self.settings.sse_heartbeat_seconds,
                    )
                except asyncio.TimeoutError:
                    yield {"heartbeat": True}
                    continue

                if ev is None:
                    # Run finished; flush any remaining events persisted right before close
                    catchup = await self.db.get_events_after(run_id, last_sent_seq)
                    for missed in catchup:
                        if missed["seq"] > last_sent_seq:
                            last_sent_seq = missed["seq"]
                            yield missed
                    return

                if ev["seq"] <= last_sent_seq:
                    continue

                last_sent_seq = ev["seq"]
                yield ev
                if ev["event_type"] in TERMINAL_EVENT_TYPES:
                    return
        finally:
            subs = self._subscribers.get(run_id)
            if subs is not None:
                subs.discard(queue)
                if not subs:
                    self._subscribers.pop(run_id, None)

    async def shutdown(self) -> None:
        run_ids = list(self._tasks.keys())
        for run_id in run_ids:
            self._cancel_requested.add(run_id)
            proc = self._procs.get(run_id)
            if proc is not None:
                await self._terminate_proc(proc)
            task = self._tasks.get(run_id)
            if task is not None and not task.done():
                task.cancel()
        if self._tasks:
            await asyncio.gather(*self._tasks.values(), return_exceptions=True)
