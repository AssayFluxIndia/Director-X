#!/usr/bin/env python3
"""Reject every production-source reference to the removed FFmpegKit API."""
from __future__ import annotations
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE_ROOTS = (Path("app/src/main"), Path("app/src/qa"), Path("app/src/release"))
PATTERNS = (
    re.compile(r"com\.arthenica\.ffmpegkit"),
    re.compile(r"\bFFmpegKit(?:Config)?\b"),
    re.compile(r"\bReturnCode\b"),
)

def scan(root: Path = ROOT) -> list[str]:
    root = root.resolve()
    failures: list[str] = []
    for source in SOURCE_ROOTS:
        base = root / source
        if not base.exists():
            continue
        for path in sorted(base.rglob("*")):
            if not path.is_file() or path.suffix not in {".kt", ".java"}:
                continue
            try:
                lines = path.read_text(encoding="utf-8").splitlines()
            except (OSError, UnicodeError) as error:
                failures.append(f"{path.relative_to(root)}: cannot read source ({error})")
                continue
            for number, line in enumerate(lines, 1):
                if any(pattern.search(line) for pattern in PATTERNS):
                    failures.append(f"{path.relative_to(root)}:{number}: removed FFmpegKit API reference")
    return failures

def main() -> int:
    failures = scan()
    if failures:
        print("Removed FFmpegKit API references remain:\n" + "\n".join(failures))
        return 1
    print("FFmpegKit production-source guard passed: zero legacy API references.")
    return 0

if __name__ == "__main__":
    sys.exit(main())
