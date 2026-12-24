from __future__ import annotations

import asyncio
import logging
from collections import deque
from collections.abc import AsyncIterator
from pathlib import Path
from typing import Any

from app.agy_runner import RunOverrides, build_agy_command, parse_stream_json_line
from app.agy_store import AgyLocalStore
from app.config import Settings
from app.db import Database
from app.workspace_fs import PathAccessError, resolve_safe_path

logger = logging.getLogger("agy_mobile.run_manager")

TERMINAL_EVENT_TYPES = {"done", "error", "cancelled"}
TERMINAL_RUN_STATUSES = {"done", "error", "cancelled"}


def format_prompt_with_attachments(prompt: str, attachments: list[dict[str, Any]] | None) -> str:
    if not attachments:
        return prompt
    lines = [prompt.strip(), "", "[Attached local files on server — inspect if relevant:]"]
    for att in attachments:
        path = att.get("path") or ""
        name = att.get("name") or Path(path).name
        if path:
            lines.append(f"- {name}: {path}")
    return "\n".join(lines).strip()


class RunManager:
    """Manages detached background `agy` runs, lossless SSE replay/tailing, queues, and external watch."""

    def __init__(self, settings: Settings, db: Database, store: AgyLocalStore | None = None) -> None:
        self.settings = settings
        self.db = db
        self.store = store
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
        overrides: RunOverrides | None = None,
    ) -> None:
        task = asyncio.create_task(
            self._execute_run(
                session_id=session_id,
                run_id=run_id,
                prompt=prompt,
                agy_conversation_id=agy_conversation_id,
                overrides=overrides or RunOverrides(),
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
        thinking_delta: str | None = None,
        tool_call: dict[str, str] | None = None,
        usage: dict[str, Any] | None = None,
        final_content: str | None = None,
        final_status: str | None = None,
        error: str | None = None,
    ) -> dict[str, Any] | None:
        record = await self.db.append_event(
            run_id,
            event_type,
            payload,
            delta_text=delta_text,
            thinking_delta=thinking_delta,
            tool_call=tool_call,
            usage=usage,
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
        overrides: RunOverrides,
    ) -> None:
        cmd = build_agy_command(self.settings, prompt, agy_conversation_id, overrides)
        workdir = self.settings.agy_workdir
        if overrides.workdir:
            try:
                candidate = resolve_safe_path(overrides.workdir, self.settings.resolved_allowed_roots())
                if candidate.exists() and candidate.is_dir():
                    workdir = candidate
            except PathAccessError:
                logger.warning("Ignoring disallowed workdir override: %s", overrides.workdir)

        stderr_tail: deque[str] = deque(maxlen=50)
        accumulated_parts: list[str] = []
        seen_tools: set[Any] = set()
        saved_conv_id = agy_conversation_id
        terminal_emitted = False
        completed_successfully = False
        stderr_task: asyncio.Task[None] | None = None
        proc: asyncio.subprocess.Process | None = None

        start_mono = asyncio.get_running_loop().time()
        try:
            await self._emit(run_id, "status", {"label": "正在启动 Antigravity..."})

            proc = await asyncio.create_subprocess_exec(
                *cmd,
                cwd=str(workdir),
                env=self.settings.subprocess_env(),
                stdin=asyncio.subprocess.DEVNULL,
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
                limit=4 * 1024 * 1024,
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
                        {"label": "已连接，正在深度思考...", "conversation_id": saved_conv_id},
                    )
                elif parsed.kind == "delta" and parsed.text:
                    accumulated_parts.append(parsed.text)
                    await self._emit(
                        run_id,
                        "delta",
                        {"text": parsed.text},
                        delta_text=parsed.text,
                    )
                elif parsed.kind == "thinking" and parsed.thinking:
                    await self._emit(
                        run_id,
                        "thinking",
                        {"text": parsed.thinking},
                        thinking_delta=parsed.thinking,
                    )
                elif parsed.kind == "tool" and parsed.tool_name:
                    tc_key: Any = (
                        ("step", parsed.step_index)
                        if parsed.step_index is not None
                        else ("name_summary", parsed.tool_name, parsed.tool_summary or "")
                    )
                    tc_payload: dict[str, Any] = {
                        "name": parsed.tool_name,
                        "summary": parsed.tool_summary or "",
                    }
                    if parsed.step_index is not None:
                        tc_payload["step_index"] = parsed.step_index
                    if parsed.tool_output is not None:
                        tc_payload["output"] = parsed.tool_output
                    # Persist on first sight OR when DONE brings output snippet
                    persist_tc = tc_payload if (tc_key not in seen_tools or parsed.tool_output is not None) else None
                    seen_tools.add(tc_key)
                    await self._emit(
                        run_id,
                        "tool",
                        {
                            "name": parsed.tool_name,
                            "summary": parsed.tool_summary or "",
                            "output": parsed.tool_output if parsed.tool_output is not None else "",
                            "state": parsed.step_state or "",
                            "step_index": parsed.step_index,
                            "label": parsed.status_label or parsed.tool_name,
                        },
                        tool_call=persist_tc,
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
                        duration_s = round(max(0.0, asyncio.get_running_loop().time() - start_mono), 2)
                        usage_meta: dict[str, Any] = dict(parsed.usage or {})
                        usage_meta["duration_seconds"] = duration_s
                        if overrides.model or self.settings.agy_model:
                            usage_meta.setdefault("model", overrides.model or self.settings.agy_model)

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
                                final_text = parsed.final_response
                                await self._emit(
                                    run_id,
                                    "done",
                                    {
                                        "conversation_id": saved_conv_id,
                                        "usage": usage_meta,
                                        "length": len(final_text),
                                    },
                                    usage=usage_meta,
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
                                    "usage": usage_meta,
                                    "length": len(final_text),
                                },
                                usage=usage_meta,
                                final_status="done",
                            )
                            terminal_emitted = True
                        completed_successfully = True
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
                        completed_successfully = True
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
            await self._emit(
                run_id,
                "error",
                {"message": msg},
                final_content=f"执行失败：{msg}",
                final_status="error",
                error=msg,
            )
        except Exception as exc:
            logger.exception("Unhandled error during agy run %s", run_id)
            msg = f"Backend execution error: {exc}"
            if not terminal_emitted:
                await self._emit(
                    run_id,
                    "error",
                    {"message": msg},
                    final_content=f"执行失败：{msg}" if not accumulated_parts else None,
                    final_status="error",
                    error=msg,
                )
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

        # Auto-dispatch next queued follow-up message if this turn completed cleanly
        if completed_successfully:
            await self._dispatch_next_queued(session_id)

    async def _dispatch_next_queued(self, session_id: str) -> None:
        async with self.session_lock(session_id):
            turn = await self.db.pop_and_create_queued_turn(session_id)
            if turn is None:
                return

            sc = turn["session_config"]
            qov = turn.get("queued_overrides") or {}
            effective_workdir = qov.get("workdir") or sc["workdir"] or str(self.settings.agy_workdir)
            resolved_project_id = ""
            if self.store is not None:
                resolved_project_id = await asyncio.to_thread(
                    self.store.resolve_project_id,
                    workdir=effective_workdir,
                    conv_id=turn["agy_conversation_id"],
                )
            overrides = RunOverrides(
                workdir=qov.get("workdir") or sc["workdir"],
                model=qov.get("model") or sc["model"],
                effort=qov.get("effort") or sc["effort"],
                mode=qov.get("mode") or sc["mode"],
                sandbox=qov["sandbox"] if "sandbox" in qov and qov["sandbox"] is not None else sc["sandbox"],
                add_dirs=qov.get("add_dirs") or sc["add_dirs"],
                project_id=resolved_project_id,
            )
            prompt_text = format_prompt_with_attachments(turn["prompt"], turn.get("attachments"))
            self.start_run(
                session_id=session_id,
                run_id=turn["run"]["id"],
                prompt=prompt_text,
                agy_conversation_id=turn["agy_conversation_id"],
                overrides=overrides,
            )

    async def cancel_run(self, run_id: str) -> bool:
        run = await self.db.get_run(run_id)
        if run["status"] != "running":
            return False

        self._cancel_requested.add(run_id)
        proc = self._procs.get(run_id)
        if proc is not None:
            await self._terminate_proc(proc)

        task = self._tasks.get(run_id)
        if task is not None and not task.done():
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
        await self.db.get_run(run_id)

        queue: asyncio.Queue[dict[str, Any] | None] = asyncio.Queue()
        self._subscribers.setdefault(run_id, set()).add(queue)
        last_sent_seq = after_seq

        try:
            historical = await self.db.get_events_after(run_id, after_seq)
            for ev in historical:
                if ev["seq"] > last_sent_seq:
                    last_sent_seq = ev["seq"]
                    yield ev
                    if ev["event_type"] in TERMINAL_EVENT_TYPES:
                        return

            current = await self.db.get_run(run_id)
            if current["status"] in TERMINAL_RUN_STATUSES:
                catchup = await self.db.get_events_after(run_id, last_sent_seq)
                for ev in catchup:
                    if ev["seq"] > last_sent_seq:
                        last_sent_seq = ev["seq"]
                        yield ev
                return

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

    async def watch_external_conversation(
        self,
        conv_id: str,
        store: AgyLocalStore,
        *,
        poll_interval: float = 1.0,
    ) -> AsyncIterator[dict[str, Any]]:
        """Live-tail an externally running desktop `agy` conversation via transcript.jsonl."""
        last_stat_sig: tuple[int, int, bool] | None = None
        last_heartbeat = 0.0
        loop = asyncio.get_running_loop()

        while True:
            meta = await asyncio.to_thread(store.get_conversation_meta, conv_id)
            tpath = store.transcript_path(conv_id)
            stat_mtime, stat_size = 0, 0
            try:
                st = tpath.stat()
                stat_mtime, stat_size = int(st.st_mtime_ns), int(st.st_size)
            except OSError:
                pass
            is_running = bool(meta and meta["is_external_running"])
            stat_sig = (stat_mtime, stat_size, is_running)

            # Avoid re-parsing multi-megabyte transcript.jsonl when the file has not changed
            if stat_sig != last_stat_sig:
                last_stat_sig = stat_sig
                messages, line_count = await asyncio.to_thread(store.read_transcript, conv_id)
                yield {
                    "event_type": "external_snapshot",
                    "payload": {
                        "conversation_id": conv_id,
                        "is_external_running": is_running,
                        "line_count": line_count,
                        "messages": messages,
                    },
                }

            if not is_running:
                yield {
                    "event_type": "done",
                    "payload": {"conversation_id": conv_id, "is_external_running": False},
                }
                return

            now = loop.time()
            if now - last_heartbeat >= self.settings.sse_heartbeat_seconds:
                last_heartbeat = now
                yield {"heartbeat": True}

            await asyncio.sleep(poll_interval)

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
