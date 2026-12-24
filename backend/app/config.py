from __future__ import annotations

import os
import shutil
from dataclasses import dataclass
from pathlib import Path

from dotenv import load_dotenv


def _parse_bool(value: str | None, default: bool = False) -> bool:
    if value is None or value.strip() == "":
        return default
    return value.strip().lower() in {"1", "true", "yes", "on"}


def _default_allowed_roots(agy_workdir: Path) -> tuple[Path, ...]:
    raw = os.getenv("ALLOWED_ROOTS", "").strip()
    candidates: list[Path] = []
    if raw:
        for item in raw.split(":"):
            cleaned = item.strip()
            if cleaned:
                candidates.append(Path(cleaned).expanduser().resolve())
    else:
        home = Path.home().resolve()
        candidates.append(home)
        if agy_workdir not in candidates:
            candidates.append(agy_workdir)
        user_data = Path("/data") / home.name
        if user_data.exists() and user_data.is_dir():
            candidates.append(user_data.resolve())
        elif Path("/data").exists() and os.access("/data", os.R_OK):
            candidates.append(Path("/data").resolve())

    deduped: list[Path] = []
    for p in candidates:
        if p not in deduped:
            deduped.append(p)
    return tuple(deduped)


@dataclass(frozen=True)
class Settings:
    host: str
    port: int
    auth_token: str
    db_path: Path
    agy_bin: str
    agy_workdir: Path
    agy_mode: str
    agy_model: str
    agy_sandbox: bool
    agy_skip_permissions: bool
    agy_disable_slash_commands: bool
    agy_print_timeout: str
    agy_headless_file_auth: bool
    sse_heartbeat_seconds: float
    agy_data_dir: Path = Path.home() / ".gemini" / "antigravity-cli"
    allowed_roots: tuple[Path, ...] = ()
    upload_dir: Path = Path("./data/uploads")

    def resolved_allowed_roots(self) -> tuple[Path, ...]:
        if self.allowed_roots:
            return self.allowed_roots
        return (self.agy_workdir.resolve(),)

    def subprocess_env(self) -> dict[str, str]:
        env = os.environ.copy()
        if self.agy_headless_file_auth and not env.get("SSH_CONNECTION"):
            env["SSH_CONNECTION"] = "127.0.0.1 0 127.0.0.1 22"
        return env

    @classmethod
    def from_env(cls, env_file: str | Path | None = None) -> "Settings":
        if env_file is not None:
            load_dotenv(env_file, override=False)
        else:
            default_env = Path(__file__).resolve().parent.parent / ".env"
            if default_env.exists():
                load_dotenv(default_env, override=False)

        auth_token = os.getenv("AUTH_TOKEN", "").strip()
        if not auth_token:
            raise RuntimeError(
                "AUTH_TOKEN is required. Set AUTH_TOKEN in environment or backend/.env "
                "(e.g. AUTH_TOKEN=$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))'))."
            )

        raw_agy_bin = os.getenv("AGY_BIN", "agy").strip() or "agy"
        resolved_agy_bin = shutil.which(raw_agy_bin) or raw_agy_bin

        raw_workdir = os.getenv("AGY_WORKDIR", ".").strip() or "."
        agy_workdir = Path(raw_workdir).expanduser().resolve()

        raw_db_path = os.getenv("DB_PATH", "./data/agy_mobile.db").strip() or "./data/agy_mobile.db"
        db_path = Path(raw_db_path).expanduser().resolve()

        raw_data_dir = os.getenv("AGY_DATA_DIR", "~/.gemini/antigravity-cli").strip() or "~/.gemini/antigravity-cli"
        agy_data_dir = Path(raw_data_dir).expanduser().resolve()

        raw_upload_dir = os.getenv("UPLOAD_DIR", "").strip()
        upload_dir = (
            Path(raw_upload_dir).expanduser().resolve()
            if raw_upload_dir
            else (db_path.parent / "uploads").resolve()
        )

        return cls(
            host=os.getenv("HOST", "127.0.0.1").strip() or "127.0.0.1",
            port=int(os.getenv("PORT", "8787")),
            auth_token=auth_token,
            db_path=db_path,
            agy_bin=resolved_agy_bin,
            agy_workdir=agy_workdir,
            agy_mode=os.getenv("AGY_MODE", "auto").strip(),
            agy_model=os.getenv("AGY_MODEL", "").strip(),
            agy_sandbox=_parse_bool(os.getenv("AGY_SANDBOX"), default=False),
            agy_skip_permissions=_parse_bool(os.getenv("AGY_SKIP_PERMISSIONS"), default=False),
            agy_disable_slash_commands=_parse_bool(os.getenv("AGY_DISABLE_SLASH_COMMANDS"), default=False),
            agy_print_timeout=os.getenv("AGY_PRINT_TIMEOUT", "0s").strip(),
            agy_headless_file_auth=_parse_bool(os.getenv("AGY_HEADLESS_FILE_AUTH"), default=True),
            sse_heartbeat_seconds=float(os.getenv("SSE_HEARTBEAT_SECONDS", "15")),
            agy_data_dir=agy_data_dir,
            allowed_roots=_default_allowed_roots(agy_workdir),
            upload_dir=upload_dir,
        )
