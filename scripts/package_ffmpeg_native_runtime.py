#!/usr/bin/env python3
"""Package FFmpeg's C shared-library runtime and headers for one Android ABI.

The FFmpegKitNext AAR is a build transport only. This output excludes the
FFmpegKit JNI wrapper and Java classes; it contains only the public FFmpeg C
libraries, headers and deterministic verification metadata.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
import zipfile
from pathlib import Path

CORE_LIBRARIES = (
    "libavutil.so", "libswresample.so", "libswscale.so",
    "libavcodec.so", "libavformat.so", "libavfilter.so",
)
ABI_LAYOUT = {
    "armeabi-v7a": ("armeabi-v7a", 1, 40),
    "armeabi-v7a-neon": ("armeabi-v7a", 1, 40),
    "arm64-v8a": ("arm64-v8a", 2, 183),
    "x86": ("x86", 1, 3),
    "x86_64": ("x86_64", 2, 62),
}
PUBLIC_HEADER_DIRS = (
    "libavcodec", "libavformat", "libavfilter",
    "libavutil", "libswresample", "libswscale",
)
REQUIRED_HEADERS = (
    "libavcodec/avcodec.h", "libavformat/avformat.h",
    "libavfilter/avfilter.h", "libavutil/avutil.h",
    "libswresample/swresample.h", "libswscale/swscale.h",
)


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def elf_identity(data: bytes) -> tuple[int, int]:
    if len(data) < 20 or data[:4] != b"\x7fELF":
        raise ValueError("native payload is not an ELF shared library")
    elf_class, byte_order = data[4], data[5]
    if byte_order != 1:
        raise ValueError("only little-endian Android ELF libraries are supported")
    return elf_class, int.from_bytes(data[18:20], "little")


def validate_elf_identity(data: bytes, abi: str) -> tuple[int, int]:
    if abi not in ABI_LAYOUT:
        raise ValueError(f"unsupported Android ABI: {abi}")
    actual = elf_identity(data)
    expected = ABI_LAYOUT[abi][1:]
    if actual != expected:
        raise ValueError(f"ELF identity {actual} does not match {abi} {expected}")
    return actual


def load_segment_alignments(readelf_output: str) -> list[int]:
    alignments: list[int] = []
    for line in readelf_output.splitlines():
        fields = line.split()
        if fields and fields[0] == "LOAD":
            try:
                alignments.append(int(fields[-1], 0))
            except ValueError as error:
                raise ValueError(f"cannot parse PT_LOAD alignment: {line}") from error
    if not alignments:
        raise ValueError("ELF has no readable PT_LOAD program headers")
    return alignments


def validate_page_alignment(alignments: list[int]) -> list[int]:
    if not alignments or any(value < 16384 for value in alignments):
        raise ValueError(f"PT_LOAD segment alignment is below 16 KB: {alignments}")
    return alignments


def validate_elf(path: Path, abi: str) -> dict:
    data = path.read_bytes()
    elf_class, machine = validate_elf_identity(data, abi)
    result = subprocess.run(
        ["readelf", "-lW", str(path)],
        check=True, capture_output=True, text=True,
    )
    alignments = validate_page_alignment(load_segment_alignments(result.stdout))
    return {
        "sha256": sha256_bytes(data),
        "size": len(data),
        "elfClass": elf_class,
        "machine": machine,
        "loadAlignments": [hex(value) for value in alignments],
    }


def copy_headers(source: Path, destination: Path) -> int:
    if not source.is_dir():
        raise ValueError(f"FFmpeg source directory missing: {source}")
    destination.mkdir(parents=True, exist_ok=True)
    count = 0
    for directory in PUBLIC_HEADER_DIRS:
        source_dir = source / directory
        if not source_dir.is_dir():
            raise ValueError(f"FFmpeg public header directory missing: {source_dir}")
        for header in source_dir.rglob("*.h"):
            target = destination / header.relative_to(source)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(header, target)
            count += 1
    config = source / "config.h"
    if not config.is_file():
        raise ValueError("configured FFmpeg config.h is missing")
    shutil.copy2(config, destination / "config.h")
    count += 1
    missing = [name for name in REQUIRED_HEADERS if not (destination / name).is_file()]
    if missing:
        raise ValueError(f"required FFmpeg public headers missing: {', '.join(missing)}")
    return count


def aar_library_name(name: str, variant: str) -> str:
    """Return the actual AAR entry name for the selected Android build variant."""
    if variant == "armeabi-v7a-neon":
        return name.removesuffix(".so") + "_neon.so"
    return name


def package(aar: Path, variant: str, source: Path, output: Path) -> dict:
    if variant not in ABI_LAYOUT:
        raise ValueError(f"unsupported build variant: {variant}")
    aar_abi = ABI_LAYOUT[variant][0]
    if not aar.is_file():
        raise ValueError(f"ABI AAR missing: {aar}")
    with zipfile.ZipFile(aar) as archive:
        names = set(archive.namelist())
        libraries = {}
        for name in CORE_LIBRARIES:
            archive_path = f"jni/{aar_abi}/{aar_library_name(name, variant)}"
            if archive_path not in names:
                raise ValueError(f"required FFmpeg C library missing from AAR: {archive_path}")
            libraries[name] = archive.read(archive_path)

    output.mkdir(parents=True, exist_ok=True)
    lib_dir, include_dir = output / "lib", output / "include"
    lib_dir.mkdir(parents=True, exist_ok=True)
    library_metadata = {}
    for name, data in libraries.items():
        target = lib_dir / name
        target.write_bytes(data)
        library_metadata[name] = validate_elf(target, variant)
    header_count = copy_headers(source, include_dir)

    header_index = "".join(
        f"{p.relative_to(include_dir).as_posix()}:{sha256_bytes(p.read_bytes())}\n"
        for p in sorted(include_dir.rglob("*")) if p.is_file()
    )
    manifest = {
        "schemaVersion": 1,
        "buildVariant": variant,
        "androidAbi": aar_abi,
        "ffmpegLibraries": library_metadata,
        "headerCount": header_count,
        "headersSha256": hashlib.sha256(header_index.encode()).hexdigest(),
        "sourceAarSha256": hashlib.sha256(aar.read_bytes()).hexdigest(),
        "excludedWrapper": "libffmpegkit.so",
        "excludedCxxRuntime": "libc++_shared.so",
        "pageSizeBytes": 16384,
    }
    (output / "manifest.json").write_text(
        json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--aar", required=True, type=Path)
    parser.add_argument("--variant", required=True, choices=sorted(ABI_LAYOUT))
    parser.add_argument("--ffmpeg-source-dir", required=True, type=Path)
    parser.add_argument("--output-dir", required=True, type=Path)
    args = parser.parse_args()
    manifest = package(args.aar, args.variant, args.ffmpeg_source_dir, args.output_dir)
    print(
        f"Packaged {len(manifest['ffmpegLibraries'])} FFmpeg C libraries "
        f"and {manifest['headerCount']} headers for {manifest['buildVariant']}."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
