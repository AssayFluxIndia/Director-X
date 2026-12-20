from __future__ import annotations
import tempfile,unittest
from pathlib import Path
from phase0_audit import build_config,native_coverage,references
class Phase0Tests(unittest.TestCase):
 def test_build_matrix(self):
  with tempfile.TemporaryDirectory() as d:
   r=Path(d);(r/"app").mkdir();(r/"app/build.gradle.kts").write_text('android { compileSdk = 37\n defaultConfig { minSdk = 31\n targetSdk = 37\n ndkVersion = "27.3.13750724"\n ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") } } }',encoding="utf-8")
   p=r/"app/src/main/cpp/CMakeLists.txt";p.parent.mkdir(parents=True);p.write_text("set(DIRECTORX_FFMPEG_COMPONENTS avutil swresample swscale avcodec avformat avfilter)",encoding="utf-8")
   c=build_config(r);self.assertEqual(c["minSdk"],31);self.assertEqual(c["compileSdk"],37);self.assertTrue(c["allExpectedAbisConfigured"]);self.assertEqual(len(c["ffmpegComponents"]),6)
 def test_native_dispatch_and_jni_parity(self):
  with tempfile.TemporaryDirectory() as d:
   r=Path(d);ps=[r/"app/src/main/java/com/directorx/editor/nativeengine/NativeMediaContracts.kt",r/"app/src/main/java/com/directorx/editor/nativeengine/NativeMediaEngineImpl.kt",r/"app/src/main/java/com/directorx/editor/nativeengine/NativeMediaBridge.kt",r/"app/src/main/cpp/jni/native_media_bridge.cpp"]
   for p in ps:p.parent.mkdir(parents=True,exist_ok=True)
   ps[0].write_text("enum class NativeMediaOperation { PROBE, REVERSE_CLIP }",encoding="utf-8");ps[1].write_text("when (request.operation) { NativeMediaOperation.PROBE -> {} }",encoding="utf-8");ps[2].write_text("external fun nativeProbeFile()",encoding="utf-8");ps[3].write_text("Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeProbeFile()",encoding="utf-8")
   n=native_coverage(r);self.assertEqual(n["notDispatched"],["REVERSE_CLIP"]);self.assertEqual(n["missingCpp"],[])
 def test_reference_scan_categories(self):
  with tempfile.TemporaryDirectory() as d:
   r=Path(d);p=r/"app/src/main/java/Legacy.kt";p.parent.mkdir(parents=True);p.write_text("import com.arthenica.ffmpegkit.FFmpegKit\n",encoding="utf-8")
   self.assertEqual({x["category"] for x in references(r)},{"java_package","api_symbol"})
if __name__=="__main__":unittest.main()
