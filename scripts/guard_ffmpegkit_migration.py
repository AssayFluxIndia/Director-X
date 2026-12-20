#!/usr/bin/env python3
"""Keep FFmpegKit references inside the single temporary migration adapter."""
from __future__ import annotations
import re,sys
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
SOURCE_ROOTS=(Path("app/src/main"),Path("app/src/qa"),Path("app/src/release"))
ALLOWED_LEGACY_ADAPTER=Path("app/src/main/java/com/directorx/editor/engine/FFmpegEngine.kt")
PATTERNS=(re.compile(r"com\.arthenica\.ffmpegkit"),re.compile(r"\bFFmpegKit(?:Config)?\b"),re.compile(r"\bReturnCode\b"))
def scan(root:Path=ROOT)->list[str]:
 root=root.resolve();bad=[]
 for source in SOURCE_ROOTS:
  base=root/source
  if not base.exists():continue
  for path in sorted(base.rglob("*")):
   if not path.is_file() or path.suffix not in {".kt",".java"}:continue
   rel=path.relative_to(root)
   if rel==ALLOWED_LEGACY_ADAPTER:continue
   try:lines=path.read_text(encoding="utf-8").splitlines()
   except (OSError,UnicodeError) as error:bad.append(f"{rel}: cannot read source ({error})");continue
   for number,line in enumerate(lines,1):
    if any(p.search(line) for p in PATTERNS):bad.append(f"{rel}:{number}: new FFmpegKit reference")
 return bad
def main():
 bad=scan()
 if bad:print("FFmpegKit usage escaped the approved adapter:\n"+"\n".join(bad));return 1
 print(f"FFmpegKit migration guard passed; temporary adapter allowlisted: {ALLOWED_LEGACY_ADAPTER}");return 0
if __name__=="__main__":sys.exit(main())
