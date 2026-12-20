#!/usr/bin/env python3
"""Phase 0 guard: prevent FFmpegKit usage from spreading during native migration.

The single legacy adapter and its pinned build/provenance plumbing are temporarily
allowlisted. This guard is intentionally narrow: it does not claim FFmpegKit has
been retired. Remove the allowlist only after Phase 3 parity and packaging gates pass.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE_ROOTS = (ROOT / "app" / "src" / "main", ROOT / "app" / "src" / "qa")
ALLOWED_LEGACY_ADAPTER = Path("app/src/main/java/com/directorx/editor/engine/FFmpegEngine.kt")
PATTERNS = (
    re.compile(r"com\\.arthenica\\.ffmpegkit"),
    re.compile(r"\\bFFmpegKit(?:Config)?\\b"),
    re.compile(r"\\bReturnCode\\b"),
)


def scan(root: Path = ROOT) -> list[str]:
    violations: list[str] = []
    for source_root in SOURCE_ROOTS:
        if not source_root.exists():
            continue
        for path in source_root.rglob("*"):
            if not path.is_file() or path.suffix not in {".kt", ".java"}:
                continue
            relative = path.relative_to(root)
            if relative == ALLOWED_LEGACY_ADAPTER:
                continue
            try:
                content = path.read_text(encoding="utf-8")
            except (OSError, UnicodeError) as error:
                violations.append(f"{relative}: cannot read source ({error})")
                continue
            for number, line in enumerate(content.splitlines(), start=1):
                if any(pattern.search(line) for pattern in PATTERNS):
                    violations.append(f"{relative}:{number}: new FFmpegKit reference")
    return violations


def main() -> int:
    violations = scan()
    if violations:
        print("FFmpegKit usage escaped the single approved migration adapter:")
        print("\\n".join(violations))
        return 1
    print(f"FFmpegKit migration guard passed; legacy adapter remains allowlisted: {ALLOWED_LEGACY_ADAPTER}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
