"""Live end-to-end smoke test against real uvicorn TCP server + real local `agy` CLI."""

from __future__ import annotations

import asyncio
import json
import os
import shutil
import socket
import tempfile
from pathlib import Path

import httpx
import uvicorn

from app.config import Settings
from app.main import create_app


def _find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _parse_sse(raw: str) -> list[dict]:
    events = []
    cur_id = None
    cur_ev = None
    cur_data = []
    for line in raw.splitlines():
        if line.startswith(":"):
            continue
        if line == "":
            if cur_ev is not None:
                events.append(
                    {
                        "id": int(cur_id) if cur_id else None,
                        "event": cur_ev,
                        "data": json.loads("\n".join(cur_data)) if cur_data else {},
                    }
                )
            cur_id, cur_ev, cur_data = None, None, []
        elif line.startswith("id:"):
            cur_id = line.split(":", 1)[1].strip()
        elif line.startswith("event:"):
            cur_ev = line.split(":", 1)[1].strip()
        elif line.startswith("data:"):
            cur_data.append(line.split(":", 1)[1].strip())
    return events


async def main() -> None:
    port = _find_free_port()
    token = "smoke-live-token"
    headers = {"Authorization": f"Bearer {token}"}

    with tempfile.TemporaryDirectory(prefix="agy_smoke_") as tmpdir:
        tmp = Path(tmpdir)
        settings = Settings(
            host="127.0.0.1",
            port=port,
            auth_token=token,
            db_path=tmp / "smoke.db",
            agy_bin=shutil.which(os.getenv("AGY_BIN", "agy")) or os.getenv("AGY_BIN", "agy"),
            agy_workdir=tmp,
            agy_mode="auto",
            agy_model="",
            agy_sandbox=False,
            agy_skip_permissions=False,
            agy_disable_slash_commands=True,
            agy_print_timeout="45s",
            agy_headless_file_auth=True,
            sse_heartbeat_seconds=10.0,
        )
        app = create_app(settings)
        config = uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning")
        server = uvicorn.Server(config)
        serve_task = asyncio.create_task(server.serve())

        base_url = f"http://127.0.0.1:{port}"
        try:
            async with httpx.AsyncClient(base_url=base_url, timeout=60.0) as client:
                for _ in range(40):
                    try:
                        r = await client.get("/healthz")
                        if r.status_code == 200:
                            break
                    except Exception:
                        pass
                    await asyncio.sleep(0.1)

                ping = await client.get("/api/ping", headers=headers)
                assert ping.status_code == 200, ping.text

                session_id = (await client.post("/api/sessions", headers=headers, json={})).json()["session"]["id"]

                # Turn 1 over real TCP SSE
                t1 = (
                    await client.post(
                        f"/api/sessions/{session_id}/messages",
                        headers=headers,
                        json={"content": "Remember the secret codeword BLUEBERRY and reply with only OK."},
                    )
                ).json()
                run1 = t1["run"]["id"]
                sse1 = await client.get(f"/api/runs/{run1}/stream?after_seq=0", headers=headers)
                assert sse1.status_code == 200
                evs1 = _parse_sse(sse1.text)
                assert evs1[-1]["event"] == "done", evs1

                detail1 = (await client.get(f"/api/sessions/{session_id}", headers=headers)).json()
                conv_id = detail1["session"]["agy_conversation_id"]
                assert conv_id, "Expected agy_conversation_id to be captured"
                print(f"Turn 1 OK: conv_id={conv_id}, reply={detail1['messages'][-1]['content'].strip()!r}")

                # Turn 2 verifying --resume works through real FastAPI backend
                t2 = (
                    await client.post(
                        f"/api/sessions/{session_id}/messages",
                        headers=headers,
                        json={"content": "What was the secret codeword? Reply with only the codeword."},
                    )
                ).json()
                run2 = t2["run"]["id"]
                sse2 = await client.get(f"/api/runs/{run2}/stream?after_seq=0", headers=headers)
                assert sse2.status_code == 200
                evs2 = _parse_sse(sse2.text)
                assert evs2[-1]["event"] == "done", evs2

                detail2 = (await client.get(f"/api/sessions/{session_id}", headers=headers)).json()
                reply2 = detail2["messages"][-1]["content"].strip()
                print(f"Turn 2 OK: reply={reply2!r}")
                assert "BLUEBERRY" in reply2.upper(), f"Expected BLUEBERRY in {reply2!r}"
                print("LIVE_AGY_E2E_SMOKE_PASS")
        finally:
            server.should_exit = True
            await serve_task


if __name__ == "__main__":
    asyncio.run(main())
