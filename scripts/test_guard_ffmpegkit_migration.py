from __future__ import annotations
import tempfile,unittest
from pathlib import Path
from guard_ffmpegkit_migration import ALLOWED_LEGACY_ADAPTER,scan
class GuardTests(unittest.TestCase):
 def test_allows_approved_adapter(self):
  with tempfile.TemporaryDirectory() as d:
   p=Path(d)/ALLOWED_LEGACY_ADAPTER;p.parent.mkdir(parents=True);p.write_text("import com.arthenica.ffmpegkit.FFmpegKit\nFFmpegKit.execute(cmd)\n",encoding="utf-8");self.assertEqual(scan(Path(d)),[])
 def test_rejects_new_main_source(self):
  with tempfile.TemporaryDirectory() as d:
   p=Path(d)/"app/src/main/java/New.kt";p.parent.mkdir(parents=True);p.write_text("import com.arthenica.ffmpegkit.FFmpegKit\nFFmpegKit.execute(cmd)\n",encoding="utf-8");self.assertEqual(len(scan(Path(d))),2)
 def test_rejects_qa_and_release_source(self):
  for variant in ("qa","release"):
   with self.subTest(variant=variant),tempfile.TemporaryDirectory() as d:
    p=Path(d)/f"app/src/{variant}/java/Engine.java";p.parent.mkdir(parents=True);p.write_text("ReturnCode.SUCCESS;\n",encoding="utf-8");self.assertEqual(len(scan(Path(d))),1)
 def test_ignores_unit_test_fixtures(self):
  with tempfile.TemporaryDirectory() as d:
   p=Path(d)/"app/src/test/java/LegacyTest.kt";p.parent.mkdir(parents=True);p.write_text("FFmpegKit.execute(cmd)\n",encoding="utf-8");self.assertEqual(scan(Path(d)),[])
if __name__=="__main__":unittest.main()
