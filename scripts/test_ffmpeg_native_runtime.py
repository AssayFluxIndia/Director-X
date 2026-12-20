#!/usr/bin/env python3
import importlib.util
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location(
    "package_ffmpeg_native_runtime", ROOT / "package_ffmpeg_native_runtime.py"
)
package_module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(package_module)

assemble_spec = importlib.util.spec_from_file_location(
    "assemble_ffmpeg_native_runtime", ROOT / "assemble_ffmpeg_native_runtime.py"
)
assemble_module = importlib.util.module_from_spec(assemble_spec)
assemble_spec.loader.exec_module(assemble_module)


class NativeRuntimePackagingTests(unittest.TestCase):
    def test_elf_identity_for_each_abi(self):
        cases = {
            "armeabi-v7a": (1, 40),
            "armeabi-v7a-neon": (1, 40),
            "arm64-v8a": (2, 183),
            "x86": (1, 3),
            "x86_64": (2, 62),
        }
        for abi, expected in cases.items():
            data = bytearray(20)
            data[:4] = b"\x7fELF"
            data[4] = expected[0]
            data[5] = 1
            data[18:20] = expected[1].to_bytes(2, "little")
            self.assertEqual(package_module.validate_elf_identity(bytes(data), abi), expected)

    def test_rejects_wrong_elf_identity(self):
        data = bytearray(20)
        data[:4] = b"\x7fELF"
        data[4] = 2
        data[5] = 1
        data[18:20] = (183).to_bytes(2, "little")
        with self.assertRaises(ValueError):
            package_module.validate_elf_identity(bytes(data), "x86_64")

    def test_rejects_non_elf_payload(self):
        with self.assertRaises(ValueError):
            package_module.elf_identity(b"not an ELF library")

    def test_load_segment_alignment_parser(self):
        sample = """Program Headers:
  Type           Offset   VirtAddr           PhysAddr           FileSiz  MemSiz   Flg Align
  LOAD           0x000000 0x0000000000000000 0x0000000000000000 0x001000 0x001000 R E 0x4000
  LOAD           0x001000 0x0000000000004000 0x0000000000004000 0x001000 0x001000 RW  0x4000
"""
        self.assertEqual(package_module.load_segment_alignments(sample), [16384, 16384])


    def test_assembly_selects_neon_armv7_and_emits_checksums(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            input_root = root / "abi-artifacts"
            output_root = root / "output"
            variants = {
                "armeabi-v7a": "armeabi-v7a",
                "armeabi-v7a-neon": "armeabi-v7a",
                "arm64-v8a": "arm64-v8a",
                "x86": "x86",
                "x86_64": "x86_64",
            }
            libraries = sorted(assemble_module.CORE_LIBRARIES)
            for variant, abi in variants.items():
                runtime = input_root / f"ffmpeg-abi-{variant}" / "native-runtime"
                (runtime / "lib").mkdir(parents=True)
                (runtime / "include").mkdir()
                (runtime / "include" / "config.h").write_text("/* fixture */\\n")
                for name in libraries:
                    (runtime / "lib" / name).write_bytes(b"fixture")
                (runtime / "manifest.json").write_text(json.dumps({
                    "buildVariant": variant,
                    "androidAbi": abi,
                    "ffmpegLibraries": {name: {} for name in libraries},
                }))
            lock = root / "native-lock.json"
            lock.write_text(json.dumps({
                "source": {"commit": "fixture"},
                "build": {"androidNdk": "fixture"},
                "components": [{"name": "FFmpeg", "version": "fixture"}],
            }))
            manifest = assemble_module.assemble(input_root, output_root, lock)
            self.assertEqual(manifest["packagedAbis"], ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"])
            self.assertEqual(manifest["abis"]["armeabi-v7a"]["buildVariant"], "armeabi-v7a-neon")
            self.assertTrue((output_root / "NATIVE-RUNTIME-SHA256SUMS").is_file())
            with zipfile.ZipFile(output_root / "directorx-ffmpeg-native-runtime.zip") as archive:
                self.assertIn("native-runtime/armeabi-v7a/lib/libavcodec.so", archive.namelist())
                self.assertNotIn("native-runtime/armeabi-v7a/lib/libffmpegkit.so", archive.namelist())


    def test_armv7_neon_aar_uses_suffixed_library_names(self):
        for name in package_module.CORE_LIBRARIES:
            self.assertEqual(
                package_module.aar_library_name(name, "armeabi-v7a-neon"),
                name.removesuffix(".so") + "_neon.so",
            )
        self.assertEqual(
            package_module.aar_library_name("libavutil.so", "armeabi-v7a"),
            "libavutil.so",
        )

    def test_rejects_bad_alignment(self):
        with self.assertRaises(ValueError):
            package_module.validate_page_alignment(
                package_module.load_segment_alignments(
                    "LOAD 0x0 0x0 0x0 0x100 0x100 R E 0x1000"
                )
            )


if __name__ == "__main__":
    unittest.main()
