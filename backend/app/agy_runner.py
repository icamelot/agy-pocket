from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from app.config import Settings


@dataclass(frozen=True)
class RunOverrides:
    workdir: str = ""
    model: str = ""
    effort: str = ""
    mode: str = ""
    sandbox: bool | None = None
    add_dirs: list[str] = field(default_factory=list)
    project_id: str = ""


@dataclass(frozen=True)
class ParsedAgyEvent:
    kind: str  # "init" | "delta" | "thinking" | "tool" | "status" | "result" | "error"
    conversation_id: str | None = None
    text: str | None = None
    thinking: str | None = None
    tool_name: str | None = None
    tool_summary: str | None = None
    tool_output: str | None = None
    status_label: str | None = None
    step_index: int | None = None
    step_type: str | None = None
    step_state: str | None = None
    result_status: str | None = None
    final_response: str | None = None
    error_message: str | None = None
    usage: dict[str, Any] | None = None
    duration_seconds: float | None = None


def build_agy_command(
    settings: Settings,
    prompt: str,
    agy_conversation_id: str | None = None,
    overrides: RunOverrides | None = None,
) -> list[str]:
    ov = overrides or RunOverrides()
    cmd: list[str] = [
        settings.agy_bin,
        "-p",
        prompt,
        "--output-format",
        "stream-json",
    ]
    if agy_conversation_id:
        cmd.extend(["--resume", agy_conversation_id])
    elif ov.project_id:
        cmd.extend(["--project", ov.project_id])

    effective_mode = ov.mode or settings.agy_mode
    if effective_mode:
        cmd.extend(["--mode", effective_mode])

    effective_model = ov.model or settings.agy_model
    if effective_model:
        cmd.extend(["--model", effective_model])

    if ov.effort:
        cmd.extend(["--effort", ov.effort])

    effective_sandbox = settings.agy_sandbox if ov.sandbox is None else ov.sandbox
    if effective_sandbox:
        cmd.append("--sandbox")

    for extra_dir in ov.add_dirs:
        if extra_dir:
            cmd.extend(["--add-dir", str(Path(extra_dir).expanduser())])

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


def _extract_tool_summary_and_output(su: dict[str, Any]) -> tuple[str, str]:
    summary = str(su.get("summary") or su.get("command") or su.get("path") or "").strip()
    output = ""
    tool_info = su.get("tool_info")
    if isinstance(tool_info, dict):
        params = tool_info.get("parameters") or tool_info.get("args")
        if not summary and isinstance(params, dict):
            for key in ("CommandLine", "Path", "TargetFile", "Query", "query", "toolSummary", "Description", "Url", "Prompt"):
                val = params.get(key)
                if val is not None:
                    s = str(val).strip().strip('"')
                    if s:
                        summary = s
                        break
            if not summary and params:
                first_k = next(iter(params.keys()))
                summary = f"{first_k}={str(params[first_k]).strip()}"
        raw_out = None
        for out_key in ("output", "result", "response"):
            if out_key in tool_info and tool_info[out_key] is not None:
                raw_out = tool_info[out_key]
                break
        if raw_out is not None:
            if isinstance(raw_out, (dict, list)):
                output = json.dumps(raw_out, ensure_ascii=False)
            elif isinstance(raw_out, bool):
                output = "true" if raw_out else "false"
            else:
                output = str(raw_out)
            output = output.strip()[:1200]
    return summary[:160], output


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
        raw_step_idx = su.get("step_index")
        step_index = int(raw_step_idx) if isinstance(raw_step_idx, int) and not isinstance(raw_step_idx, bool) else None
        step_type = str(su.get("step_type") or "")
        step_state = str(su.get("state") or "")
        text_delta = su.get("text_delta")
        thinking_delta = su.get("thinking_delta") or su.get("thinking")
        duration_raw = su.get("duration_seconds")
        duration_s = float(duration_raw) if isinstance(duration_raw, (int, float)) else None
        usage_raw = su.get("usage")
        usage_dict = usage_raw if isinstance(usage_raw, dict) else None

        if isinstance(text_delta, str) and text_delta != "":
            return ParsedAgyEvent(
                kind="delta",
                conversation_id=str(conv_id) if conv_id else None,
                text=text_delta,
                step_type=step_type or None,
                step_state=step_state or None,
                usage=usage_dict,
                duration_seconds=duration_s,
            )

        if isinstance(thinking_delta, str) and thinking_delta.strip():
            return ParsedAgyEvent(
                kind="thinking",
                conversation_id=str(conv_id) if conv_id else None,
                thinking=thinking_delta,
                step_type=step_type or None,
                step_state=step_state or None,
            )

        if step_type == "agent_response" and step_state.upper() == "DONE" and usage_dict:
            think_toks = usage_dict.get("thinking_tokens")
            if isinstance(think_toks, (int, float)) and think_toks > 0:
                dur_part = f" · {duration_s:.1f}s" if duration_s is not None else ""
                return ParsedAgyEvent(
                    kind="status",
                    conversation_id=str(conv_id) if conv_id else None,
                    status_label=f"思考完成 ({int(think_toks)} tokens{dur_part})",
                    step_type=step_type,
                    step_state=step_state,
                    usage=usage_dict,
                    duration_seconds=duration_s,
                )

        if step_type and step_type not in {"user_input", "system_message", "agent_response"}:
            tool_info = su.get("tool_info")
            tool_name = str(
                su.get("tool_name")
                or (tool_info.get("name") if isinstance(tool_info, dict) else None)
                or step_type
            )
            summary, output = _extract_tool_summary_and_output(su)
            if step_state.upper() in {"ACTIVE", "DONE", ""}:
                label = (
                    f"{tool_name} ({duration_s:.1f}s)"
                    if step_state.upper() == "DONE" and duration_s is not None
                    else _format_step_label(tool_name, step_state)
                )
                return ParsedAgyEvent(
                    kind="tool",
                    conversation_id=str(conv_id) if conv_id else None,
                    tool_name=tool_name,
                    tool_summary=summary or _format_step_label(step_type, step_state),
                    tool_output=output if output != "" else None,
                    status_label=label,
                    step_index=step_index,
                    step_type=step_type,
                    step_state=step_state or None,
                    duration_seconds=duration_s,
                )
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
