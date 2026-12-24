#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

if [[ -f ".env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source ".env"
  set +a
fi

HOST="${HOST:-127.0.0.1}"
PORT="${PORT:-8787}"

if [[ -z "${AUTH_TOKEN:-}" || "${AUTH_TOKEN}" == "replace-with-a-strong-random-token" ]]; then
  echo "ERROR: Please configure a strong AUTH_TOKEN in backend/.env (copy from .env.example)." >&2
  exit 1
fi

if command -v uv >/dev/null 2>&1; then
  exec uv run uvicorn app.main:get_app --factory --host "$HOST" --port "$PORT"
else
  if [[ ! -d ".venv" ]]; then
    python3 -m venv .venv
    .venv/bin/pip install -e .
  fi
  exec .venv/bin/uvicorn app.main:get_app --factory --host "$HOST" --port "$PORT"
fi
