from __future__ import annotations

import asyncio
import os
from collections.abc import Sequence
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

IGNORED_DIRS = {
    ".git",
    "node_modules",
    ".venv",
    "venv",
    "__pycache__",
    ".gradle",
    "build",
    "dist",
    ".idea",
    ".pytest_cache",
}


class PathAccessError(PermissionError):
    pass


def _is_within_roots(target: Path, roots: Sequence[Path]) -> bool:
    for root in roots:
        resolved_root = root.expanduser().resolve()
        if target == resolved_root or resolved_root in target.parents:
            return True
    return False


def resolve_safe_path(
    raw_path: str | None,
    allowed_roots: Sequence[Path],
    *,
    default_root: Path | None = None,
) -> Path:
    if not allowed_roots:
        raise PathAccessError("No allowed filesystem roots configured")

    if raw_path is None or not raw_path.strip():
        base = (default_root or allowed_roots[0]).expanduser().resolve()
        if not _is_within_roots(base, allowed_roots):
            base = allowed_roots[0].expanduser().resolve()
        return base

    candidate = Path(raw_path.strip()).expanduser().resolve()
    if not _is_within_roots(candidate, allowed_roots):
        raise PathAccessError(f"Path is outside allowed roots: {candidate}")
    return candidate


def list_directory(
    raw_path: str | None,
    allowed_roots: Sequence[Path],
    *,
    default_root: Path | None = None,
    show_hidden: bool = False,
) -> dict[str, Any]:
    target = resolve_safe_path(raw_path, allowed_roots, default_root=default_root)
    if not target.exists() or not target.is_dir():
        raise FileNotFoundError(f"Directory not found: {target}")

    parent: str | None = None
    if target.parent != target and _is_within_roots(target.parent, allowed_roots):
        parent = str(target.parent)

    entries: list[dict[str, Any]] = []
    try:
        with os.scandir(target) as it:
            for entry in it:
                name = entry.name
                if not show_hidden and name.startswith("."):
                    continue
                try:
                    stat = entry.stat(follow_symlinks=False)
                    is_dir = entry.is_dir(follow_symlinks=True)
                    resolved_entry = Path(entry.path).resolve()
                    if not _is_within_roots(resolved_entry, allowed_roots):
                        continue
                    mtime = datetime.fromtimestamp(stat.st_mtime, tz=timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")
                    entries.append(
                        {
                            "name": name,
                            "path": str(target / name),
                            "is_dir": is_dir,
                            "size": 0 if is_dir else int(stat.st_size),
                            "modified_at": mtime,
                        }
                    )
                except OSError:
                    continue
    except PermissionError as exc:
        raise PathAccessError(f"Cannot read directory: {target}") from exc

    entries.sort(key=lambda e: (not e["is_dir"], e["name"].lower()))

    return {
        "path": str(target),
        "parent": parent,
        "roots": [str(r.expanduser().resolve()) for r in allowed_roots],
        "entries": entries,
    }


def create_directory(
    parent_path: str,
    folder_name: str,
    allowed_roots: Sequence[Path],
) -> dict[str, Any]:
    parent = resolve_safe_path(parent_path, allowed_roots)
    if not parent.exists() or not parent.is_dir():
        raise FileNotFoundError(f"Parent directory not found: {parent}")

    clean_name = folder_name.strip()
    if (
        not clean_name
        or clean_name in {".", ".."}
        or "/" in clean_name
        or "\\" in clean_name
        or "\x00" in clean_name
        or len(clean_name) > 120
    ):
        raise ValueError("Invalid folder name")

    new_dir = (parent / clean_name).resolve()
    if new_dir.parent != parent or not _is_within_roots(new_dir, allowed_roots):
        raise PathAccessError("Target directory escapes allowed parent")

    new_dir.mkdir(parents=False, exist_ok=False)
    return {
        "name": new_dir.name,
        "path": str(new_dir),
        "is_dir": True,
    }


def search_files(
    workdir: str,
    query: str,
    allowed_roots: Sequence[Path],
    *,
    limit: int = 30,
    max_visited: int = 2500,
) -> list[dict[str, Any]]:
    root = resolve_safe_path(workdir, allowed_roots)
    if not root.exists() or not root.is_dir():
        return []

    q = query.strip().lower()
    results: list[dict[str, Any]] = []
    visited = 0

    for current, dirs, files in os.walk(root):
        dirs[:] = [d for d in sorted(dirs) if d not in IGNORED_DIRS and not d.startswith(".")]
        rel_dir = os.path.relpath(current, root)

        for d in dirs:
            visited += 1
            rel = d if rel_dir == "." else os.path.join(rel_dir, d)
            if not q or q in rel.lower():
                results.append(
                    {
                        "name": d,
                        "rel_path": rel + "/",
                        "path": str(Path(current) / d),
                        "is_dir": True,
                    }
                )
                if len(results) >= limit:
                    return results
            if visited >= max_visited:
                return results

        for f in sorted(files):
            if f.startswith("."):
                continue
            visited += 1
            rel = f if rel_dir == "." else os.path.join(rel_dir, f)
            if not q or q in rel.lower():
                results.append(
                    {
                        "name": f,
                        "rel_path": rel,
                        "path": str(Path(current) / f),
                        "is_dir": False,
                    }
                )
                if len(results) >= limit:
                    return results
            if visited >= max_visited:
                return results

    return results


async def get_git_diff(
    workdir: str,
    allowed_roots: Sequence[Path],
    *,
    max_diff_chars: int = 65_536,
) -> dict[str, Any]:
    root = resolve_safe_path(workdir, allowed_roots)
    if not root.exists() or not root.is_dir():
        return {"is_git_repo": False, "workdir": str(root), "branch": "", "files": [], "diff": "", "truncated": False}

    async def run_git(*args: str, timeout: float = 6.0) -> tuple[int, str]:
        proc = await asyncio.create_subprocess_exec(
            "git",
            *args,
            cwd=str(root),
            stdin=asyncio.subprocess.DEVNULL,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        try:
            out, _ = await asyncio.wait_for(proc.communicate(), timeout=timeout)
        except asyncio.TimeoutError:
            proc.kill()
            await proc.wait()
            return 124, ""
        return proc.returncode or 0, out.decode("utf-8", errors="replace")

    rc, branch_out = await run_git("rev-parse", "--abbrev-ref", "HEAD", timeout=3.0)
    if rc != 0:
        return {"is_git_repo": False, "workdir": str(root), "branch": "", "files": [], "diff": "", "truncated": False}

    # Scope status and diff strictly to `.` in parallel so enclosing repos outside ALLOWED_ROOTS are never exposed.
    (_, status_out), (_, diff_out) = await asyncio.gather(
        run_git("status", "--porcelain=v1", "--untracked-files=normal", "--", ".", timeout=6.0),
        run_git("diff", "HEAD", "--", ".", timeout=6.0),
    )
    files: list[dict[str, str]] = []
    for line in status_out.splitlines():
        if len(line) >= 4:
            code = line[:2].strip() or "M"
            file_path = line[3:].strip()
            files.append({"status": code, "path": file_path})

    if not diff_out.strip():
        _, diff_out = await run_git("diff", "--", ".", timeout=5.0)

    truncated = len(diff_out) > max_diff_chars
    if truncated:
        diff_out = diff_out[:max_diff_chars] + "\n... (diff truncated)"

    return {
        "is_git_repo": True,
        "workdir": str(root),
        "branch": branch_out.strip(),
        "files": files,
        "diff": diff_out,
        "truncated": truncated,
    }
