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
- [ ] Complete repository-wide FFmpegKit import/execution/dependency/license/capability inventory.
- [ ] Enumerate every loudness and indirect command-execution caller.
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
