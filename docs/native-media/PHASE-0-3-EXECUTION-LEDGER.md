# Phase 0–3 execution ledger

**Target:** `Alpha`  
**Working branch:** `native/complete-four-media-operations`  
**Baseline:** `69772a058b9233c904e91f6dbdd90debc068ad90`  
**Status:** In progress. This ledger records verified implementation and acceptance evidence; it is not a completion declaration.

## Phase 0 — inventory and baseline

| Area | Verified location | Current finding |
|---|---|---|
| Typed request/operation boundary | `app/src/main/java/com/directorx/editor/nativeengine/NativeMediaContracts.kt` | 13 enum operations; shared options object; no operation-specific request hierarchy yet |
| JNI declarations | `app/src/main/java/com/directorx/editor/nativeengine/NativeMediaBridge.kt` | JNI surface exists for nine operations; four requested operations have no declarations |
| Native dispatcher | `app/src/main/java/com/directorx/editor/nativeengine/NativeMediaEngineImpl.kt` | Nine operations admitted; four operations fail closed |
| Native implementation | `app/src/main/cpp/jni/native_media_bridge.cpp` | Nine native operation implementations; no reverse, subtitle burn-in, loudness normalization, or image-sequence encoder |
| Runtime build | `app/src/main/cpp/CMakeLists.txt`, `.github/workflows/ffmpeg-native-build-9.0.2.yml` | Six FFmpeg C libraries; libavfilter linked; libass/filter availability still needs runtime verification |
| Android integration | `app/src/androidTest/java/com/directorx/editor/nativeengine/NativeMediaOperationsInstrumentationTest.kt` | Existing operation tests; reverse test explicitly asserts unsupported behavior |
| Legacy adapter | `app/src/main/java/com/directorx/editor/engine/FFmpegEngine.kt` | FFmpegKit execution remains; reverse, burn subtitles, loudness and image-sequence methods still use command execution |
| Production reverse caller | `app/src/main/java/com/directorx/editor/engine/VideoEngine.kt` | Calls `reverseClipToFile`; must move to typed native request |
| Production subtitle caller | `app/src/main/java/com/directorx/editor/ui/editor/ExportDelegate.kt` | Calls `burnSubtitles`; must move to typed native request |
| Production image-sequence callers | `UpscaleEngine.kt`, `InpaintingEngine.kt`, `StyleTransferEngine.kt`, `FrameInterpolationEngine.kt` under `app/src/main/java/com/directorx/editor/engine/` | All four call `encodeImageSequenceWithAudio`; require explicit ordered-frame and audio-source contract |
| Loudness callers | `app/src/main/java/com/directorx/editor/engine/FFmpegEngine.kt` | Full production call-site enumeration remains open |

## Phase 0 acceptance checklist

- [x] Record repository baseline and branch isolation.
- [x] Identify native contracts, JNI, C++, CMake, workflows and primary legacy adapter.
- [x] Identify primary reverse, subtitle and image-sequence production consumers.
- [x] Complete repository-wide FFmpegKit import/execution/dependency/license/capability inventory.
- [x] Enumerate every loudness and indirect command-execution caller.
- [ ] Establish a green QA assemble, JVM unit-test and lint baseline.
- [ ] Record full four-ABI runtime/package/device evidence.

## Phase 1 — typed boundary

- [x] Existing typed request/result/job boundary and JNI job handles.
- [x] Existing Kotlin SAF input staging for supported operations and atomic file output publication.
- [ ] Add operation-specific request models and explicit image-sequence frame/audio descriptors.
- [ ] Add JNI methods and native dispatch for the four missing operations.
- [ ] Add continuous progress, operation time/resource budgets and terminal-state race tests.
- [ ] Add SAF output publication and operation-specific error mapping.

## Phase 2 — standalone FFmpeg runtime

- [x] Pinned FFmpeg C runtime build and per-ABI JNI integration workflow exist.
- [x] CMake links avutil, swresample, swscale, avcodec, avformat and avfilter when present.
- [x] Release CMake configuration now fails closed if the selected ABI's standalone runtime is absent.
- [ ] Verify the actual packaged runtime exposes the required reverse, subtitles/libass and loudnorm filters.
- [ ] Verify final APK/AAB ELF dependency closure, symbols, ABI placement and 16 KB alignment.
- [ ] Complete runtime load and real-operation smoke tests across supported ABIs/devices.

## Phase 3 — operation parity and retirement

| Operation | Native dispatcher | JNI/C++ | Production caller migration | Parity evidence |
|---|---|---|---|---|
| Reverse clip | Missing | Missing | Pending | Pending |
| Burn subtitles | Missing | Missing | Pending | Pending |
| Normalize loudness | Missing | Missing | Pending | Pending |
| Encode image sequence | Missing | Missing | Pending | Pending |

The nine existing operations also require the documented codec/container, SAF, cancellation, resource, output-atomicity and device parity gates. Do not remove FFmpegKit while any production caller still depends on it.

## Current CI evidence

The feature branch has dedicated Android QA and native ABI integration workflows. The latest observed runs were still queued/in progress when this ledger was written; no passing result is claimed here. See the branch's GitHub Actions history for the authoritative run state.

## Acceptance rule

Phases 0–3 are complete only when all mandatory checklist items above are supported by code, tests and successful CI/device evidence. A workflow trigger, compile-only result, enum value, documentation entry or fail-closed unsupported response does not count as operation parity.


## Phase 0 — completed FFmpegKit and legacy-call inventory (2026-12-20)

The repository search on the working branch found the following remaining FFmpegKit surface:

| Surface | Verified finding |
|---|---|
| Kotlin imports and execution | The only production Kotlin/Java import and execution adapter found is `app/src/main/java/com/directorx/editor/engine/FFmpegEngine.kt`. It imports `FFmpegKit`, `FFmpegKitConfig`, and `ReturnCode`; uses `executeAsync` and `executeWithArgumentsAsync`; and translates SAF URIs through `FFmpegKitConfig.getSafParameterForRead()`. |
| Runtime package | `app/build.gradle.kts` declares `third_party/ffmpeg-kit-next/ffmpeg-kit-next-9.0.2.aar` as an implementation dependency and `com.arthenica:smart-exception-java:0.2.1`. A SHA-256 verification task protects the vendored AAR. |
| Runtime license and shrinker | `app/build.gradle.kts` has a `com.arthenica` runtime-license policy; `app/src/test/java/com/directorx/editor/R8KeepRulesTest.kt` still requires the FFmpegKit class keep rule. These cannot be removed until the wrapper and its transitive classes are absent from the final app. |
| Capability metadata | `scripts/capability_registry.json` and generated `CapabilityRegistryGenerated.kt` still identify the dependency as “FFmpegKitNext / FFmpeg”. The license registry and source-offer metadata also retain the artifact. |
| Build and provenance tooling | `scripts/build_ffmpeg_kit_next.ps1`, `scripts/merge_ffmpeg_kit_next_9_aar.py`, `scripts/assemble_ffmpeg_native_runtime.py`, `scripts/promote_ffmpeg_kit_next_9_artifact.py`, and `scripts/verify_ffmpeg_promotion_provenance.py` retain FFmpegKitNext naming/source-harness assumptions. They require a coordinated standalone-runtime replacement, not a blind delete. |
| FFmpegKit command boundary | The adapter exposes command-string and argument-list execution plus image-sequence encode, WAV/PCM extraction, proxy creation, reverse, frame-rate normalization, PCM-to-M4A, subtitle burn/extraction, loudness normalization, trim and concat. |
| Loudness caller audit | Repository code search found the `normalizeLoudness` declaration in `FFmpegEngine.kt` but no direct `ffmpegEngine.normalizeLoudness` production call. Its indirect/raw-command use still must be ruled out before deleting the API. |
| Other identified consumers | Reverse: `VideoEngine.kt`; subtitle burn: `ExportDelegate.kt`; image-sequence encode: `UpscaleEngine.kt`, `InpaintingEngine.kt`, `StyleTransferEngine.kt`, and `FrameInterpolationEngine.kt`; concat: `MixedRenderComposer.kt`. |

**Important distinction:** the current FFmpeg native build workflow uses FFmpegKitNext as a source/build harness to produce FFmpeg C libraries, while the Android C++ JNI layer links the C libraries directly. The final app still includes the FFmpegKit AAR and the legacy Kotlin adapter. Therefore “native C API linked” does not yet mean “FFmpegKit removed from the app.”

The inventory is complete enough to define the retirement boundary. The runtime must be rebuilt and packaged as standalone FFmpeg shared libraries, the above metadata/provenance/license/keep-rule surfaces must be updated consistently, and the adapter must not be deleted until all production consumers have typed-native replacements.
