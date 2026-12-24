from __future__ import annotations

import asyncio
import json
import sqlite3
import stat
import sys
from pathlib import Path

import httpx

from app.config import Settings
from app.main import create_app

AUTH_HEADERS = {"Authorization": "Bearer v02-secret"}

FAKE_AGY_V02 = """#!__PYTHON__
import json
import os
import sys
import time

args = sys.argv[1:]
prompt = ""
resume_id = None
model = ""
mode = ""
effort = ""
for i, a in enumerate(args):
    if a in ("-p", "--print") and i + 1 < len(args):
        prompt = args[i + 1]
    elif a in ("--resume", "--conversation") and i + 1 < len(args):
        resume_id = args[i + 1]
    elif a == "--model" and i + 1 < len(args):
        model = args[i + 1]
    elif a == "--mode" and i + 1 < len(args):
        mode = args[i + 1]
    elif a == "--effort" and i + 1 < len(args):
        effort = args[i + 1]

if args and args[0] == "models":
    print("gemini-4-neon-high\\tGemini Neon (High)")
    print("gemini-4-carbon-high\\tGemini Carbon (High)")
    sys.exit(0)

if args and args[0] == "usage":
    print(json.dumps({
        "status": "SUCCESS",
        "response": "Gemini 80%",
        "command": {
            "name": "usage",
            "data": {
                "description": "Quota summary",
                "groups": [
                    {
                        "name": "Gemini Models",
                        "buckets": [
                            {"id": "g-5h", "name": "Five Hour", "window": "5h", "remaining_fraction": 0.8, "reset_time": "2026-12-24T00:00:00Z"}
                        ]
                    }
                ]
            }
        }
    }))
    sys.exit(0)

if args and args[0] in ("mcp", "plugin"):
    print("None configured")
    sys.exit(0)

conv_id = resume_id or "conv-v02-001"
print(json.dumps({"event": "init", "conversation_id": conv_id}), flush=True)

if "SLOW_QUEUE" in prompt:
    time.sleep(0.25)

print(json.dumps({
    "event": "step_update",
    "step_update": {
        "conversation_id": conv_id,
        "step_type": "thinking",
        "state": "ACTIVE",
        "thinking_delta": "Analyzing workspace..."
    }
}), flush=True)

print(json.dumps({
    "event": "step_update",
    "step_update": {
        "conversation_id": conv_id,
        "step_type": "run_command",
        "state": "ACTIVE",
        "tool_name": "run_command",
        "summary": "ls -la"
    }
}), flush=True)

reply = f"cwd={os.getcwd()}|model={model}|mode={mode}|effort={effort}|conv={conv_id}|prompt={prompt}"
print(json.dumps({
    "event": "step_update",
    "step_update": {
        "conversation_id": conv_id,
        "step_type": "agent_response",
        "state": "DONE",
        "text_delta": reply
    }
}), flush=True)
print(json.dumps({
    "event": "result",
    "result": {"conversation_id": conv_id, "status": "SUCCESS", "response": reply}
}), flush=True)
"""


def _make_fake_agy(tmp_path: Path) -> Path:
    script = tmp_path / "fake_agy_v02.py"
    script.write_text(FAKE_AGY_V02.replace("__PYTHON__", sys.executable), encoding="utf-8")
    script.chmod(script.stat().st_mode | stat.S_IEXEC)
    return script


def _seed_fake_desktop_agy(data_dir: Path, project_dir: Path) -> str:
    data_dir.mkdir(parents=True, exist_ok=True)
    conv_id = "desktop-conv-1234"
    db_path = data_dir / "conversation_summaries.db"
    conn = sqlite3.connect(str(db_path))
    conn.executescript(
        """
        CREATE TABLE conversation_summaries (
            conversation_id text PRIMARY KEY,
            title text NOT NULL DEFAULT '',
            preview text NOT NULL DEFAULT '',
            step_count integer NOT NULL DEFAULT 0,
            last_modified_time datetime NOT NULL,
            workspace_uris text NOT NULL,
            status text NOT NULL DEFAULT '',
            project_id text NOT NULL DEFAULT '',
            parent_conversation_id text NOT NULL DEFAULT '',
            nesting_depth integer NOT NULL DEFAULT 0,
            not_fully_idle numeric NOT NULL DEFAULT 0
        );
        CREATE VIRTUAL TABLE conversations_fts USING fts5(
            conversation_id UNINDEXED, title, workspace, project, user_body, agent_body
        );
        """
    )
    ws_json = json.dumps([f"file://{project_dir}"])
    conn.execute(
        """
        INSERT INTO conversation_summaries VALUES
        (?, 'Desktop Existing Task', 'Finished analysis', 4, '2026-12-23T20:00:00Z', ?, 'CASCADE_RUN_STATUS_IDLE', 'proj-1', '', 0, 0),
        ('subagent-999', 'Subagent Worker', 'Checked files', 2, '2026-12-23T20:01:00Z', ?, 'CASCADE_RUN_STATUS_IDLE', 'proj-1', ?, 1, 0)
        """,
        (conv_id, ws_json, ws_json, conv_id),
    )
    conn.execute(
        "INSERT INTO conversations_fts VALUES (?, 'Desktop Existing Task', ?, 'proj-1', 'Check kernel', 'All good')",
        (conv_id, str(project_dir)),
    )
    conn.commit()
    conn.close()

    brain = data_dir / "brain" / conv_id
    logs = brain / ".system_generated" / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    transcript = [
        {"step_index": 0, "type": "USER_INPUT", "content": "<USER_REQUEST>\nAnalyze the repo\n</USER_REQUEST>", "created_at": "2026-12-23T19:59:00Z"},
        {"step_index": 1, "type": "PLANNER_RESPONSE", "thinking": "Inspecting files first", "tool_calls": [{"name": "list_dir", "args": {"Path": str(project_dir)}}], "created_at": "2026-12-23T19:59:05Z"},
        {"step_index": 2, "type": "PLANNER_RESPONSE", "content": "Repo looks healthy.", "created_at": "2026-12-23T19:59:10Z"},
    ]
    (logs / "transcript.jsonl").write_text("\n".join(json.dumps(x) for x in transcript), encoding="utf-8")
    (brain / "report.md").write_text("# Audit Report\nEverything passed.\n", encoding="utf-8")
    (brain / "report.md.metadata.json").write_text(json.dumps({"summary": "Final audit report"}), encoding="utf-8")
    return conv_id


def _make_settings(tmp_path: Path, agy_bin: str, data_dir: Path, workdir: Path) -> Settings:
    return Settings(
        host="127.0.0.1",
        port=8787,
        auth_token="v02-secret",
        db_path=tmp_path / "mobile.db",
        agy_bin=agy_bin,
        agy_workdir=workdir,
        agy_mode="auto",
        agy_model="",
        agy_sandbox=False,
        agy_skip_permissions=False,
        agy_disable_slash_commands=True,
        agy_print_timeout="30s",
        agy_headless_file_auth=True,
        sse_heartbeat_seconds=1.0,
        agy_data_dir=data_dir,
        allowed_roots=(tmp_path,),
        upload_dir=tmp_path / "uploads",
    )


async def test_fs_browser_mkdir_search_and_projects(tmp_path: Path):
    workspace = tmp_path / "workspace"
    workspace.mkdir()
    (workspace / "hello.py").write_text("print('hi')\n", encoding="utf-8")
    fake_agy = _make_fake_agy(tmp_path)
    data_dir = tmp_path / "agy_data"
    _seed_fake_desktop_agy(data_dir, workspace)
    app = create_app(_make_settings(tmp_path, str(fake_agy), data_dir, workspace))

    async with app.router.lifespan_context(app):
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            # List directory
            ls = await client.get(f"/api/fs/list?path={workspace}", headers=AUTH_HEADERS)
            assert ls.status_code == 200
            assert any(e["name"] == "hello.py" for e in ls.json()["entries"])

            # Path traversal outside allowed root rejected with 403
            esc = await client.get("/api/fs/list?path=/etc", headers=AUTH_HEADERS)
            assert esc.status_code == 403

            # Create new folder
            mk = await client.post(
                "/api/fs/mkdir",
                headers=AUTH_HEADERS,
                json={"parent_path": str(workspace), "name": "new-project"},
            )
            assert mk.status_code == 201
            created_dir = mk.json()["entry"]["path"]
            assert Path(created_dir).is_dir()

            # Reject bad folder name
            bad_mk = await client.post(
                "/api/fs/mkdir",
                headers=AUTH_HEADERS,
                json={"parent_path": str(workspace), "name": "../escape"},
            )
            assert bad_mk.status_code == 400

            # Register as pinned project & verify unified projects list
            pr = await client.post(
                "/api/projects",
                headers=AUTH_HEADERS,
                json={"path": created_dir, "name": "My New Project"},
            )
            assert pr.status_code == 201
            plist = (await client.get("/api/projects", headers=AUTH_HEADERS)).json()["projects"]
            assert any(p["path"] == created_dir and p["pinned"] for p in plist)
            assert any(p["path"] == str(workspace) for p in plist)

            # @ file search
            srch = (await client.get(f"/api/fs/search?workdir={workspace}&q=hello", headers=AUTH_HEADERS)).json()
            assert any(f["rel_path"] == "hello.py" for f in srch["files"])


async def test_desktop_session_discovery_artifacts_resume_and_queue(tmp_path: Path):
    workspace = tmp_path / "proj_alpha"
    workspace.mkdir()
    fake_agy = _make_fake_agy(tmp_path)
    data_dir = tmp_path / "agy_data"
    conv_id = _seed_fake_desktop_agy(data_dir, workspace)
    app = create_app(_make_settings(tmp_path, str(fake_agy), data_dir, workspace))

    async with app.router.lifespan_context(app):
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
            # 1. Unified sessions list includes desktop session, hides subagent by default
            listed = (await client.get("/api/sessions", headers=AUTH_HEADERS)).json()["sessions"]
            assert any(s["id"] == f"agy:{conv_id}" and s["workdir"] == str(workspace) for s in listed)
            assert not any(s["agy_conversation_id"] == "subagent-999" for s in listed)

            # 2. Detail reads parsed transcript + artifacts count + subagents count
            detail = (await client.get(f"/api/sessions/agy:{conv_id}", headers=AUTH_HEADERS)).json()
            assert len(detail["messages"]) == 2
            assert detail["messages"][0]["content"] == "Analyze the repo"
            assert detail["messages"][1]["content"] == "Repo looks healthy."
            assert detail["messages"][1]["thinking"] == "Inspecting files first"
            assert detail["messages"][1]["tool_calls"][0]["name"] == "list_dir"
            assert detail["artifacts_count"] == 1
            assert detail["subagents_count"] == 1

            # 3. Artifacts & Subagents endpoints
            arts = (await client.get(f"/api/conversations/{conv_id}/artifacts", headers=AUTH_HEADERS)).json()["artifacts"]
            assert arts[0]["name"] == "report.md"
            art_body = (
                await client.get(f"/api/conversations/{conv_id}/artifacts/content?path=report.md", headers=AUTH_HEADERS)
            ).json()
            assert "Audit Report" in art_body["content"]

            subs = (await client.get(f"/api/conversations/{conv_id}/subagents", headers=AUTH_HEADERS)).json()["subagents"]
            assert subs[0]["agy_conversation_id"] == "subagent-999"

            # 4. Upload attachment + resume desktop session with model/mode/effort + queue a 2nd follow-up!
            up = await client.post(
                "/api/uploads",
                headers=AUTH_HEADERS,
                files={"file": ("notes.txt", b"hello attachment", "text/plain")},
            )
            assert up.status_code == 201
            att = up.json()["attachment"]

            r1 = await client.post(
                f"/api/sessions/agy:{conv_id}/messages",
                headers=AUTH_HEADERS,
                json={
                    "content": "SLOW_QUEUE continue work",
                    "model": "gemini-4-neon-high",
                    "mode": "plan",
                    "effort": "high",
                    "attachments": [att],
                },
            )
            assert r1.status_code == 202
            real_sid = r1.json()["session_id"]

            # Queue follow-up while first turn is running
            r2 = await client.post(
                f"/api/sessions/{real_sid}/messages",
                headers=AUTH_HEADERS,
                json={"content": "Queued follow-up", "queue_if_busy": True},
            )
            assert r2.status_code == 202
            assert r2.json()["queued"] is True

            # Wait for both turn 1 and auto-dispatched queued turn 2 to complete
            for _ in range(40):
                d = (await client.get(f"/api/sessions/{real_sid}", headers=AUTH_HEADERS)).json()
                if d["active_run"] is None and not d["queued_messages"] and len(d["messages"]) >= 6:
                    break
                await asyncio.sleep(0.1)

            final_detail = (await client.get(f"/api/sessions/{real_sid}", headers=AUTH_HEADERS)).json()
            assert len(final_detail["messages"]) == 6
            # Turn 1 verified cwd, model, mode, effort, resume conv_id, thinking, tool_calls, and attachment path!
            turn1_asst = final_detail["messages"][3]
            assert f"cwd={workspace}" in turn1_asst["content"]
            assert "model=gemini-4-neon-high" in turn1_asst["content"]
            assert "mode=plan" in turn1_asst["content"]
            assert "effort=high" in turn1_asst["content"]
            assert f"conv={conv_id}" in turn1_asst["content"]
            assert att["path"] in turn1_asst["content"]
            assert "Analyzing workspace..." in turn1_asst["thinking"]
            assert any(tc["name"] == "run_command" for tc in turn1_asst["tool_calls"])

            # Turn 2 queued follow-up ran automatically!
            turn2_asst = final_detail["messages"][5]
            assert "Queued follow-up" in turn2_asst["content"]

            # 5. Meta endpoints (models, usage, commands, environment)
            models = (await client.get("/api/meta/models", headers=AUTH_HEADERS)).json()["models"]
            assert len(models) == 2
            usage = (await client.get("/api/meta/usage", headers=AUTH_HEADERS)).json()
            assert usage["ok"] is True and usage["groups"][0]["name"] == "Gemini Models"
            cmds = (await client.get("/api/meta/commands", headers=AUTH_HEADERS)).json()["commands"]
            assert any(c["name"] == "/plan" for c in cmds)

            # 6. Path traversal in conversation_id for artifacts is blocked
            bad_art = await client.get("/api/conversations/..%2F..%2Fetc/artifacts", headers=AUTH_HEADERS)
            assert bad_art.status_code == 404 or bad_art.json()["artifacts"] == []
            bad_dot = await client.get("/api/conversations/%2e%2e/artifacts", headers=AUTH_HEADERS)
            assert bad_dot.status_code == 404 or bad_dot.json()["artifacts"] == []
            bad_art_c = await client.get("/api/conversations/%2e%2e/artifacts/content?path=passwd", headers=AUTH_HEADERS)
            assert bad_art_c.status_code in (400, 404)

            # 7. External Web/Desktop turns appended to transcript.jsonl sync back into already-imported mobile session!
            tpath = data_dir / "brain" / conv_id / ".system_generated" / "logs" / "transcript.jsonl"
            existing_lines = tpath.read_text(encoding="utf-8").splitlines()
            existing_lines.extend([
                json.dumps({"step_index": 20, "type": "USER_INPUT", "content": "New turn from desktop web", "created_at": "2026-12-24T23:59:00Z"}),
                json.dumps({"step_index": 21, "type": "PLANNER_RESPONSE", "content": "Synced desktop reply!", "created_at": "2026-12-24T23:59:05Z"}),
            ])
            tpath.write_text("\n".join(existing_lines), encoding="utf-8")
            synced_detail = (await client.get(f"/api/sessions/{real_sid}", headers=AUTH_HEADERS)).json()
            assert any("Synced desktop reply!" in m["content"] for m in synced_detail["messages"])
