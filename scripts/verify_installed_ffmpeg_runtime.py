#!/usr/bin/env python3
"""Fail-closed check for the standalone FFmpeg C runtime consumed by Android CMake.

This checks the installed build inputs, not the correctness of the compiled ELF
payload. ELF identity, 16 KiB LOAD alignment and provenance remain the runtime
packager's responsibility.
"""
from __future__ import annotations

import argparse
from pathlib import Path

ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
LIBRARIES = (
    "libavutil.so",
    "libswresample.so",
    "libswscale.so",
    "libavcodec.so",
    "libavformat.so",
    "libavfilter.so",
)
HEADERS = (
    "libavformat/avformat.h",
    "libavcodec/avcodec.h",
    "libavutil/avutil.h",
    "libavfilter/avfilter.h",
    "libswresample/swresample.h",
    "libswscale/swscale.h",
)


def validate(root: Path) -> list[str]:
    problems: list[str] = []
    for abi in ABIS:
        lib_dir = root / "app/src/main/jniLibs" / abi
        include_dir = root / "app/src/main/cpp/third_party/ffmpeg" / abi / "include"
        for library in LIBRARIES:
            if not (lib_dir / library).is_file():
                problems.append(f"{abi}: missing {lib_dir / library}")
        for header in ("config.h", *HEADERS):
            if not (include_dir / header).is_file():
                problems.append(f"{abi}: missing {include_dir / header}")
        if (lib_dir / "libffmpegkit.so").exists():
            problems.append(f"{abi}: FFmpegKit JNI wrapper must not be in the standalone runtime")
    return problems


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path("."))
    args = parser.parse_args()
    problems = validate(args.root.resolve())
    if problems:
        print("Standalone FFmpeg runtime is incomplete:")
        print("\n".join(f" - {item}" for item in problems))
        return 1
    print("Standalone FFmpeg runtime inputs are present for all four Android ABIs.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
