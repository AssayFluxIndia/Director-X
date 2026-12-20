#!/usr/bin/env python3
"""Assemble five verified ABI builds into the four-ABI Director X runtime."""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import zipfile
from pathlib import Path

VARIANTS = {
    "armeabi-v7a": "armeabi-v7a",
    "armeabi-v7a-neon": "armeabi-v7a",
    "arm64-v8a": "arm64-v8a",
    "x86": "x86",
    "x86_64": "x86_64",
}
SELECTED = {
    "armeabi-v7a": "armeabi-v7a-neon",
    "arm64-v8a": "arm64-v8a",
    "x86": "x86",
    "x86_64": "x86_64",
}
CORE_LIBRARIES = {
    "libavcodec.so", "libavfilter.so", "libavformat.so",
    "libavutil.so", "libswresample.so", "libswscale.so",
}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def assemble(input_root: Path, output_dir: Path, lock_path: Path) -> dict:
    if not input_root.is_dir():
        raise ValueError(f"ABI artifact root missing: {input_root}")
    if not lock_path.is_file():
        raise ValueError(f"native source lock missing: {lock_path}")
    lock = json.loads(lock_path.read_text(encoding="utf-8"))
    output_dir.mkdir(parents=True, exist_ok=True)
    runtime_root = output_dir / "native-runtime"
    if runtime_root.exists():
        shutil.rmtree(runtime_root)
    runtime_root.mkdir(parents=True)

    selected_manifests = {}
    for abi, variant in SELECTED.items():
        source = input_root / f"ffmpeg-abi-{variant}" / "native-runtime"
        manifest_path = source / "manifest.json"
        if not manifest_path.is_file():
            raise ValueError(f"missing verified native runtime for {variant}")
        item = json.loads(manifest_path.read_text(encoding="utf-8"))
        if item.get("buildVariant") != variant or item.get("androidAbi") != abi:
            raise ValueError(f"ABI manifest mismatch for {variant}")
        if set(item.get("ffmpegLibraries", {})) != CORE_LIBRARIES:
            raise ValueError(f"FFmpeg library inventory mismatch for {variant}")
        target = runtime_root / abi
        shutil.copytree(source, target)
        selected_manifests[abi] = item

    manifest = {
        "schemaVersion": 1,
        "product": "Director X Native FFmpeg Runtime",
        "source": lock.get("source", {}),
        "build": lock.get("build", {}),
        "components": [
            item for item in lock.get("components", [])
            if item.get("name") != "ffmpeg-kit-next"
        ],
        "sourceBuildVariants": list(VARIANTS),
        "packagedAbis": sorted(SELECTED),
        "armv7PackagedVariant": "armeabi-v7a-neon",
        "pageSizeBytes": 16384,
        "abis": selected_manifests,
    }
    manifest_path = output_dir / "native-runtime-manifest.json"
    manifest_path.write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    archive_path = output_dir / "directorx-ffmpeg-native-runtime.zip"
    with zipfile.ZipFile(archive_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        archive.write(manifest_path, "native-runtime-manifest.json")
        for path in sorted(runtime_root.rglob("*")):
            if path.is_file():
                archive.write(path, path.relative_to(output_dir).as_posix())
    sums = [
        f"{sha256(archive_path)}  {archive_path.name}",
        f"{sha256(manifest_path)}  {manifest_path.name}",
    ]
    (output_dir / "NATIVE-RUNTIME-SHA256SUMS").write_text("\n".join(sums) + "\n", encoding="utf-8")
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--input-root", required=True, type=Path)
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument(
        "--native-lock",
        type=Path,
        default=Path("third_party/ffmpeg-kit-next/native-lock.json"),
    )
    args = parser.parse_args()
    manifest = assemble(args.input_root, args.output_dir, args.native_lock)
    print(
        f"Assembled standalone FFmpeg runtime for {len(manifest['packagedAbis'])} ABIs "
        f"from {len(manifest['sourceBuildVariants'])} build variants."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
