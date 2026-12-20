import tempfile
import unittest
from pathlib import Path

from scripts.verify_installed_ffmpeg_runtime import ABIS, HEADERS, LIBRARIES, validate


class InstalledRuntimeTests(unittest.TestCase):
    def make_runtime(self, root: Path) -> None:
        for abi in ABIS:
            lib_dir = root / "app/src/main/jniLibs" / abi
            include_dir = root / "app/src/main/cpp/third_party/ffmpeg" / abi / "include"
            lib_dir.mkdir(parents=True)
            include_dir.mkdir(parents=True)
            for library in LIBRARIES:
                (lib_dir / library).write_bytes(b"placeholder")
            for header in ("config.h", *HEADERS):
                path = include_dir / header
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("/* fixture */", encoding="utf-8")

    def test_accepts_complete_four_abi_runtime_layout(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.make_runtime(root)
            self.assertEqual(validate(root), [])

    def test_rejects_missing_library_and_header(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.make_runtime(root)
            (root / "app/src/main/jniLibs/arm64-v8a/libavfilter.so").unlink()
            (root / "app/src/main/cpp/third_party/ffmpeg/x86/include/config.h").unlink()
            errors = validate(root)
            self.assertTrue(any("arm64-v8a" in item and "libavfilter.so" in item for item in errors))
            self.assertTrue(any("x86" in item and "config.h" in item for item in errors))

    def test_rejects_ffmpegkit_wrapper_in_standalone_payload(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.make_runtime(root)
            (root / "app/src/main/jniLibs/x86_64/libffmpegkit.so").write_bytes(b"wrapper")
            self.assertTrue(any("FFmpegKit JNI wrapper" in item for item in validate(root)))


if __name__ == "__main__":
    unittest.main()
