# Phase 0–3 execution ledger

**Target:** `Alpha`  
**Working branch:** `Alpha`  
**Baseline:** `cada9c8fe674a5f1746766f273fe5f647fe52d55`  
**Status:** Phase 0 inventory tooling committed on Alpha; Android baseline acceptance remains pending. This ledger records verified implementation and evidence.

## Phase 0 — Alpha baseline and safety rails

- [x] Establish Alpha as the production baseline and record the exact revision.
- [x] Add deterministic repository/build/native inventory in scripts/phase0_audit.py.
- [x] Inventory declared native operations against dispatcher coverage.
- [x] Inventory Kotlin JNI declarations against C++ JNI implementations.
- [x] Inventory production reverse, subtitle-burn, image-sequence and loudness call sites.
- [x] Inventory FFmpegKit references across repository text files and identify the sole approved legacy adapter.
- [x] Harden the FFmpegKit production-source guard and add focused unit tests (execution pending).
- [x] Wire the guard into the Android check lifecycle.
- [x] Add a Gradle task to generate JSON and Markdown Phase 0 reports.
- [ ] Run and archive Alpha QA assemble, JVM unit tests and lint. No GitHub Actions workflows are configured; this requires a local Gradle run.
- [ ] Archive successful QA output; historical evidence of 42 failures in 2,009 tests is not a passing baseline.

Phase 0 inventory implementation is complete. Phase 0 acceptance remains pending until Android QA, JVM tests and lint pass. Four-ABI runtime/device evidence remains a Phase 2/3 acceptance item and is not inferred from build configuration.

## Phase 1 — typed boundary

- [x] Existing typed request/result/job boundary and JNI job handles.
- [x] Existing Kotlin SAF input staging for supported operations and atomic file output publication.
- [x] Add operation-specific request models and explicit image-sequence frame/audio descriptors.
- [ ] Add JNI methods and native dispatch for the four missing operations.
- [x] Add execution timeout policy, conservative single-heavy-job admission, job state events and terminal-state race tests.
- [ ] Add native in-flight progress callbacks; only queued/running/terminal state plus start/completion progress are currently emitted.
- [ ] Add SAF output publication for destination Content URIs and complete operation-specific error mapping.

Phase 1 now has operation-specific request types, validated image-sequence frame/audio descriptors, a 30-minute default execution timeout (configurable from 1 second to 1 hour), a single-heavy-operation admission gate, explicit lifecycle state transitions and concurrency race tests. The JNI/native implementation remains fail-closed for operations not implemented in Phase 3. Native in-flight progress callbacks and SAF Content URI output publication remain open. Device/emulator instrumentation execution remains unverified on this branch.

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

Alpha currently contains no GitHub Actions workflow files and its latest audited commit has no check runs. Do not claim a passing CI result. Historical QA evidence referenced by the roadmap recorded 42 failing tests out of 2,009; obtain a fresh local Gradle result before accepting the baseline.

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
