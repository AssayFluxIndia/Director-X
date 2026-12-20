#!/usr/bin/env python3
"""Validate a Phase 5–8 release-evidence manifest without publishing artifacts."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
from pathlib import Path

PHASES = ("5", "6", "7", "8")
SHA256 = re.compile(r"^[0-9a-f]{64}$")


def validate_manifest(manifest: dict, root: Path) -> list[str]:
    errors: list[str] = []
    if manifest.get("schema_version") != 1:
        errors.append("schema_version must be 1")
    phases = manifest.get("phases")
    if not isinstance(phases, dict):
        return errors + ["phases must be an object"]
    for phase in PHASES:
        evidence = phases.get(phase)
        if not isinstance(evidence, dict) or evidence.get("accepted") is not True:
            errors.append(f"phase {phase} is not explicitly accepted")
            continue
        checks = evidence.get("checks")
        if not isinstance(checks, list) or not checks or any(item is not True for item in checks):
            errors.append(f"phase {phase} has missing or failed checks")
    artifacts = manifest.get("artifacts")
    if not isinstance(artifacts, list) or not artifacts:
        errors.append("artifacts must be a non-empty array")
        return errors
    seen: set[str] = set()
    for item in artifacts:
        if not isinstance(item, dict):
            errors.append("artifact entries must be objects")
            continue
        relative = item.get("path")
        expected = item.get("sha256")
        if not isinstance(relative, str) or not relative or relative in seen:
            errors.append("artifact paths must be unique non-empty relative paths")
            continue
        seen.add(relative)
        candidate = (root / relative).resolve()
        try:
            candidate.relative_to(root.resolve())
        except ValueError:
            errors.append(f"artifact path escapes evidence root: {relative}")
            continue
        if not candidate.is_file():
            errors.append(f"artifact is missing: {relative}")
            continue
        if not isinstance(expected, str) or not SHA256.fullmatch(expected):
            errors.append(f"artifact has invalid SHA-256: {relative}")
            continue
        actual = hashlib.sha256(candidate.read_bytes()).hexdigest()
        if actual != expected:
            errors.append(f"artifact checksum mismatch: {relative}")
    signing = manifest.get("signing")
    if not isinstance(signing, dict) or not SHA256.fullmatch(str(signing.get("certificate_sha256", ""))):
        errors.append("signing certificate_sha256 is missing or invalid")
    if manifest.get("sbom_verified") is not True:
        errors.append("SBOM verification is not explicitly accepted")
    if manifest.get("license_reviewed") is not True:
        errors.append("license review is not explicitly accepted")
    if manifest.get("source_provenance_verified") is not True:
        errors.append("source provenance is not explicitly accepted")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--root", type=Path, default=Path("."))
    args = parser.parse_args()
    try:
        manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        parser.error(f"cannot read evidence manifest: {exc}")
    if not isinstance(manifest, dict):
        parser.error("evidence manifest root must be an object")
    errors = validate_manifest(manifest, args.root)
    if errors:
        print("\n".join(f"FAIL: {error}" for error in errors))
        return 1
    print("Phase 5–8 release evidence manifest is valid.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
