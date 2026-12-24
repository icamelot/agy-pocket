from __future__ import annotations

import json
from dataclasses import dataclass
from typing import Any

from app.config import Settings


@dataclass(frozen=True)
class ParsedAgyEvent:
    kind: str  # "init" | "delta" | "status" | "result" | "error"
    conversation_id: str | None = None
    text: str | None = None
    status_label: str | None = None
    step_type: str | None = None
    step_state: str | None = None
    result_status: str | None = None
    final_response: str | None = None
    error_message: str | None = None
    usage: dict[str, Any] | None = None


def build_agy_command(
    settings: Settings,
    prompt: str,
    agy_conversation_id: str | None = None,
) -> list[str]:
    cmd: list[str] = [
        settings.agy_bin,
        "-p",
        prompt,
        "--output-format",
        "stream-json",
    ]
    if agy_conversation_id:
        cmd.extend(["--resume", agy_conversation_id])
    if settings.agy_mode:
        cmd.extend(["--mode", settings.agy_mode])
    if settings.agy_model:
        cmd.extend(["--model", settings.agy_model])
    if settings.agy_sandbox:
        cmd.append("--sandbox")
    if settings.agy_skip_permissions:
        cmd.append("--dangerously-skip-permissions")
    if settings.agy_disable_slash_commands:
        cmd.append("--disable-slash-commands")
    if settings.agy_print_timeout:
        cmd.extend(["--print-timeout", settings.agy_print_timeout])
    return cmd


def _format_step_label(step_type: str, state: str | None) -> str:
    pretty = step_type.replace("_", " ").strip()
    if state:
        return f"{pretty} ({state.lower()})"
    return pretty


def parse_stream_json_line(raw_line: str) -> ParsedAgyEvent | None:
    """Parse one NDJSON stdout line from `agy -p --output-format stream-json`."""
    line = raw_line.strip()
    if not line or not line.startswith("{"):
        return None
    try:
        obj = json.loads(line)
    except json.JSONDecodeError:
        return None

    if not isinstance(obj, dict):
        return None

    event_name = obj.get("event")

    if event_name == "init":
        conv_id = obj.get("conversation_id")
        return ParsedAgyEvent(
            kind="init",
            conversation_id=str(conv_id) if conv_id else None,
        )

    if event_name == "step_update":
        su = obj.get("step_update")
        if not isinstance(su, dict):
            return None
        conv_id = su.get("conversation_id") or obj.get("conversation_id")
        step_type = str(su.get("step_type") or "")
        step_state = str(su.get("state") or "")
        text_delta = su.get("text_delta")

        if isinstance(text_delta, str) and text_delta != "":
            return ParsedAgyEvent(
                kind="delta",
                conversation_id=str(conv_id) if conv_id else None,
                text=text_delta,
                step_type=step_type or None,
                step_state=step_state or None,
            )

        if step_type and step_type not in {"user_input", "system_message", "agent_response"}:
            return ParsedAgyEvent(
                kind="status",
                conversation_id=str(conv_id) if conv_id else None,
                status_label=_format_step_label(step_type, step_state),
                step_type=step_type,
                step_state=step_state or None,
            )

        return None

    if event_name == "result":
        res = obj.get("result")
        if not isinstance(res, dict):
            return None
        conv_id = res.get("conversation_id") or obj.get("conversation_id")
        status = str(res.get("status") or "SUCCESS")
        response_text = res.get("response")
        err_msg = res.get("error") or res.get("error_message")
        usage = res.get("usage") if isinstance(res.get("usage"), dict) else None
        return ParsedAgyEvent(
            kind="result",
            conversation_id=str(conv_id) if conv_id else None,
            result_status=status,
            final_response=response_text if isinstance(response_text, str) else None,
            error_message=str(err_msg) if err_msg else None,
            usage=usage,
        )

    if event_name == "error":
        err = obj.get("error") or obj.get("message") or "Unknown agy error"
        if isinstance(err, dict):
            err = err.get("message") or json.dumps(err, ensure_ascii=False)
        return ParsedAgyEvent(kind="error", error_message=str(err))

    return None
