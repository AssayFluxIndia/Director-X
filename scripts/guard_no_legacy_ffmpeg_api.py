#!/usr/bin/env python3
"""Reject removed FFmpeg wrapper APIs and libraries in production source."""
from pathlib import Path
import re
ROOT=Path(__file__).resolve().parents[1]
PATTERNS=(
    re.compile(r"com\.arthenica\.ffmpegkit"),
    re.compile(r"\b(?:FFmpegKit|FFmpegKitConfig|ReturnCode)\b"),
    re.compile(r"libffmpegkit\.so"),
    re.compile(r"smart-exception-java"),
)
def main():
    errors=[]
    for source in ("main","qa","release"):
        base=ROOT/"app"/"src"/source
        if not base.exists(): continue
        for path in sorted(p for p in base.rglob("*") if p.is_file() and p.suffix in {".kt",".java",".xml",".pro"}):
            for number,line in enumerate(path.read_text(encoding="utf-8").splitlines(),1):
                if any(pattern.search(line) for pattern in PATTERNS):
                    errors.append(f"{path.relative_to(ROOT)}:{number}: {line.strip()}")
    if errors:
        print("\n".join(errors)); return 1
    print("No removed FFmpeg wrapper references in production source.")
    return 0
if __name__=="__main__": raise SystemExit(main())
