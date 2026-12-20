# Director X — audited engineering roadmap

**Production branch audited:** `Alpha`  
**Production commit audited:** `a891414875bff406466f3ee7baacb3db49ffd5fa`  
**Isolated Phase 4 branch:** `phase4/rust-control-plane-foundation`  
**Phase 4 commit audited:** `a1659052097ea5f1b41aa551d9008972abda36ed`  
**Audit date:** 2026-12-20  
**Status:** Roadmap documented; phases are acceptance-gated and not all implemented.

This is an implementation plan based on the repository tree, existing phase documents, Kotlin/JNI/C++ sources, Gradle/CMake configuration, database migrations, tests, workflows and production call-site search. It is not a claim that the planned work is complete.

## 1. Fixed product and architecture decisions

| Area | Decision | Engineering constraint |
|---|---|---|
| Database | Keep Room 3 + SQLite | No raw-SQLite replacement, second project database or destructive schema reset. |
| Media processing | Full native C++ replacement for FFmpegKit execution | Production operations use typed APIs and C++/FFmpeg C libraries; no permanent FFmpegKit fallback. |
| Kotlin compatibility | Redesign interfaces | Feature code uses typed requests/results, not FFmpeg command strings, JNI details or native pointers. |
| Media3 | Retain its current responsibilities | Continue existing preview/composition/export paths where appropriate; native processing is not a blanket Media3 replacement. |
| Native runtime | Pinned FFmpeg C shared libraries | Build/package required libraries per Android ABI; final app must not depend on FFmpegKit JNI wrapper. |
| Language ownership | Kotlin UI/platform, C++ media data plane, Rust control plane, Python AI orchestration | Explicit versioned boundaries; target architecture is not a claim of current integration. |
| Android compatibility | Minimum Android 12 (API 31); no maximum Android version | Set app minSdk to 31; do not declare maxSdkVersion. Keep compileSdk/targetSdk on the latest stable platform API and test forward compatibility. |\n| Production branch | Alpha | Experimental work stays isolated until acceptance and merge gates pass. |

## 2. Repository audit snapshot

### Verified foundations
- Typed native-media contracts exist in `NativeMediaContracts.kt`; JNI declarations are in `NativeMediaBridge.kt`; C++ implementation is `app/src/main/cpp/jni/native_media_bridge.cpp`.
- CMake targets C++20 and links six FFmpeg C components when runtime libraries and headers are present: avutil, swresample, swscale, avcodec, avformat and avfilter.
- Android SAF staging and output publication helpers exist in `NativeMediaOperations.kt`.
- Native dispatcher currently admits nine operations: PROBE, STREAM_COPY_TRIM, EXTRACT_SUBTITLES, CONCATENATE, EXTRACT_AUDIO_WAV, EXTRACT_AUDIO_PCM_S16LE, ENCODE_PCM_M4A, CREATE_EDITING_PROXY and NORMALIZE_FRAME_RATE.
- The Kotlin enum also lists four operations not implemented by that dispatcher: REVERSE_CLIP, BURN_SUBTITLES, NORMALIZE_LOUDNESS and ENCODE_IMAGE_SEQUENCE.
- `FFmpegEngine.kt` still imports and executes FFmpegKit. Legacy functions include reverse, subtitle burn-in, loudness normalization and image-sequence encoding.
- Image-sequence production callers include UpscaleEngine, InpaintingEngine, StyleTransferEngine and FrameInterpolationEngine. Reverse is called by VideoEngine; subtitle burn-in is called by ExportDelegate. Loudness callers must be fully enumerated during migration.
- FFmpegKit AAR/dependency, build/promotion scripts, lock/provenance records, capability registry references, licence notice code, strings and tests remain and require a reference-by-reference retirement audit.
- Room database is already Room-managed SQLite. `ProjectDatabase.kt` is schema version 11 with exported schemas/migrations; AppModule constructs it using Room.databaseBuilder and AndroidSQLiteDriver. Database identity/recovery and migration tests exist.

### CI evidence at audit time
- Alpha commit a891414 corrected QA Gradle task names. In workflow run [50589069835](https://github.com/AssayFluxIndia/Director-X/actions/runs/50589069835), QA assemble completed successfully, but `:app:testQaUnitTest` failed: 42 of 2,009 tests failed. Android lint was skipped. The CI task-name correction fixed task discovery, not the failing tests; the full workflow is not accepted.
- Phase 4 commit a165905 failed at `cargo fmt --all -- --check`. Clippy and Rust tests were skipped. The observed failure is formatting; it is not evidence that Rust compilation, lint or tests pass.
- Android QA assemble does not prove all FFmpeg ABIs were built, packaged, loaded and exercised.

### Audit limitation
This is a repository/code audit, not complete device-lab certification. New call sites discovered during implementation must be added to the migration ledger. A phase is accepted only with recorded CI, ABI, instrumentation, parity, device and legal evidence.

## 3. Phase register

| Phase | Scope | Current state |
|---|---|---|
| 0 | Baseline, inventory and safety rails | Partially established; close the inventory and baseline evidence |
| 1 | Native architecture and typed Kotlin/JNI/C++ boundary | Foundation implemented; hardening remains |
| 2 | Pinned FFmpeg native runtime and supply chain | Build pipeline implemented; full ABI/runtime evidence pending |
| 3 | Native operation parity and FFmpegKit retirement | Incomplete; critical path |
| 4 | Rust control plane and job supervision | Initial isolated foundation; CI currently fails formatting |
| 5 | Python AI orchestration | Target architecture only; not integrated |
| 6 | Unified edit-plan, timeline and render orchestration | Target architecture; incremental integration |
| 7 | Reliability, performance and device qualification | Existing tests/policies; qualification incomplete |
| 8 | Production hardening and release | Not accepted |

A phase remains incomplete until all mandatory exit conditions are met. Documentation, enum values, stubs or successful compilation alone do not constitute completion.

## 4. Detailed phases

### Phase 0 — Baseline, inventory and safety rails
**Implement/improve**
1. Create a reproducible inventory of FFmpegKit imports/invocations, wrappers, command builders, tests, dependencies, capability entries, licence notices and CI scripts.
2. Map every media operation from production caller -> typed contract -> Android adapter -> JNI -> C++ -> FFmpeg component -> tests.
3. Add a guard preventing new production FFmpegKit imports except explicitly approved migration tooling/tests.
4. Record Gradle variants, min API, NDK/CMake versions, ABI list, native provenance and required headers.
5. Establish baseline unit, instrumentation, native build, lint, supply-chain and licence checks.
6. Maintain a migration ledger with caller, replacement, parity evidence, fallback status and removal evidence.
**Exit:** inventory is reproducible, every known caller has an owner, Alpha QA build/unit/lint are green, and native build/supply-chain baseline is recorded.

### Phase 1 — Native architecture and typed Kotlin/JNI/C++ boundary
**Existing basis:** `docs/native-media/PHASE-1-ARCHITECTURE.md`, NativeMediaContracts, NativeMediaBridge, NativeMediaEngineImpl and CMake.
**Implement/improve**
1. Replace overly generic options with operation-specific typed request/result models. Add an explicit image-sequence descriptor rather than an implicit path pattern.
2. Validate all safety-critical fields in Kotlin and repeat validation in C++: duration, dimensions, frame rate, sample rate, channels, LUFS/true peak, image sequence, source count, codec compatibility and output limits.
3. Define stable errors: invalid input, permission denied, unsupported format/codec, runtime unavailable, I/O, out-of-space, cancellation, timeout, resource exhaustion and internal failure.
4. Define job states, terminal immutability, idempotent cancellation, handle ownership, callback detachment and safe release.
5. Keep Android URI grants in Kotlin. Stage non-seekable SAF inputs where necessary; use duplicated descriptors/custom AVIO with explicit ownership. Never treat a Content URI string as a filesystem path.
6. Require same-directory temporary output, validation/probe and atomic publication; preserve an existing destination on failure.
7. Define callback threading/backpressure; never block UI.
8. Version JNI/native ABI; no native pointers or C++ objects in feature-facing contracts.
**Tests:** invalid combinations, SAF/non-seekable providers, JNI load per ABI, job lifecycle, cancellation races, concurrency and output atomicity.
**Exit:** every admitted operation has ownership/error semantics; unsupported operations fail closed; contract and lifecycle tests pass.

### Phase 2 — Pinned FFmpeg native runtime and supply chain
**Existing basis:** `docs/native-media/PHASE-2-NATIVE-BUILD.md`, `ffmpeg-native-build-9.0.2.yml`, runtime packaging scripts and native lock.
**Implement/improve**
1. Pin source commit/archive hash, patch hashes, compiler/NDK, configuration and component versions in deterministic provenance.
2. Build required C libraries for arm64-v8a, armeabi-v7a, x86 and x86_64; validate baseline ARMv7 even if NEON is packaged.
3. Verify ELF class/machine, symbols, dependency closure, 16 KB page alignment and ABI placement.
4. Validate every header used by implementation, including libavfilter headers for filter operations.
5. Make packaging deterministic; record hashes; exclude FFmpegKit Java classes and `libffmpegkit.so`.
6. Inspect actual APK/AAB contents, not just intermediate ZIP.
7. Run native load/build-info and real-operation smoke tests on each supported ABI/device where feasible.
8. Distinguish temporary AAR build transport from the final app runtime.
**Migration rule:** do not remove source recipes/lock/provenance until it is proven which inputs remain needed to build standalone C libraries. Retain legally required FFmpeg source offers/notices.
**Exit:** target ABI builds and package checks pass; only intended C libraries ship; app/device smoke tests execute a real operation; provenance/legal review is recorded.

### Phase 3 — Native operation parity and FFmpegKit retirement
**Status:** incomplete; see `docs/native-media/PHASE-3-NATIVE-OPERATIONS.md`.
**A. Harden existing operations:** PROBE, STREAM_COPY_TRIM, EXTRACT_SUBTITLES, CONCATENATE, EXTRACT_AUDIO_WAV, EXTRACT_AUDIO_PCM_S16LE, ENCODE_PCM_M4A, CREATE_EDITING_PROXY and NORMALIZE_FRAME_RATE. Complete codec/container coverage, timestamps, metadata, cancellation, concurrency, SAF, errors, atomic output and device tests. Proxy/frame-rate transcode is an initial implementation, not universal codec parity.

**B. Implement four missing native operations**
1. **REVERSE_CLIP:** decode selected trim interval; reverse frames using bounded windows rather than unbounded full-clip buffering; reverse audio when present; re-encode/mux with monotonic timestamps; define absent-audio behavior; preserve rotation/color policy; cancellation/progress/temp output/atomic publish. Test short and long clips, audio/no audio, VFR, portrait, trim boundaries and cancellation.
2. **BURN_SUBTITLES:** confirm libavfilter/libass support in actual pinned build; define ASS/SRT input, text encoding and font policy; stage subtitle safely and never interpolate untrusted paths into filter expressions; decode/filter/re-encode video and preserve/re-encode audio by policy; define HDR/SDR and color metadata behavior. Test Unicode, escaping, fonts, timing, malformed input, HDR, audio and duration.
3. **NORMALIZE_LOUDNESS:** implement defined EBU R128/loudnorm-equivalent analysis and processing with explicit integrated LUFS, true peak and LRA targets; decide/document two-pass vs single-pass; stream-copy video only when safe; handle stream selection/channel layouts/sample formats. Test silence, clipping, mono/stereo/multichannel, short clips and measured output tolerances.
4. **ENCODE_IMAGE_SEQUENCE:** replace implicit `framePattern` with validated directory/pattern, frame range, fps, dimensions/format, missing-frame policy and optional audio source/offset; reject traversal/unexpected files; bound frame loading; encode/mux and define duration/audio-sync behavior. Test gaps, range boundaries, mixed dimensions, alpha, audio offset and large sequences.

**C. Migrate every production caller**
- VideoEngine reverse flow -> typed native request/result.
- ExportDelegate subtitle burn-in -> typed native request/result.
- UpscaleEngine, InpaintingEngine, StyleTransferEngine and FrameInterpolationEngine image-sequence paths -> typed native request/result.
- Enumerate and migrate every loudness caller and indirect wrapper/command-string consumer.
- Replace Boolean-only results where needed with typed metadata/failure results.
- Feature modules must not know FFmpeg filter strings, JNI handles or native paths.

**D. Retire FFmpegKit after parity only**
Search repository again, then remove only proven wrapper-only references: FFmpegKit imports/execution in FFmpegEngine, AAR/application dependency, wrapper-only Gradle tasks, R8 rules, tests, capability entries, promotion scripts, licence notice code and strings. Remove AAR/lock records only if no longer required for standalone native build. Retain FFmpeg licences/source offers and other obligations.
**Acceptance:** four real native implementations (no success stubs); every production caller migrated; no production FFmpegKit import/execution/fallback; parity tests pass; SAF/cancellation/concurrency/memory/output-safety tests pass; all ABI and Android instrumentation tests pass; licence/supply-chain review complete.

### Phase 4 — Rust control plane and job supervision
**Existing basis:** isolated branch `phase4/rust-control-plane-foundation`, Rust crate/header/RFC/workflow. Current CI failed formatting; Clippy/tests did not run.
**Implement**
1. Fix formatting and pass Clippy with warnings denied, unit tests and header/ABI consistency checks.
2. Replace string path/URI request fields with versioned capability-backed descriptors; a path is not authorization.
3. Add bounded worker admission, queue limits, memory/output/time budgets, deadlines and overload responses.
4. Define Rust -> C++ executor ABI: operation, opaque context, cancellation, progress, error mapping and output ownership.
5. Propagate cancellation supervisor -> C++ -> FFmpeg interrupt; define queued/running/committing behavior.
6. Prevent release/use-after-free races; add concurrency and fuzz/property tests.
7. Add deterministic shutdown and orphan-job policy; durable journal/recovery only after in-memory lifecycle stabilizes.
8. Integrate JNI adapter and Hilt-managed lifecycle after ABI tests.
9. Build Rust for every app ABI and inspect final package symbols.
**Boundary:** Rust validates/supervises; C++ owns media buffers and codec execution. No Rust Vec/String/pointer or C++ object crosses into Kotlin.
**Exit:** format/lint/tests/fuzz/ABI/Android integration/cancellation and all ABI package checks pass; Rust demonstrably supervises real C++ jobs.

### Phase 5 — Python AI orchestration
**Detailed specification:** [PHASE-5-PYTHON-AI-ORCHESTRATION.md](PHASE-5-PYTHON-AI-ORCHESTRATION.md).  
**Status:** target only.
**Implement**
1. Versioned structured AI requests and edit plans; never execute generated Python, shell or FFmpeg commands.
2. Python owns model selection, AI workflow/inference orchestration and conversion of user intent into constrained edit plans.
3. Use replaceable inference adapters (e.g. ONNX Runtime/platform delegate where supported).
4. Validate every AI plan against Kotlin/Rust-owned schema before execution.
5. Keep AI off UI thread and away from Room entities, Android permissions and native media pointers.
6. Define model availability, budgets, cancellation, timeouts, consent, offline behavior and graceful fallback.
7. Choose Android packaging strategy (embedded runtime, isolated service/process or optional remote service) only after measuring app size, ABI coverage, memory and licence impact.
8. Version model/prompt metadata and privacy boundaries; no silent media upload.
**Exit:** protocol tested; malformed plans rejected; core editing works with AI disabled; privacy, memory and offline behavior verified.

### Phase 6 — Unified edit-plan, timeline and render orchestration
**Detailed specification:** [PHASE-6-UNIFIED-EDIT-PLAN-TIMELINE-RENDER.md](PHASE-6-UNIFIED-EDIT-PLAN-TIMELINE-RENDER.md).  
**Status:** target integration; reuse existing timeline/Media3/export paths where appropriate.
**Implement**
1. Define one versioned edit-plan/timeline representation independent of UI and backend.
2. Map UI actions and AI plans into the same validated model.
3. Keep Room 3 + SQLite authoritative for project metadata; never persist native pointers or decoded frame buffers.
4. Define execution planning across Media3 preview/composition, C++ specialist operations, AI frame processing and export stages.
5. Make dependencies, intermediates, cache keys, invalidation and cleanup deterministic.
6. Align preview/final render for trim, fps, transforms, audio, subtitle timing, color/HDR and ordering.
7. Add resumable checkpoints only for validated committed stage outputs.
8. Version edit-plan schema and test upgrades; never silently invalidate projects.
9. Define project portability, missing-media relink and archive/import compatibility.
**Exit:** projects create/save/reopen/preview/render/export through one plan without project data loss or preview/export mismatch.

### Phase 7 — Reliability, performance and device qualification
**Status:** existing policy/tests are a base; qualification incomplete.
**Implement**
1. Define API/device/ABI matrix: Android 12/API 31 minimum, latest stable Android API 37, arm64 primary, ARMv7 where supported, and x86_64 emulator. Do not cap maxSdk; include newer platform compatibility testing as releases appear.
2. Measure peak memory for reverse, subtitles, image sequences, upscale, inpainting, style transfer, interpolation and multi-stage export.
3. Test bounded queues, backpressure, thermal scheduling and concurrent cancellation.
4. Test low storage, revoked permissions, provider disconnect, process death, backgrounding, rotation and interrupted export.
5. Set measurable budgets for probe/import, preview seek/start, export throughput, memory, battery/thermal and package size.
6. Expand media corpus: VFR, rotation, HDR/HLG, HEVC, unusual channel layouts, damaged files, long GOP and malformed metadata.
7. Use golden outputs with documented tolerances where codec versions prevent bit-exact comparisons.
8. Run full Android instrumentation/regression after media scheduling, persistence or lifecycle changes.
**Exit:** budgets met on named devices; recovery/cancel/failure tests pass; critical regressions resolved; support matrix and limitations published.

### Phase 8 — Production hardening and release
**Status:** not accepted.
**Implement**
1. Release signing, reproducible inputs, artifact provenance and checksums.
2. Verify APK/AAB native contents, ABI filters, 16 KB alignment, Play requirements and min API.
3. Complete FFmpeg and retained dependency licence/attribution/source-offer review.
4. Complete privacy/data-safety declarations for local media, AI, telemetry, backup and user-controlled deletion/export.
5. Release smoke tests, upgrade tests from supported Room schema versions, and rollback/recovery.
6. Closed testing, crash/ANR monitoring, staged rollout and rollback criteria.
7. Freeze release candidate only with CI, ABI, instrumentation, security, licence and device evidence attached.
**Exit:** signed artifact passes Play preflight/device smoke; legal/privacy review complete; upgrade and rollback verified; evidence archived.

## 5. Migration matrix

| Current component | Target action | Phase | Guardrail |
|---|---|---:|---|
| Room 3 / SQLite / ProjectDatabase v11 | Retain; extend migrations only when required | 0, 6, 8 | No engine replacement or schema reset |
| NativeMediaContracts.kt | Typed per-operation request/results and validation | 1, 3 | Version contract; no raw commands |
| NativeMediaBridge.kt / JNI | Extend stable API; Rust adapter later | 1, 3, 4 | No pointers exposed to feature code |
| NativeMediaOperations.kt | Retain SAF staging/atomic output; harden | 1, 3 | Never publish partial output |
| native_media_bridge.cpp | Implement missing operations and harden dispatcher | 3 | RAII, bounded memory, cancellation |
| CMake / FFmpeg runtime | Verify headers, filters, libraries and ABIs | 2, 3 | Pinned provenance |
| FFmpegEngine.kt | Migrate remaining callers; retire wrapper execution | 3 | Only after parity |
| Upscale/Inpainting/StyleTransfer/FrameInterpolation | Typed image-sequence encoding | 3 | Preserve fps/audio/dimensions/cancellation |
| VideoEngine.kt | Typed reverse operation | 3 | Preserve trim/audio/timestamps |
| ExportDelegate.kt | Typed subtitle burn-in | 3 | Preserve timing/fonts/color policy |
| Licence strings/tests/capability registry | Remove wrapper-only entries, retain FFmpeg notices | 3, 8 | Legal review |
| Rust control plane | Complete isolated crate then integrate | 4 | No Alpha merge before gates |
| Python AI runtime | Optional constrained orchestration | 5 | No arbitrary command execution |
| Timeline/Media3/export | Integrate through shared edit plan | 6 | Preserve working paths/projects |

## 6. Cross-phase rules
1. No fake completion: enum values, stubs, docs, compile success or one green test do not prove parity.
2. No hidden fallback: unsupported work fails explicitly. Temporary compatibility fallback must be visible and removed before Phase 3 acceptance.
3. No premature deletion: remove dependencies/notices only after repository-wide reference audit and replacement tests.
4. No unsafe output publication: temporary output, validation and atomic commit are mandatory.
5. No unbounded memory: stream or use bounded windows/pools and enforce resource budgets.
6. No unversioned cross-language protocol: Kotlin/Rust/C++/Python boundaries require schema/ABI versions and stable errors.
7. No experimental production merge before phase gates.
8. Room 3 + SQLite remains authoritative for project persistence.
9. Tests prove behavior using real fixtures, metadata/playability checks, audio measurements, cancellation and failure cases.
10. Every phase completion links commit, CI, ABI matrix, instrumentation, parity evidence and approved limitations.

## 7. Immediate execution order
1. Close Phase 0 inventory and confirm Alpha QA unit tests/lint.
2. Fix Phase 4 formatting on its isolated branch; then run Clippy/tests. Do not integrate yet.
3. Finish Phase 2 ABI/runtime verification and reproducible runtime installation.
4. Execute Phase 3 one operation at a time: close contract gaps, implement real native vertical slice, test parity, then migrate its callers.
5. Run final FFmpegKit reference audit and retire wrapper-only artifacts after Phase 3 acceptance.
6. Resume Phase 4 C++ executor/JNI integration against stable native contracts.
7. Start Phases 5/6 with versioned schemas and explicit runtime decisions.
8. Complete Phase 7 qualification before Phase 8 release sign-off.

## 8. Definition of done
A phase is complete only when all phase work is merged to the intended branch, required automated checks are green, relevant device/instrumentation checks pass, no blocker is hidden by skipped jobs, compatibility/migration is tested, documentation matches implementation, and evidence is linked.

**Platform support policy:** Minimum Android 12 (API 31); no maximum Android version is declared. At this audit date, Android 17/API 37 is the latest stable platform; Android 18 is in beta and is not the production target. Keep compileSdk/targetSdk at 37 until the next platform becomes stable, then assess and upgrade deliberately.\n\n**Overall audit conclusion:** Director X has a real Kotlin/JNI/C++ native-media foundation and a substantial FFmpeg C-runtime build pipeline. It is not yet a completed FFmpegKit replacement. Phase 3 is the critical unfinished migration; Phase 4 is early isolated groundwork; Phases 5–8 are target work, not implemented claims.
