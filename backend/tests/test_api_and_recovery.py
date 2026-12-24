from __future__ import annotations

import asyncio
import json
import os
import stat
import sys
from pathlib import Path

import httpx
import pytest

from app.agy_runner import parse_stream_json_line
from app.config import Settings
from app.db import Database
from app.main import create_app


FAKE_AGY_SCRIPT = """#!__PYTHON__
import json
import sys
import time

args = sys.argv[1:]
prompt = ""
resume_id = None
for i, a in enumerate(args):
    if a in ("-p", "--print", "--prompt") and i + 1 < len(args):
        prompt = args[i + 1]
    elif a in ("--resume", "--conversation", "-r") and i + 1 < len(args):
        resume_id = args[i + 1]

conv_id = resume_id or "conv-fake-001"

# Emit stderr warning like real Ubuntu AppArmor warning to verify stderr isolation
print("warning: simulated stderr warning", file=sys.stderr, flush=True)

def emit(obj):
    print(json.dumps(obj), flush=True)

emit({"event": "init", "conversation_id": conv_id, "init": {"cwd": "."}})

if "FAIL_NOW" in prompt:
    print("fatal simulated failure", file=sys.stderr, flush=True)
    sys.exit(2)

if "SLOW_CANCEL" in prompt:
    emit({
        "event": "step_update",
        "step_update": {
            "conversation_id": conv_id,
            "step_index": 1,
            "state": "ACTIVE",
            "step_type": "agent_response",
            "text_delta": "Starting long task... ",
        },
    })
    for _ in range(50):
        time.sleep(0.1)
    emit({
        "event": "result",
        "result": {
            "conversation_id": conv_id,
            "status": "SUCCESS",
            "response": "Starting long task... done",
        },
    })
    sys.exit(0)

if "SLOW_STREAM" in prompt:
    chunks = ["Hello ", "from ", "background ", "agy!"]
    emit({
        "event": "step_update",
        "step_update": {
            "conversation_id": conv_id,
            "step_index": 1,
            "state": "ACTIVE",
            "step_type": "run_command",
        },
    })
    for idx, ch in enumerate(chunks):
        time.sleep(0.12)
        emit({
            "event": "step_update",
            "step_update": {
                "conversation_id": conv_id,
                "step_index": 2,
                "state": "ACTIVE" if idx < len(chunks) - 1 else "DONE",
                "step_type": "agent_response",
                "text_delta": ch,
            },
        })
    emit({
        "event": "result",
        "result": {
            "conversation_id": conv_id,
            "status": "SUCCESS",
            "response": "".join(chunks),
            "usage": {"total_tokens": 42},
        },
    })
    sys.exit(0)

reply = f"Echo({conv_id}): {prompt}"
emit({
    "event": "step_update",
    "step_update": {
        "conversation_id": conv_id,
        "step_index": 1,
        "state": "DONE",
        "step_type": "agent_response",
        "text_delta": reply,
    },
})
emit({
    "event": "result",
    "result": {
        "conversation_id": conv_id,
        "status": "SUCCESS",
        "response": reply,
    },
})
"""


def _make_fake_agy(tmp_path: Path) -> Path:
    script = tmp_path / "fake_agy.py"
    script.write_text(FAKE_AGY_SCRIPT.replace("__PYTHON__", sys.executable), encoding="utf-8")
    script.chmod(script.stat().st_mode | stat.S_IEXEC)
    return script


def _make_settings(tmp_path: Path, agy_bin: str) -> Settings:
    return Settings(
        host="127.0.0.1",
        port=8787,
        auth_token="super-secret-token",
        db_path=tmp_path / "test.db",
        agy_bin=agy_bin,
        agy_workdir=tmp_path,
        agy_mode="auto",
        agy_model="",
        agy_sandbox=False,
        agy_skip_permissions=False,
        agy_disable_slash_commands=True,
        agy_print_timeout="30s",
        agy_headless_file_auth=True,
        sse_heartbeat_seconds=0.5,
        agy_data_dir=tmp_path / "empty_agy_data",
        allowed_roots=(tmp_path,),
        upload_dir=tmp_path / "uploads",
    )


def _parse_sse_lines(raw_text: str) -> list[dict]:
    events = []
    cur_id = None
    cur_event = None
    cur_data = []
    for line in raw_text.splitlines():
        if line.startswith(":"):
            continue
        if line == "":
            if cur_event is not None:
                events.append(
                    {
                        "id": int(cur_id) if cur_id is not None else None,
                        "event": cur_event,
                        "data": json.loads("\n".join(cur_data)) if cur_data else {},
                    }
                )
            cur_id = None
            cur_event = None
            cur_data = []
        elif line.startswith("id:"):
            cur_id = line.split(":", 1)[1].strip()
        elif line.startswith("event:"):
            cur_event = line.split(":", 1)[1].strip()
        elif line.startswith("data:"):
            cur_data.append(line.split(":", 1)[1].strip())
    return events


AUTH_HEADERS = {"Authorization": "Bearer super-secret-token"}


def test_parse_real_agy_stream_json_shapes():
    init_ev = parse_stream_json_line(
        '{"event":"init","conversation_id":"abc-123","init":{"cwd":"/tmp"}}'
    )
    assert init_ev is not None
    assert init_ev.kind == "init"
    assert init_ev.conversation_id == "abc-123"

    delta_ev = parse_stream_json_line(
        '{"event":"step_update","step_update":{"conversation_id":"abc-123","step_index":1,"state":"ACTIVE","step_type":"agent_response","text_delta":"Hi"}}'
    )
    assert delta_ev is not None
    assert delta_ev.kind == "delta"
    assert delta_ev.text == "Hi"

    result_ev = parse_stream_json_line(
        '{"event":"result","result":{"conversation_id":"abc-123","status":"SUCCESS","response":"Hi\\n"}}'
    )
    assert result_ev is not None
    assert result_ev.kind == "result"
    assert result_ev.result_status == "SUCCESS"
    assert result_ev.final_response == "Hi\n"

    # Non-JSON stderr-like text is ignored cleanly
    assert parse_stream_json_line("warning: something") is None


async def test_auth_and_session_crud(tmp_path: Path):
    fake_agy = _make_fake_agy(tmp_path)
    app = create_app(_make_settings(tmp_path, str(fake_agy)))

    async with app.router.lifespan_context(app):
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            # healthz is open
            r = await client.get("/healthz")
            assert r.status_code == 200
            assert r.json()["ok"] is True

            # /api/* requires valid Bearer token
            assert (await client.get("/api/ping")).status_code == 401
            assert (
                await client.get("/api/ping", headers={"Authorization": "Bearer wrong"})
            ).status_code == 401
            assert (await client.get("/api/ping", headers=AUTH_HEADERS)).status_code == 200

            # Create, list, get, delete session
            created = await client.post("/api/sessions", headers=AUTH_HEADERS, json={})
            assert created.status_code == 201
            session_id = created.json()["session"]["id"]

            listed = await client.get("/api/sessions", headers=AUTH_HEADERS)
            assert len(listed.json()["sessions"]) == 1
            assert listed.json()["sessions"][0]["id"] == session_id

            deleted = await client.delete(f"/api/sessions/{session_id}", headers=AUTH_HEADERS)
            assert deleted.status_code == 200
            assert (await client.get(f"/api/sessions/{session_id}", headers=AUTH_HEADERS)).status_code == 404


async def test_background_survival_and_lossless_cursor_replay(tmp_path: Path):
    fake_agy = _make_fake_agy(tmp_path)
    app = create_app(_make_settings(tmp_path, str(fake_agy)))

    async with app.router.lifespan_context(app):
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            session_id = (await client.post("/api/sessions", headers=AUTH_HEADERS, json={})).json()["session"]["id"]

            # Trigger slow streaming run
            send_resp = await client.post(
                f"/api/sessions/{session_id}/messages",
                headers=AUTH_HEADERS,
                json={"content": "SLOW_STREAM please"},
            )
            assert send_resp.status_code == 202
            run_id = send_resp.json()["run"]["id"]

            # Concurrent send on same session must be rejected with 409
            busy_resp = await client.post(
                f"/api/sessions/{session_id}/messages",
                headers=AUTH_HEADERS,
                json={"content": "Should fail while busy"},
            )
            assert busy_resp.status_code == 409

            # Simulate mobile client receiving partial events via live RunManager subscription then disconnecting (backgrounding!)
            first_batch_events = []
            stream_iter = app.state.run_manager.subscribe(run_id, after_seq=0)
            try:
                async for ev in stream_iter:
                    if ev.get("heartbeat"):
                        continue
                    first_batch_events.append(
                        {"id": ev["seq"], "event": ev["event_type"], "data": ev["payload"]}
                    )
                    delta_events = [e for e in first_batch_events if e["event"] == "delta"]
                    if len(delta_events) >= 2:
                        break  # Disconnect mid-stream!
            finally:
                await stream_iter.aclose()

            assert len(first_batch_events) >= 2
            assert first_batch_events[-1]["event"] != "done"
            last_seen_seq = first_batch_events[-1]["id"]
            text_part_1 = "".join(
                e["data"]["text"] for e in first_batch_events if e["event"] == "delta"
            )

            # Wait while client is disconnected — backend continues running to completion in background
            await asyncio.sleep(0.35)

            # Reconnect over HTTP SSE from after_seq=last_seen_seq (no lost or duplicate tokens!)
            second_resp = await client.get(
                f"/api/runs/{run_id}/stream?after_seq={last_seen_seq}",
                headers=AUTH_HEADERS,
            )
            assert second_resp.status_code == 200
            second_batch_events = _parse_sse_lines(second_resp.text)

            seqs_1 = [e["id"] for e in first_batch_events]
            seqs_2 = [e["id"] for e in second_batch_events]
            assert all(s > last_seen_seq for s in seqs_2)
            assert len(set(seqs_1).intersection(set(seqs_2))) == 0
            assert second_batch_events[-1]["event"] == "done"

            text_part_2 = "".join(
                e["data"]["text"] for e in second_batch_events if e["event"] == "delta"
            )
            assert text_part_1 + text_part_2 == "Hello from background agy!"

            # Cold-start recovery: GET /api/sessions/{id} has complete persisted history and agy_conversation_id
            detail = (await client.get(f"/api/sessions/{session_id}", headers=AUTH_HEADERS)).json()
            assert detail["session"]["agy_conversation_id"] == "conv-fake-001"
            assert detail["active_run"] is None
            assert len(detail["messages"]) == 2
            assert detail["messages"][1]["content"] == "Hello from background agy!"
            assert detail["messages"][1]["status"] == "done"

            # Second turn resumes same conversation ID
            send_resp_2 = await client.post(
                f"/api/sessions/{session_id}/messages",
                headers=AUTH_HEADERS,
                json={"content": "Second turn"},
            )
            assert send_resp_2.status_code == 202
            run_id_2 = send_resp_2.json()["run"]["id"]
            stream_2 = await client.get(f"/api/runs/{run_id_2}/stream?after_seq=0", headers=AUTH_HEADERS)
            events_2 = _parse_sse_lines(stream_2.text)
            assert events_2[-1]["event"] == "done"
            detail_2 = (await client.get(f"/api/sessions/{session_id}", headers=AUTH_HEADERS)).json()
            assert detail_2["messages"][-1]["content"] == "Echo(conv-fake-001): Second turn"


async def test_cancel_and_error_handling(tmp_path: Path):
    fake_agy = _make_fake_agy(tmp_path)
    app = create_app(_make_settings(tmp_path, str(fake_agy)))

    async with app.router.lifespan_context(app):
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            session_id = (await client.post("/api/sessions", headers=AUTH_HEADERS, json={})).json()["session"]["id"]

            # 1. Start slow run and cancel it
            send_resp = await client.post(
                f"/api/sessions/{session_id}/messages",
                headers=AUTH_HEADERS,
                json={"content": "SLOW_CANCEL"},
            )
            run_id = send_resp.json()["run"]["id"]
            await asyncio.sleep(0.15)

            cancel_resp = await client.post(f"/api/runs/{run_id}/cancel", headers=AUTH_HEADERS)
            assert cancel_resp.status_code == 200
            assert cancel_resp.json()["cancelled"] is True

            replay = await client.get(f"/api/runs/{run_id}/stream?after_seq=0", headers=AUTH_HEADERS)
            events = _parse_sse_lines(replay.text)
            assert events[-1]["event"] == "cancelled"

            # 2. Subprocess non-zero exit records error cleanly
            fail_resp = await client.post(
                f"/api/sessions/{session_id}/messages",
                headers=AUTH_HEADERS,
                json={"content": "FAIL_NOW"},
            )
            fail_run_id = fail_resp.json()["run"]["id"]
            fail_stream = await client.get(
                f"/api/runs/{fail_run_id}/stream?after_seq=0", headers=AUTH_HEADERS
            )
            fail_events = _parse_sse_lines(fail_stream.text)
            assert fail_events[-1]["event"] == "error"
            assert "code 2" in fail_events[-1]["data"]["message"]


async def test_orphan_run_recovery_on_startup(tmp_path: Path):
    db_path = tmp_path / "orphan.db"
    db = Database(db_path)
    await db.init()
    sess = await db.create_session("Interrupted")
    turn = await db.create_turn(sess["id"], "Will crash")
    await db.close()

    # Boot app -> lifespan must recover the stale running task
    fake_agy = _make_fake_agy(tmp_path)
    settings = _make_settings(tmp_path, str(fake_agy))
    settings = Settings(**{**settings.__dict__, "db_path": db_path})
    app = create_app(settings)

    async with app.router.lifespan_context(app):
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            detail = (await client.get(f"/api/sessions/{sess['id']}", headers=AUTH_HEADERS)).json()
            assert detail["active_run"] is None
            assert detail["messages"][1]["status"] == "error"
            run_stream = await client.get(
                f"/api/runs/{turn['run']['id']}/stream?after_seq=0", headers=AUTH_HEADERS
            )
            events = _parse_sse_lines(run_stream.text)
            assert events[-1]["event"] == "error"


async def test_snapshot_atomicity_and_cancel_rollback_safety(tmp_path: Path):
    db = Database(tmp_path / "race.db")
    await db.init()
    try:
        sess = await db.create_session("Atomic Test")
        turn = await db.create_turn(sess["id"], "Race test")
        run_id = turn["run"]["id"]

        # 1. Verify get_session_detail always returns content matching last_seq under concurrent deltas
        async def writer():
            for i in range(1, 21):
                await db.append_event(run_id, "delta", {"text": f"[{i}]"}, delta_text=f"[{i}]")
                await asyncio.sleep(0.002)

        async def reader():
            for _ in range(30):
                detail = await db.get_session_detail(sess["id"])
                active = detail["active_run"]
                if active is None:
                    break
                last_seq = active["last_seq"]
                content = detail["messages"][1]["content"]
                expected = "".join(f"[{k}]" for k in range(1, last_seq + 1))
                assert content == expected, f"Mismatch at last_seq={last_seq}: {content!r} != {expected!r}"
                await asyncio.sleep(0.001)

        await asyncio.gather(writer(), reader())

        # 2. Verify a subsequent terminal cancelled event succeeds cleanly with next sequential seq
        cancelled = await db.append_event(
            run_id,
            "cancelled",
            {"message": "Cancelled cleanly"},
            final_status="cancelled",
        )
        assert cancelled is not None
        assert cancelled["seq"] == 21
        final_run = await db.get_run(run_id)
        assert final_run["status"] == "cancelled"
        assert final_run["last_seq"] == 21
    finally:
        await db.close()

