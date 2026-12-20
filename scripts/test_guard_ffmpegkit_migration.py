from __future__ import annotations
import tempfile
import unittest
from pathlib import Path
from guard_ffmpegkit_migration import scan

class GuardTests(unittest.TestCase):
    def test_rejects_legacy_api_in_main_source(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "app/src/main/java/New.kt"
            path.parent.mkdir(parents=True)
            path.write_text("import com.arthenica.ffmpegkit.FFmpegKit\nFFmpegKit.execute(cmd)\n", encoding="utf-8")
            self.assertEqual(len(scan(Path(directory))), 2)

    def test_rejects_legacy_api_in_qa_and_release_sources(self):
        for variant in ("qa", "release"):
            with self.subTest(variant=variant), tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / f"app/src/{variant}/java/Engine.java"
                path.parent.mkdir(parents=True)
                path.write_text("ReturnCode.SUCCESS;\n", encoding="utf-8")
                self.assertEqual(len(scan(Path(directory))), 1)

    def test_ignores_unit_test_fixtures(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "app/src/test/java/LegacyTest.kt"
            path.parent.mkdir(parents=True)
            path.write_text("FFmpegKit.execute(cmd)\n", encoding="utf-8")
            self.assertEqual(scan(Path(directory)), [])

if __name__ == "__main__":
    unittest.main()
