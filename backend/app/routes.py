from __future__ import annotations

import hmac
import json
from collections.abc import AsyncIterator
from typing import Any

from fastapi import APIRouter, Depends, Header, HTTPException, Query, Request, status
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, Field

from app.config import Settings
from app.db import Database, RunNotFoundError, SessionBusyError, SessionNotFoundError
from app.run_manager import RunManager

router = APIRouter()


class CreateSessionRequest(BaseModel):
    title: str | None = Field(default=None, max_length=120)


class SendMessageRequest(BaseModel):
    content: str = Field(..., min_length=1, max_length=100_000)


def get_settings(request: Request) -> Settings:
    return request.app.state.settings


def get_db(request: Request) -> Database:
    return request.app.state.db


def get_run_manager(request: Request) -> RunManager:
    return request.app.state.run_manager


def require_auth(
    authorization: str | None = Header(default=None),
    settings: Settings = Depends(get_settings),
) -> None:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Missing or invalid Authorization header",
        )
    provided = authorization.removeprefix("Bearer ").strip()
    if not hmac.compare_digest(provided, settings.auth_token):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid auth token",
        )


@router.get("/healthz")
async def healthz() -> dict[str, Any]:
    return {"ok": True, "service": "agy-mobile-backend", "version": "0.1.0"}


@router.get("/api/ping", dependencies=[Depends(require_auth)])
async def ping(settings: Settings = Depends(get_settings)) -> dict[str, Any]:
    return {
        "ok": True,
        "agy_mode": settings.agy_mode or "default",
        "agy_model": settings.agy_model or "default",
    }


@router.get("/api/sessions", dependencies=[Depends(require_auth)])
async def list_sessions(db: Database = Depends(get_db)) -> dict[str, Any]:
    sessions = await db.list_sessions()
    return {"sessions": sessions}


@router.post("/api/sessions", status_code=status.HTTP_201_CREATED, dependencies=[Depends(require_auth)])
async def create_session(
    body: CreateSessionRequest | None = None,
    db: Database = Depends(get_db),
) -> dict[str, Any]:
    session = await db.create_session(title=body.title if body else None)
    return {"session": session}


@router.get("/api/sessions/{session_id}", dependencies=[Depends(require_auth)])
async def get_session_detail(
    session_id: str,
    db: Database = Depends(get_db),
) -> dict[str, Any]:
    try:
        return await db.get_session_detail(session_id)
    except SessionNotFoundError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")


@router.delete("/api/sessions/{session_id}", dependencies=[Depends(require_auth)])
async def delete_session(
    session_id: str,
    db: Database = Depends(get_db),
    run_manager: RunManager = Depends(get_run_manager),
) -> dict[str, Any]:
    async with run_manager.session_lock(session_id):
        try:
            await db.get_session(session_id)
        except SessionNotFoundError:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")
        await run_manager.cancel_session_active_run(session_id)
        await db.delete_session(session_id)
    run_manager.release_session_lock(session_id)
    return {"deleted": True, "id": session_id}


@router.post(
    "/api/sessions/{session_id}/messages",
    status_code=status.HTTP_202_ACCEPTED,
    dependencies=[Depends(require_auth)],
)
async def send_message(
    session_id: str,
    body: SendMessageRequest,
    db: Database = Depends(get_db),
    run_manager: RunManager = Depends(get_run_manager),
) -> dict[str, Any]:
    prompt = body.content.strip()
    if not prompt:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Message content cannot be blank")

    async with run_manager.session_lock(session_id):
        try:
            turn = await db.create_turn(session_id, prompt)
        except SessionNotFoundError:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")
        except SessionBusyError:
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="A task is already running for this session",
            )

        run_manager.start_run(
            session_id=session_id,
            run_id=turn["run"]["id"],
            prompt=prompt,
            agy_conversation_id=turn["agy_conversation_id"],
        )

    return {
        "user_message": turn["user_message"],
        "assistant_message": turn["assistant_message"],
        "run": turn["run"],
    }


@router.get("/api/runs/{run_id}/stream", dependencies=[Depends(require_auth)])
async def stream_run(
    run_id: str,
    after_seq: int = Query(default=0, ge=0),
    db: Database = Depends(get_db),
    run_manager: RunManager = Depends(get_run_manager),
) -> StreamingResponse:
    try:
        await db.get_run(run_id)
    except RunNotFoundError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Run not found")

    async def event_generator() -> AsyncIterator[str]:
        async for item in run_manager.subscribe(run_id, after_seq=after_seq):
            if item.get("heartbeat"):
                yield ": keep-alive\n\n"
                continue
            seq = item["seq"]
            event_type = item["event_type"]
            data = json.dumps(item["payload"], ensure_ascii=False)
            yield f"id: {seq}\nevent: {event_type}\ndata: {data}\n\n"

    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        },
    )


@router.post("/api/runs/{run_id}/cancel", dependencies=[Depends(require_auth)])
async def cancel_run(
    run_id: str,
    run_manager: RunManager = Depends(get_run_manager),
) -> dict[str, Any]:
    try:
        cancelled = await run_manager.cancel_run(run_id)
    except RunNotFoundError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Run not found")
    return {"run_id": run_id, "cancelled": cancelled}
