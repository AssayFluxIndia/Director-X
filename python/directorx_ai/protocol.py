"""Versioned, bounded IPC contracts for Director X AI orchestration.

This module deliberately contains no model runtime, filesystem access, or media
execution. AI output is an untrusted proposal and must be validated by the
native control plane before a timeline mutation is admitted.
"""
from __future__ import annotations

import json
import struct
from typing import Any

PROTOCOL_VERSION = 1
MAX_FRAME_BYTES = 1_048_576
MAX_CLIPS = 4_096
MAX_OPERATIONS = 10_000
MAX_ID_LENGTH = 128
MAX_TEXT_LENGTH = 4_096
MAX_DURATION_MS = 24 * 60 * 60 * 1_000
_ALLOWED_OPERATIONS = {"trim", "move", "split", "set_speed", "set_volume"}


class ProtocolError(ValueError):
    """Raised when an IPC frame or AI proposal violates the protocol."""


def _object(value: Any, name: str) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise ProtocolError(f"{name} must be an object")
    return value


def _identifier(value: Any, name: str) -> str:
    if not isinstance(value, str) or not value or len(value) > MAX_ID_LENGTH:
        raise ProtocolError(f"{name} must be a non-empty bounded identifier")
    if any(ord(ch) < 0x20 for ch in value):
        raise ProtocolError(f"{name} contains control characters")
    return value


def _integer(value: Any, name: str, minimum: int = 0) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or value < minimum:
        raise ProtocolError(f"{name} must be an integer >= {minimum}")
    return value


def encode_frame(message: dict[str, Any]) -> bytes:
    """Encode one UTF-8 JSON message with a 4-byte network-order length prefix."""
    _object(message, "message")
    try:
        payload = json.dumps(
            message, ensure_ascii=False, separators=(",", ":"), allow_nan=False
        ).encode("utf-8")
    except (TypeError, ValueError, UnicodeError) as exc:
        raise ProtocolError("message is not valid JSON data") from exc
    if not payload or len(payload) > MAX_FRAME_BYTES:
        raise ProtocolError("frame exceeds the configured size limit")
    return struct.pack("!I", len(payload)) + payload


def decode_frame(frame: bytes) -> dict[str, Any]:
    """Decode exactly one length-prefixed frame; trailing bytes are rejected."""
    if not isinstance(frame, bytes) or len(frame) < 4:
        raise ProtocolError("frame is truncated")
    (size,) = struct.unpack("!I", frame[:4])
    if size == 0 or size > MAX_FRAME_BYTES or len(frame) != size + 4:
        raise ProtocolError("frame length is invalid")
    try:
        message = json.loads(frame[4:].decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise ProtocolError("frame payload is not valid UTF-8 JSON") from exc
    return _object(message, "frame payload")


def validate_request(message: dict[str, Any]) -> dict[str, Any]:
    """Validate a bounded request without accepting paths or executable strings."""
    request = _object(message, "request")
    allowed_request_keys = {
        "protocol_version", "request_id", "project_fingerprint",
        "timeline_duration_ms", "intent", "clips",
    }
    if set(request) - allowed_request_keys:
        raise ProtocolError("request contains unknown fields")
    if type(request.get("protocol_version")) is not int or request["protocol_version"] != PROTOCOL_VERSION:
        raise ProtocolError("unsupported protocol version")
    _identifier(request.get("request_id"), "request_id")
    _identifier(request.get("project_fingerprint"), "project_fingerprint")
    duration = _integer(request.get("timeline_duration_ms"), "timeline_duration_ms", 1)
    if duration > MAX_DURATION_MS:
        raise ProtocolError("timeline duration exceeds the supported limit")
    clips = request.get("clips")
    if not isinstance(clips, list) or len(clips) > MAX_CLIPS:
        raise ProtocolError("clips must be a bounded array")
    seen: set[str] = set()
    for index, item in enumerate(clips):
        clip = _object(item, f"clips[{index}]")
        if set(clip) != {"clip_id", "media_asset_id", "timeline_start_ms", "timeline_end_ms"}:
            raise ProtocolError("clip contains missing or unknown fields")
        clip_id = _identifier(clip.get("clip_id"), f"clips[{index}].clip_id")
        if clip_id in seen:
            raise ProtocolError("clip identifiers must be unique")
        seen.add(clip_id)
        start = _integer(clip.get("timeline_start_ms"), "timeline_start_ms")
        end = _integer(clip.get("timeline_end_ms"), "timeline_end_ms", 1)
        if end <= start or end > duration:
            raise ProtocolError("clip timeline range is invalid")
        _identifier(clip.get("media_asset_id"), "media_asset_id")
    prompt = request.get("intent", "")
    if not isinstance(prompt, str) or len(prompt) > MAX_TEXT_LENGTH:
        raise ProtocolError("intent must be bounded text")
    if any(ord(ch) == 0 for ch in prompt):
        raise ProtocolError("intent contains a NUL character")
    return request


def validate_edit_proposal(
    proposal: dict[str, Any], *, known_clip_ids: set[str], timeline_duration_ms: int
) -> dict[str, Any]:
    """Validate model output as a constrained edit proposal, never as commands."""
    result = _object(proposal, "proposal")
    if set(result) != {"protocol_version", "request_id", "operations"}:
        raise ProtocolError("proposal contains missing or unknown fields")
    if type(result.get("protocol_version")) is not int or result["protocol_version"] != PROTOCOL_VERSION:
        raise ProtocolError("unsupported proposal protocol version")
    _identifier(result.get("request_id"), "request_id")
    operations = result.get("operations")
    if not isinstance(operations, list) or len(operations) > MAX_OPERATIONS:
        raise ProtocolError("operations must be a bounded array")
    for index, raw in enumerate(operations):
        operation = _object(raw, f"operations[{index}]")
        kind = operation.get("kind")
        if kind not in _ALLOWED_OPERATIONS:
            raise ProtocolError("operation kind is not allowed")
        operation_fields = {
            "trim": {"kind", "clip_id", "start_ms", "end_ms"},
            "split": {"kind", "clip_id", "start_ms", "end_ms"},
            "move": {"kind", "clip_id", "timeline_start_ms", "duration_ms"},
            "set_speed": {"kind", "clip_id", "speed"},
            "set_volume": {"kind", "clip_id", "volume"},
        }[kind]
        if set(operation) != operation_fields:
            raise ProtocolError("operation contains missing or unknown fields")
        clip_id = _identifier(operation.get("clip_id"), "clip_id")
        if clip_id not in known_clip_ids:
            raise ProtocolError("proposal references an unknown clip")
        if kind in {"trim", "split"}:
            start = _integer(operation.get("start_ms"), "start_ms")
            end = _integer(operation.get("end_ms"), "end_ms", 1)
            if end <= start or end > MAX_DURATION_MS:
                raise ProtocolError("source range is invalid")
        if kind == "move":
            target = _integer(operation.get("timeline_start_ms"), "timeline_start_ms")
            duration = _integer(operation.get("duration_ms"), "duration_ms", 1)
            if target + duration > timeline_duration_ms:
                raise ProtocolError("move exceeds the timeline")
        if kind == "set_speed":
            speed = operation.get("speed")
            if isinstance(speed, bool) or not isinstance(speed, (int, float)):
                raise ProtocolError("speed must be numeric")
            if not 0.25 <= speed <= 4.0:
                raise ProtocolError("speed is outside the supported range")
        if kind == "set_volume":
            volume = operation.get("volume")
            if isinstance(volume, bool) or not isinstance(volume, (int, float)):
                raise ProtocolError("volume must be numeric")
            if not 0.0 <= volume <= 4.0:
                raise ProtocolError("volume is outside the supported range")
    return result
