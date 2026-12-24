from __future__ import annotations

import asyncio
import hmac
import json
import mimetypes
import re
import uuid
from collections.abc import AsyncIterator
from pathlib import Path
from typing import Any

from fastapi import APIRouter, Depends, File, Header, HTTPException, Query, Request, UploadFile, status
from fastapi.responses import FileResponse, StreamingResponse
from pydantic import BaseModel, Field

from app.agy_runner import RunOverrides
from app.agy_store import AgyLocalStore, project_name_from_path
from app.config import Settings
from app.db import Database, RunNotFoundError, SessionBusyError, SessionNotFoundError
from app.run_manager import RunManager, format_prompt_with_attachments
from app.workspace_fs import (
    PathAccessError,
    create_directory,
    get_git_diff,
    list_directory,
    resolve_safe_path,
    search_files,
)

router = APIRouter()

MAX_UPLOAD_BYTES = 25 * 1024 * 1024
SAFE_FILENAME_RE = re.compile(r"[^A-Za-z0-9._-]+")


class CreateProjectRequest(BaseModel):
    path: str = Field(..., min_length=1, max_length=1000)
    name: str | None = Field(default=None, max_length=120)
    pinned: bool = True


class MkdirRequest(BaseModel):
    parent_path: str = Field(..., min_length=1, max_length=1000)
    name: str = Field(..., min_length=1, max_length=120)


class CreateSessionRequest(BaseModel):
    title: str | None = Field(default=None, max_length=120)
    workdir: str | None = Field(default=None, max_length=1000)
    model: str | None = Field(default=None, max_length=120)
    effort: str | None = Field(default=None, max_length=32)
    mode: str | None = Field(default=None, max_length=32)
    sandbox: bool | None = None
    add_dirs: list[str] | None = None


class UpdateSessionRequest(BaseModel):
    title: str | None = Field(default=None, max_length=120)
    workdir: str | None = Field(default=None, max_length=1000)
    model: str | None = Field(default=None, max_length=120)
    effort: str | None = Field(default=None, max_length=32)
    mode: str | None = Field(default=None, max_length=32)
    sandbox: bool | None = None
    add_dirs: list[str] | None = None
    pinned: bool | None = None
    archived: bool | None = None


class AttachmentRef(BaseModel):
    name: str
    path: str
    mime_type: str = ""
    size: int = 0


class SendMessageRequest(BaseModel):
    content: str = Field(..., min_length=1, max_length=100_000)
    attachments: list[AttachmentRef] = Field(default_factory=list)
    workdir: str | None = None
    model: str | None = None
    effort: str | None = None
    mode: str | None = None
    sandbox: bool | None = None
    add_dirs: list[str] | None = None
    queue_if_busy: bool = False


def get_settings(request: Request) -> Settings:
    return request.app.state.settings


def get_db(request: Request) -> Database:
    return request.app.state.db


def get_run_manager(request: Request) -> RunManager:
    return request.app.state.run_manager


def get_agy_store(request: Request) -> AgyLocalStore:
    return request.app.state.agy_store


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


def _validate_optional_workdir(raw: str | None, settings: Settings) -> str:
    if not raw or not raw.strip():
        return ""
    try:
        resolved = resolve_safe_path(raw, settings.resolved_allowed_roots())
    except PathAccessError as exc:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc))
    if not resolved.exists() or not resolved.is_dir():
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=f"Directory does not exist: {resolved}")
    return str(resolved)


def _validate_add_dirs(raw_dirs: list[str] | None, settings: Settings) -> list[str]:
    if not raw_dirs:
        return []
    out: list[str] = []
    for d in raw_dirs:
        v = _validate_optional_workdir(d, settings)
        if v and v not in out:
            out.append(v)
    return out


async def _ensure_imported_session(
    session_id: str,
    db: Database,
    store: AgyLocalStore,
    run_manager: RunManager,
    settings: Settings,
) -> dict[str, Any]:
    """Resolve either a local session ID or `agy:<conv_id>` into a persisted local session."""
    if not session_id.startswith("agy:"):
        return await db.get_session(session_id)

    conv_id = session_id.removeprefix("agy:").strip()
    async with run_manager.session_lock(f"import:{conv_id}"):
        existing = await db.get_session_by_agy_id(conv_id)
        if existing is not None:
            return existing

        meta = await asyncio.to_thread(store.get_conversation_meta, conv_id)
        if meta is None:
            raise SessionNotFoundError(session_id)

        # Enforce allowed_roots on imported desktop workdirs; fall back safely if outside roots
        raw_workdir = meta.get("workdir") or ""
        workdir = str(settings.agy_workdir)
        if raw_workdir:
            try:
                resolved = resolve_safe_path(raw_workdir, settings.resolved_allowed_roots())
                if resolved.exists() and resolved.is_dir():
                    workdir = str(resolved)
            except PathAccessError:
                pass

        created = await db.create_session(
            title=meta.get("title") or "Imported Chat",
            workdir=workdir,
            agy_conversation_id=conv_id,
        )
        transcript_msgs, _ = await asyncio.to_thread(store.read_transcript, conv_id, session_id=created["id"])
        if transcript_msgs:
            await db.import_transcript_messages(created["id"], transcript_msgs)
        return await db.get_session(created["id"])


# --- Health & Metadata ---


@router.get("/healthz")
async def healthz() -> dict[str, Any]:
    return {"ok": True, "service": "agy-mobile-backend", "version": "0.5.0"}


@router.get("/api/ping", dependencies=[Depends(require_auth)])
async def ping(
    settings: Settings = Depends(get_settings),
    store: AgyLocalStore = Depends(get_agy_store),
) -> dict[str, Any]:
    rc_status = await store.get_remote_control_status()
    defaults = store.resolve_default_model()
    return {
        "ok": True,
        "version": "0.5.0",
        "agy_mode": defaults["default_mode"],
        "agy_model": defaults["default_model_label"],
        "default_model_id": defaults["default_model_id"],
        "default_model_label": defaults["default_model_label"],
        "default_workdir": str(settings.agy_workdir),
        "remote_control_active": bool(rc_status.get("active")),
        "remote_control_instance": rc_status.get("instance_name") or "",
    }


@router.get("/api/meta/models", dependencies=[Depends(require_auth)])
async def get_models(
    refresh: bool = Query(default=False),
    store: AgyLocalStore = Depends(get_agy_store),
) -> dict[str, Any]:
    models = await store.get_models(force_refresh=refresh)
    defaults = store.resolve_default_model(models)
    return {
        "models": models,
        "default_model_id": defaults["default_model_id"],
        "default_model_label": defaults["default_model_label"],
        "default_mode": defaults["default_mode"],
    }


@router.get("/api/meta/usage", dependencies=[Depends(require_auth)])
async def get_usage(
    refresh: bool = Query(default=False),
    store: AgyLocalStore = Depends(get_agy_store),
) -> dict[str, Any]:
    return await store.get_usage(force_refresh=refresh)


@router.get("/api/meta/commands", dependencies=[Depends(require_auth)])
async def get_commands(store: AgyLocalStore = Depends(get_agy_store)) -> dict[str, Any]:
    commands = await asyncio.to_thread(store.list_commands)
    return {"commands": commands}


@router.get("/api/meta/environment", dependencies=[Depends(require_auth)])
async def get_environment(
    refresh: bool = Query(default=False),
    store: AgyLocalStore = Depends(get_agy_store),
) -> dict[str, Any]:
    return await store.get_environment(force_refresh=refresh)


# --- Projects & Filesystem Browser ---


@router.get("/api/projects", dependencies=[Depends(require_auth)])
async def list_projects(
    db: Database = Depends(get_db),
    store: AgyLocalStore = Depends(get_agy_store),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    saved = await db.list_projects()
    discovered = await asyncio.to_thread(store.discover_workspaces)
    mobile_sessions = await db.list_sessions(include_archived=False)

    merged: dict[str, dict[str, Any]] = {}
    for p in saved:
        merged[p["path"]] = {
            "id": p["id"],
            "name": p["name"],
            "path": p["path"],
            "pinned": p["pinned"],
            "session_count": 0,
            "running_count": 0,
            "last_activity": p["updated_at"],
        }

    for d in discovered:
        path = d["path"]
        if path in merged:
            merged[path]["session_count"] += d["session_count"]
            merged[path]["running_count"] += d["running_count"]
            if d["last_activity"] > merged[path]["last_activity"]:
                merged[path]["last_activity"] = d["last_activity"]
        else:
            merged[path] = {
                "id": "",
                "name": d["name"],
                "path": path,
                "pinned": False,
                "session_count": d["session_count"],
                "running_count": d["running_count"],
                "last_activity": d["last_activity"],
            }

    for s in mobile_sessions:
        path = s.get("workdir") or str(settings.agy_workdir)
        if path in merged:
            if not s.get("agy_conversation_id"):
                merged[path]["session_count"] += 1
            if s.get("active_run_status") == "running":
                merged[path]["running_count"] += 1
            if (s.get("updated_at") or "") > merged[path]["last_activity"]:
                merged[path]["last_activity"] = s.get("updated_at") or ""
        else:
            merged[path] = {
                "id": "",
                "name": project_name_from_path(path),
                "path": path,
                "pinned": False,
                "session_count": 1,
                "running_count": 1 if s.get("active_run_status") == "running" else 0,
                "last_activity": s.get("updated_at") or "",
            }

    projects = sorted(
        merged.values(),
        key=lambda x: (not x["pinned"], -(x["running_count"]), x["last_activity"]),
        reverse=False,
    )
    # Sort pinned first, then by last_activity descending
    projects.sort(key=lambda x: x["last_activity"], reverse=True)
    projects.sort(key=lambda x: (0 if x["pinned"] else 1))
    return {"projects": projects, "default_workdir": str(settings.agy_workdir)}


@router.post("/api/projects", status_code=status.HTTP_201_CREATED, dependencies=[Depends(require_auth)])
async def create_project(
    body: CreateProjectRequest,
    db: Database = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    norm_path = _validate_optional_workdir(body.path, settings)
    project = await db.upsert_project(norm_path, name=body.name, pinned=body.pinned)
    return {"project": project}


@router.delete("/api/projects/{project_id}", dependencies=[Depends(require_auth)])
async def delete_project(project_id: str, db: Database = Depends(get_db)) -> dict[str, Any]:
    deleted = await db.delete_project(project_id)
    if not deleted:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Project not found")
    return {"deleted": True, "id": project_id}


@router.get("/api/fs/list", dependencies=[Depends(require_auth)])
async def fs_list(
    path: str | None = Query(default=None),
    show_hidden: bool = Query(default=False),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    try:
        return await asyncio.to_thread(
            list_directory,
            path,
            settings.resolved_allowed_roots(),
            default_root=settings.agy_workdir,
            show_hidden=show_hidden,
        )
    except PathAccessError as exc:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc))
    except FileNotFoundError as exc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc))


@router.post("/api/fs/mkdir", status_code=status.HTTP_201_CREATED, dependencies=[Depends(require_auth)])
async def fs_mkdir(
    body: MkdirRequest,
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    try:
        entry = await asyncio.to_thread(
            create_directory,
            body.parent_path,
            body.name,
            settings.resolved_allowed_roots(),
        )
        return {"entry": entry}
    except PathAccessError as exc:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc))
    except FileNotFoundError as exc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc))
    except FileExistsError:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Folder already exists")
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc))


@router.get("/api/fs/search", dependencies=[Depends(require_auth)])
async def fs_search(
    workdir: str | None = Query(default=None),
    q: str = Query(default=""),
    limit: int = Query(default=30, ge=1, le=100),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    target = workdir or str(settings.agy_workdir)
    try:
        items = await asyncio.to_thread(
            search_files,
            target,
            q,
            settings.resolved_allowed_roots(),
            limit=limit,
        )
        return {"files": items, "workdir": target}
    except PathAccessError as exc:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc))


@router.get("/api/git/diff", dependencies=[Depends(require_auth)])
async def git_diff(
    workdir: str | None = Query(default=None),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    target = workdir or str(settings.agy_workdir)
    try:
        return await get_git_diff(target, settings.resolved_allowed_roots())
    except PathAccessError as exc:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail=str(exc))


# --- File / Image Uploads ---


@router.post("/api/uploads", status_code=status.HTTP_201_CREATED, dependencies=[Depends(require_auth)])
async def upload_file(
    file: UploadFile = File(...),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    raw_name = Path(file.filename or "upload.bin").name
    safe_name = SAFE_FILENAME_RE.sub("_", raw_name).strip("._") or "upload.bin"
    settings.upload_dir.mkdir(parents=True, exist_ok=True)
    dest = (settings.upload_dir / f"{uuid.uuid4().hex[:12]}_{safe_name}").resolve()

    total = 0
    with dest.open("wb") as out:
        while True:
            chunk = await file.read(64 * 1024)
            if not chunk:
                break
            total += len(chunk)
            if total > MAX_UPLOAD_BYTES:
                out.close()
                dest.unlink(missing_ok=True)
                raise HTTPException(
                    status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
                    detail="File exceeds 25MB limit",
                )
            out.write(chunk)

    mime = file.content_type or mimetypes.guess_type(safe_name)[0] or "application/octet-stream"
    return {
        "attachment": {
            "name": raw_name,
            "path": str(dest),
            "mime_type": mime,
            "size": total,
        }
    }


# --- Unified Sessions (Mobile + Local Desktop AGY) ---


@router.get("/api/sessions", dependencies=[Depends(require_auth)])
async def list_sessions(
    q: str | None = Query(default=None),
    workdir: str | None = Query(default=None),
    status_filter: str | None = Query(default=None, alias="status"),
    pinned_only: bool = Query(default=False),
    include_archived: bool = Query(default=False),
    include_subagents: bool = Query(default=False),
    include_desktop: bool = Query(default=True),
    db: Database = Depends(get_db),
    store: AgyLocalStore = Depends(get_agy_store),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    mobile = await db.list_sessions(include_archived=include_archived)
    by_agy_id: dict[str, dict[str, Any]] = {}
    unified: list[dict[str, Any]] = []

    q_lower = (q or "").strip().lower()
    norm_workdir = str(Path(workdir).expanduser().resolve()) if workdir and workdir.strip() else None

    for m in mobile:
        m_workdir = m.get("workdir") or str(settings.agy_workdir)
        m["workdir"] = m_workdir
        m["project_name"] = project_name_from_path(m_workdir)
        m["is_external_running"] = False
        if m.get("agy_conversation_id"):
            by_agy_id[m["agy_conversation_id"]] = m
        unified.append(m)

    if include_desktop:
        desktop = await asyncio.to_thread(
            store.list_conversations,
            query=q,
            workspace=norm_workdir,
            include_subagents=include_subagents,
            limit=120,
        )
        for d in desktop:
            conv_id = d["agy_conversation_id"]
            if conv_id in by_agy_id:
                linked = by_agy_id[conv_id]
                if d["is_external_running"] and linked.get("active_run_status") != "running":
                    linked["is_external_running"] = True
                    linked["active_run_status"] = "running"
                if (d["updated_at"] or "") > (linked.get("updated_at") or ""):
                    linked["updated_at"] = d["updated_at"]
                    if d.get("preview"):
                        linked["last_message_preview"] = d["preview"]
                    if d.get("title") and linked.get("title") in {"New Chat", "(未命名会话)", ""}:
                        linked["title"] = d["title"]
                elif not linked.get("last_message_preview") and d.get("preview"):
                    linked["last_message_preview"] = d["preview"]
                continue

            unified.append(
                {
                    "id": d["id"],
                    "title": d["title"],
                    "agy_conversation_id": conv_id,
                    "workdir": d["workdir"],
                    "add_dirs": [],
                    "model": "",
                    "effort": "",
                    "mode": "",
                    "sandbox": None,
                    "pinned": False,
                    "archived": False,
                    "source": "desktop",
                    "project_name": d["project_name"],
                    "created_at": d["updated_at"],
                    "updated_at": d["updated_at"],
                    "active_run_id": None,
                    "active_run_status": "running" if d["is_external_running"] else None,
                    "is_external_running": d["is_external_running"],
                    "last_message_preview": d["preview"],
                    "parent_conversation_id": d["parent_conversation_id"],
                }
            )

    filtered: list[dict[str, Any]] = []
    for item in unified:
        if norm_workdir and item.get("workdir") != norm_workdir:
            continue
        if pinned_only and not item.get("pinned"):
            continue
        if status_filter == "running":
            if item.get("active_run_status") != "running" and not item.get("is_external_running"):
                continue
        if q_lower and item.get("source") == "mobile":
            hay = f"{item.get('title', '')} {item.get('last_message_preview', '')} {item.get('workdir', '')}".lower()
            if q_lower not in hay:
                continue
        filtered.append(item)

    filtered.sort(key=lambda x: x.get("updated_at") or "", reverse=True)
    filtered.sort(key=lambda x: (0 if x.get("pinned") else 1, 0 if (x.get("active_run_status") == "running" or x.get("is_external_running")) else 1))
    return {"sessions": filtered}


@router.post("/api/sessions", status_code=status.HTTP_201_CREATED, dependencies=[Depends(require_auth)])
async def create_session(
    body: CreateSessionRequest | None = None,
    db: Database = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    workdir = _validate_optional_workdir(body.workdir if body else None, settings) or str(settings.agy_workdir)
    add_dirs = _validate_add_dirs(body.add_dirs if body else None, settings)
    session = await db.create_session(
        title=body.title if body else None,
        workdir=workdir,
        model=(body.model or "").strip() if body else "",
        effort=(body.effort or "").strip() if body else "",
        mode=(body.mode or "").strip() if body else "",
        sandbox=body.sandbox if body else None,
        add_dirs=add_dirs,
    )
    session["project_name"] = project_name_from_path(workdir)
    session["is_external_running"] = False
    return {"session": session}


@router.patch("/api/sessions/{session_id}", dependencies=[Depends(require_auth)])
async def update_session(
    session_id: str,
    body: UpdateSessionRequest,
    db: Database = Depends(get_db),
    run_manager: RunManager = Depends(get_run_manager),
    store: AgyLocalStore = Depends(get_agy_store),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    try:
        session = await _ensure_imported_session(session_id, db, store, run_manager, settings)
    except SessionNotFoundError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")

    updates = body.model_dump(exclude_unset=True)
    if "workdir" in updates and updates["workdir"] is not None:
        updates["workdir"] = _validate_optional_workdir(updates["workdir"], settings)
    if "add_dirs" in updates and updates["add_dirs"] is not None:
        updates["add_dirs"] = _validate_add_dirs(updates["add_dirs"], settings)

    updated = await db.update_session(session["id"], updates)
    updated["project_name"] = project_name_from_path(updated.get("workdir") or str(settings.agy_workdir))
    return {"session": updated}


@router.get("/api/sessions/{session_id}", dependencies=[Depends(require_auth)])
async def get_session_detail(
    session_id: str,
    db: Database = Depends(get_db),
    store: AgyLocalStore = Depends(get_agy_store),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    if session_id.startswith("agy:"):
        conv_id = session_id.removeprefix("agy:").strip()
        existing = await db.get_session_by_agy_id(conv_id)
        if existing is None:
            meta = await asyncio.to_thread(store.get_conversation_meta, conv_id)
            if meta is None:
                raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")
            messages, _ = await asyncio.to_thread(store.read_transcript, conv_id, session_id=session_id)
            artifacts = await asyncio.to_thread(store.list_artifacts, conv_id)
            subagents = await asyncio.to_thread(store.list_subagents, conv_id)
            return {
                "session": {
                    "id": session_id,
                    "title": meta["title"],
                    "agy_conversation_id": conv_id,
                    "workdir": meta["workdir"] or str(settings.agy_workdir),
                    "add_dirs": [],
                    "model": "",
                    "effort": "",
                    "mode": "",
                    "sandbox": None,
                    "pinned": False,
                    "archived": False,
                    "source": "desktop",
                    "project_name": meta["project_name"],
                    "created_at": meta["updated_at"],
                    "updated_at": meta["updated_at"],
                    "is_external_running": meta["is_external_running"],
                },
                "messages": messages,
                "active_run": None,
                "queued_messages": [],
                "is_external_running": meta["is_external_running"],
                "artifacts_count": len(artifacts),
                "subagents_count": len(subagents),
            }
        session_id = existing["id"]

    try:
        detail = await db.get_session_detail(session_id)
    except SessionNotFoundError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")

    session = detail["session"]
    workdir = session.get("workdir") or str(settings.agy_workdir)
    session["workdir"] = workdir
    session["project_name"] = project_name_from_path(workdir)

    conv_id = session.get("agy_conversation_id")
    is_external_running = False
    artifacts_count = 0
    subagents_count = 0
    if conv_id:
        meta = await asyncio.to_thread(store.get_conversation_meta, conv_id)
        if detail["active_run"] is None:
            is_external_running = bool(meta and meta["is_external_running"])
            # Always reconcile idle linked sessions against authoritative agy transcript.jsonl
            # so turns added from Web/Desktop/CLI appear immediately on mobile!
            live_msgs, _ = await asyncio.to_thread(store.read_transcript, conv_id, session_id=session["id"])
            local_non_error = [m for m in detail["messages"] if m.get("status") != "error"]
            live_last_ts = live_msgs[-1].get("updated_at", "") if live_msgs else ""
            local_last_ts = local_non_error[-1].get("updated_at", "") if local_non_error else ""
            has_newer_transcript = bool(
                live_msgs
                and (
                    len(live_msgs) > len(local_non_error)
                    or (live_last_ts and live_last_ts > local_last_ts)
                    or (len(live_msgs) == len(local_non_error) and live_msgs[-1].get("content", "") != local_non_error[-1].get("content", ""))
                )
            )
            if is_external_running:
                if live_msgs:
                    detail["messages"] = live_msgs
            elif has_newer_transcript:
                meta_title = meta.get("title") if meta else None
                meta_updated = meta.get("updated_at") if meta else live_last_ts
                applied_title = (
                    meta_title
                    if meta_title and session.get("title") in {"New Chat", "(未命名会话)", ""}
                    else None
                )
                synced = await db.sync_transcript_messages(
                    session["id"],
                    live_msgs,
                    new_title=applied_title,
                    new_updated_at=meta_updated or None,
                )
                detail["messages"] = synced
                if applied_title:
                    session["title"] = applied_title
                if meta_updated:
                    session["updated_at"] = meta_updated
        artifacts_count = len(await asyncio.to_thread(store.list_artifacts, conv_id))
        subagents_count = len(await asyncio.to_thread(store.list_subagents, conv_id))

    session["is_external_running"] = is_external_running
    detail["is_external_running"] = is_external_running
    detail["artifacts_count"] = artifacts_count
    detail["subagents_count"] = subagents_count
    return detail


@router.delete("/api/sessions/{session_id}", dependencies=[Depends(require_auth)])
async def delete_session(
    session_id: str,
    db: Database = Depends(get_db),
    run_manager: RunManager = Depends(get_run_manager),
) -> dict[str, Any]:
    if session_id.startswith("agy:"):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Desktop agy sessions are read-only in list; archive or clean them via agy CLI",
        )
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
    store: AgyLocalStore = Depends(get_agy_store),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    prompt = body.content.strip()
    if not prompt:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Message content cannot be blank")

    try:
        resolved_session = await _ensure_imported_session(session_id, db, store, run_manager, settings)
    except SessionNotFoundError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")

    # Prevent racing a desktop agy process actively running this same conversation
    ext_conv_id = resolved_session.get("agy_conversation_id")
    if ext_conv_id:
        ext_meta = await asyncio.to_thread(store.get_conversation_meta, ext_conv_id)
        active_mobile = await db.get_active_run(resolved_session["id"])
        if ext_meta and ext_meta["is_external_running"] and active_mobile is None:
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="电脑端正在运行该会话，请等待当前轮完成后再接管续聊",
            )

    real_session_id = resolved_session["id"]
    attachments_dicts = [a.model_dump() for a in body.attachments]
    override_workdir = _validate_optional_workdir(body.workdir, settings) if body.workdir else ""
    override_add_dirs = _validate_add_dirs(body.add_dirs, settings) if body.add_dirs else None

    async with run_manager.session_lock(real_session_id):
        try:
            turn = await db.create_turn(real_session_id, prompt, attachments=attachments_dicts)
        except SessionNotFoundError:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")
        except SessionBusyError:
            if body.queue_if_busy:
                queued = await db.enqueue_message(
                    real_session_id,
                    prompt,
                    attachments=attachments_dicts,
                    overrides={
                        "workdir": override_workdir,
                        "model": (body.model or "").strip(),
                        "effort": (body.effort or "").strip(),
                        "mode": (body.mode or "").strip(),
                        "sandbox": body.sandbox,
                        "add_dirs": override_add_dirs,
                    },
                )
                return {
                    "queued": True,
                    "session_id": real_session_id,
                    "queued_message": queued,
                }
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="A task is already running for this session",
            )

        sc = turn["session_config"]
        effective_workdir = override_workdir or sc["workdir"] or str(settings.agy_workdir)
        try:
            resolved_project_id = await asyncio.to_thread(
                store.resolve_project_id,
                workdir=effective_workdir,
                conv_id=turn["agy_conversation_id"],
            )
        except Exception:
            resolved_project_id = ""
        overrides = RunOverrides(
            workdir=override_workdir or sc["workdir"],
            model=(body.model or "").strip() or sc["model"],
            effort=(body.effort or "").strip() or sc["effort"],
            mode=(body.mode or "").strip() or sc["mode"],
            sandbox=body.sandbox if body.sandbox is not None else sc["sandbox"],
            add_dirs=override_add_dirs if override_add_dirs is not None else sc["add_dirs"],
            project_id=resolved_project_id,
        )
        prompt_for_agy = format_prompt_with_attachments(prompt, attachments_dicts)
        run_manager.start_run(
            session_id=real_session_id,
            run_id=turn["run"]["id"],
            prompt=prompt_for_agy,
            agy_conversation_id=turn["agy_conversation_id"],
            overrides=overrides,
        )

    return {
        "queued": False,
        "session_id": real_session_id,
        "user_message": turn["user_message"],
        "assistant_message": turn["assistant_message"],
        "run": turn["run"],
    }


@router.delete("/api/sessions/{session_id}/queue/{queue_id}", dependencies=[Depends(require_auth)])
async def delete_queued_message(
    session_id: str,
    queue_id: str,
    db: Database = Depends(get_db),
) -> dict[str, Any]:
    deleted = await db.delete_queued_message(session_id, queue_id)
    if not deleted:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Queued message not found")
    return {"deleted": True, "id": queue_id}


@router.post(
    "/api/sessions/{session_id}/queue/{queue_id}/send-now",
    status_code=status.HTTP_202_ACCEPTED,
    dependencies=[Depends(require_auth)],
)
async def send_queued_message_now(
    session_id: str,
    queue_id: str,
    db: Database = Depends(get_db),
    run_manager: RunManager = Depends(get_run_manager),
    store: AgyLocalStore = Depends(get_agy_store),
    settings: Settings = Depends(get_settings),
) -> dict[str, Any]:
    async with run_manager.session_lock(session_id):
        try:
            session = await db.get_session(session_id)
        except SessionNotFoundError:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Session not found")

        queued_item = await db.get_queued_message(session_id, queue_id)
        if queued_item is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Queued message not found")

        ext_conv_id = session.get("agy_conversation_id")
        if ext_conv_id:
            ext_meta = await asyncio.to_thread(store.get_conversation_meta, ext_conv_id)
            active_mobile = await db.get_active_run(session_id)
            if ext_meta and ext_meta["is_external_running"] and active_mobile is None:
                raise HTTPException(
                    status_code=status.HTTP_409_CONFLICT,
                    detail="电脑端正在运行该会话，请等待当前轮完成后再接管续聊",
                )

        # Gracefully stop any active mobile run on this session before dispatching the selected queued item
        await run_manager.cancel_session_active_run(session_id)

        turn = await db.pop_and_create_queued_turn(session_id, queue_id=queue_id)
        if turn is None:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Queued message could not be dispatched")

        sc = turn["session_config"]
        qov = turn.get("queued_overrides") or {}
        effective_workdir = qov.get("workdir") or sc["workdir"] or str(settings.agy_workdir)
        resolved_project_id = await asyncio.to_thread(
            store.resolve_project_id,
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
        prompt_for_agy = format_prompt_with_attachments(turn["prompt"], turn.get("attachments"))
        run_manager.start_run(
            session_id=session_id,
            run_id=turn["run"]["id"],
            prompt=prompt_for_agy,
            agy_conversation_id=turn["agy_conversation_id"],
            overrides=overrides,
        )

    return {
        "queued": False,
        "session_id": session_id,
        "user_message": turn["user_message"],
        "assistant_message": turn["assistant_message"],
        "run": turn["run"],
    }


# --- SSE Streams (Mobile Run + External Desktop Watch) ---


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


@router.get("/api/external/{conv_id}/watch", dependencies=[Depends(require_auth)])
async def watch_external(
    conv_id: str,
    run_manager: RunManager = Depends(get_run_manager),
    store: AgyLocalStore = Depends(get_agy_store),
) -> StreamingResponse:
    async def gen() -> AsyncIterator[str]:
        seq = 0
        async for item in run_manager.watch_external_conversation(conv_id, store):
            if item.get("heartbeat"):
                yield ": keep-alive\n\n"
                continue
            seq += 1
            ev_type = item["event_type"]
            data = json.dumps(item["payload"], ensure_ascii=False)
            yield f"id: {seq}\nevent: {ev_type}\ndata: {data}\n\n"

    return StreamingResponse(
        gen(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        },
    )


# --- Auxiliary Pane: Artifacts & Subagents ---


@router.get("/api/conversations/{conv_id}/artifacts", dependencies=[Depends(require_auth)])
async def list_artifacts(
    conv_id: str,
    store: AgyLocalStore = Depends(get_agy_store),
) -> dict[str, Any]:
    items = await asyncio.to_thread(store.list_artifacts, conv_id)
    return {"conversation_id": conv_id, "artifacts": items}


@router.get("/api/conversations/{conv_id}/artifacts/content", dependencies=[Depends(require_auth)])
async def get_artifact_content(
    conv_id: str,
    path: str = Query(..., min_length=1),
    store: AgyLocalStore = Depends(get_agy_store),
):
    try:
        file_path = await asyncio.to_thread(store.resolve_artifact_file, conv_id, path)
    except FileNotFoundError:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Artifact not found")

    mime = mimetypes.guess_type(file_path.name)[0] or "application/octet-stream"
    if mime.startswith("image/"):
        return FileResponse(path=str(file_path), media_type=mime)

    text = file_path.read_text(encoding="utf-8", errors="replace")
    if len(text) > 200_000:
        text = text[:200_000] + "\n... (truncated)"
    return {
        "name": file_path.name,
        "rel_path": path,
        "mime_type": mime,
        "content": text,
    }


@router.get("/api/conversations/{conv_id}/subagents", dependencies=[Depends(require_auth)])
async def list_subagents(
    conv_id: str,
    store: AgyLocalStore = Depends(get_agy_store),
) -> dict[str, Any]:
    items = await asyncio.to_thread(store.list_subagents, conv_id)
    return {"conversation_id": conv_id, "subagents": items}
