#!/usr/bin/env python3
"""Generate a deterministic Phase 0 repository and native-migration baseline."""
from __future__ import annotations
import argparse,json,re,subprocess
from pathlib import Path
SKIP={".git",".gradle",".idea",".kotlin",".venv","__pycache__","build","node_modules"}
SUFFIXES={".kt",".java",".kts",".gradle",".xml",".pro",".cmake",".txt",".json",".toml",".yml",".yaml",".py",".sh",".ps1",".md",".properties"}
REFS={"java_package":re.compile(r"com\.arthenica\.ffmpegkit"),"api_symbol":re.compile(r"\b(?:FFmpegKit|FFmpegKitConfig|ReturnCode)\b"),"artifact":re.compile(r"ffmpeg-kit-next|smart-exception-java",re.I),"wrapper_library":re.compile(r"libffmpegkit\.so")}
CALLS={"reverse":re.compile(r"\breverseClipToFile\s*\("),"subtitle_burn":re.compile(r"\bburnSubtitles\s*\("),"image_sequence":re.compile(r"\bencodeImageSequenceWithAudio\s*\("),"loudness":re.compile(r"\bnormalizeLoudness\s*\(")}
ABIS=("arm64-v8a","armeabi-v7a","x86","x86_64")
def rel(p,r):return p.relative_to(r).as_posix()
def files(root):
 for p in sorted(root.rglob("*")):
  if p.is_file() and p.suffix.lower() in SUFFIXES and not any(x in SKIP for x in p.relative_to(root).parts):yield p
def read(root,name):
 try:return (root/name).read_text(encoding="utf-8")
 except OSError:return ""
def block(s,pattern):
 m=re.search(pattern,s,re.M)
 if not m:return ""
 depth=1
 for i in range(m.end(),len(s)):
  if s[i]=="{":depth+=1
  elif s[i]=="}":
   depth-=1
   if depth==0:return s[m.end():i]
 return s[m.end():]
def references(root):
 out=[]
 for p in files(root):
  try:ls=p.read_text(encoding="utf-8").splitlines()
  except (OSError,UnicodeError):continue
  for n,line in enumerate(ls,1):
   for kind,pat in REFS.items():
    if pat.search(line):out.append({"path":rel(p,root),"line":n,"category":kind,"text":line.strip()[:220]})
 return out
def callers(root):
 out={k:[] for k in CALLS}
 for base in (root/"app/src/main/java",root/"app/src/main/kotlin",root/"app/src/qa/java",root/"app/src/qa/kotlin"):
  if not base.is_dir():continue
  for p in sorted(base.rglob("*")):
   if not p.is_file() or p.suffix not in {".kt",".java"}:continue
   try:ls=p.read_text(encoding="utf-8").splitlines()
   except (OSError,UnicodeError):continue
   for n,line in enumerate(ls,1):
    for key,pat in CALLS.items():
     if pat.search(line):out[key].append({"path":rel(p,root),"line":n,"text":line.strip()[:220]})
 return out
def build_config(root):
 g=read(root,"app/build.gradle.kts");c=read(root,"app/src/main/cpp/CMakeLists.txt")
 def val(pat,cast=str):
  m=re.search(pat,g);return cast(m.group(1)) if m else None
 a=re.search(r"abiFilters\s*\+=\s*listOf\(([^)]*)\)",g);f=re.search(r"cppFlags\s*\+=\s*listOf\(([^)]*)\)",g)
 cm=re.search(r"cmake_minimum_required\s*\(VERSION\s+([^)]+)\)",c,re.I);co=re.search(r"set\(DIRECTORX_FFMPEG_COMPONENTS\s+([^)]+)\)",c)
 abis=re.findall(r'"([^"]+)"',a.group(1)) if a else []
 return {"minSdk":val(r"\bminSdk\s*=\s*(\d+)",int),"compileSdk":val(r"\bcompileSdk\s*=\s*(\d+)",int),"targetSdk":val(r"\btargetSdk\s*=\s*(\d+)",int),"ndkVersion":val(r'\bndkVersion\s*=\s*"([^"]+)"'),"cmakeMinimumVersion":cm.group(1).strip() if cm else None,"abiFilters":abis,"expectedAbis":list(ABIS),"allExpectedAbisConfigured":set(ABIS).issubset(abis),"cppFlags":re.findall(r'"([^"]+)"',f.group(1)) if f else [],"ffmpegComponents":co.group(1).split() if co else []}
def native_coverage(root):
 c=read(root,"app/src/main/java/com/directorx/editor/nativeengine/NativeMediaContracts.kt");d=read(root,"app/src/main/java/com/directorx/editor/nativeengine/NativeMediaEngineImpl.kt");b=read(root,"app/src/main/java/com/directorx/editor/nativeengine/NativeMediaBridge.kt");cpp=read(root,"app/src/main/cpp/jni/native_media_bridge.cpp")
 ops=re.findall(r"\b([A-Z][A-Z0-9_]+)\s*,?",block(c,r"enum\s+class\s+NativeMediaOperation\s*\{"));disp=block(d,r"when\s*\(\s*request\.operation\s*\)\s*\{")
 routed=sorted(x for x in ops if re.search(rf"\bNativeMediaOperation\.{re.escape(x)}\b",disp))
 kt=sorted(set(re.findall(r"external\s+fun\s+(native\w+)\s*\(",b)));cc=sorted(set(re.findall(r"Java_com_directorx_editor_nativeengine_NativeMediaBridge_(native\w+)\s*\(",cpp)))
 return {"declared":ops,"dispatched":routed,"notDispatched":sorted(set(ops)-set(routed)),"kotlinJni":kt,"cppJni":cc,"missingCpp":sorted(set(kt)-set(cc)),"missingKotlin":sorted(set(cc)-set(kt))}
def audit(root,revision):
 root=root.resolve();refs=references(root);allowed="app/src/main/java/com/directorx/editor/engine/FFmpegEngine.kt"
 outside=[x for x in refs if x["path"].startswith(("app/src/main/","app/src/qa/","app/src/release/")) and x["path"]!=allowed]
 wf=sorted(rel(p,root) for p in (root/".github/workflows").glob("*") if p.is_file()) if (root/".github/workflows").is_dir() else []
 counts={"productionKotlinJava":0,"unitTestKotlinJava":0,"instrumentationKotlinJava":0,"cppSources":0};src=root/"app/src"
 if src.is_dir():
  for p in src.rglob("*"):
   if not p.is_file() or any(x in SKIP for x in p.relative_to(root).parts):continue
   r=rel(p,root)
   if p.suffix in {".kt",".java"}:
    if "/src/main/" in r:counts["productionKotlinJava"]+=1
    elif "/src/test/" in r:counts["unitTestKotlinJava"]+=1
    elif "/src/androidTest/" in r:counts["instrumentationKotlinJava"]+=1
   elif p.suffix in {".cpp",".cc",".c",".h",".hpp"}:counts["cppSources"]+=1
 return {"schemaVersion":1,"branch":"Alpha","revision":revision,"sourceCounts":counts,"androidBuild":build_config(root),"nativeCoverage":native_coverage(root),"legacyCallers":callers(root),"ffmpegKitReferences":refs,"ffmpegKit":{"referenceLines":len(refs),"allowedAdapter":allowed,"productionReferencesOutsideAdapter":outside,"guardExists":(root/"scripts/guard_ffmpegkit_migration.py").is_file()},"workflowFiles":wf,"requiredGradleTasks":[":app:verifyFfmpegKitMigrationBoundary",":app:phase0RepositoryAudit",":app:assembleQa",":app:testQaUnitTest",":app:lintQa"]}
def render(r):
 c=r["androidBuild"];n=r["nativeCoverage"];lines=["# Phase 0 — reproducible repository baseline","",f"- Branch: {r['branch']}",f"- Revision: {r['revision']}","","## Source counts",""]
 lines += [f"- {k}: {v}" for k,v in r["sourceCounts"].items()]
 lines += ["","## Android/native build configuration",""]+[f"- {k}: {v}" for k,v in c.items()]
 lines += ["","## Native operation and JNI coverage","",f"- Declared operations: {len(n['declared'])}",f"- Dispatched operations: {len(n['dispatched'])}",f"- Not dispatched: {', '.join(n['notDispatched']) or 'none'}",f"- Kotlin JNI without C++: {', '.join(n['missingCpp']) or 'none'}",f"- C++ JNI without Kotlin: {', '.join(n['missingKotlin']) or 'none'}","","## Production legacy call sites",""]
 for k,items in r["legacyCallers"].items():
  lines.append(f"### {k} ({len(items)})");lines += [f"- {x['path']}:{x['line']} — {x['text']}" for x in items]
 lines += ["","## FFmpegKit reference inventory","",f"- Matching lines: {r['ffmpegKit']['referenceLines']}",f"- Approved adapter: {r['ffmpegKit']['allowedAdapter']}",f"- Production references outside adapter: {len(r['ffmpegKit']['productionReferencesOutsideAdapter'])}"]
 lines += [f"- {x['path']}:{x['line']} [{x['category']}] {x['text']}" for x in r["ffmpegKitReferences"]]
 lines += ["","## CI and required verification","",f"- Workflow files present: {len(r['workflowFiles'])}"]+[f"- {x}" for x in r["requiredGradleTasks"]]
 lines += ["","This inventory does not prove Gradle, native ABI loading or device operations passed.",""];return "\n".join(lines)
def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument("--root",type=Path,default=Path(__file__).resolve().parents[1]);p.add_argument("--revision");p.add_argument("--output-dir",type=Path,required=True);p.add_argument("--check",action="store_true");a=p.parse_args()
 try:rev=a.revision or subprocess.check_output(["git","rev-parse","HEAD"],cwd=a.root,text=True,stderr=subprocess.DEVNULL).strip()
 except (OSError,subprocess.CalledProcessError):rev="unknown"
 r=audit(a.root,rev);a.output_dir.mkdir(parents=True,exist_ok=True)
 (a.output_dir/"phase0-baseline.json").write_text(json.dumps(r,indent=2)+"\n",encoding="utf-8");md=render(r);(a.output_dir/"phase0-baseline.md").write_text(md+"\n",encoding="utf-8");print(md)
 n=r["nativeCoverage"]
 if a.check and (not r["ffmpegKit"]["guardExists"] or not r["androidBuild"]["allExpectedAbisConfigured"] or n["missingCpp"] or n["missingKotlin"]):return 1
 return 0
if __name__=="__main__":raise SystemExit(main())
