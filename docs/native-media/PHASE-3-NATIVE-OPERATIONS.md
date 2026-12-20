# Phase 3 native operations — implementation status

## Implemented native vertical slices

- CMake links the six pinned FFmpeg C libraries when the per-ABI standalone runtime and configured headers are installed.
- libavformat probing supports app-accessible file paths and seekable SAF document descriptors using a duplicated descriptor and custom AVIO callbacks. Kotlin retains ownership of its original descriptor.
- A native libavformat stream-copy trim primitive accepts local paths, copies supported stream codec parameters, seeks backward to a keyframe, retains video preroll, adjusts timestamps, writes a remuxed output, and supports FFmpeg interrupt-based cancellation.
- `NativeMediaOperations.streamCopyTrim` stages SAF sources (including non-seekable providers) into app-private cache, writes to a same-directory temporary output, validates the result and output size, then atomically renames the output. Failed operations preserve an existing destination.
- `FFmpegEngine.streamCopyTrim` prefers the native trim path when the standalone C runtime is linked; FFmpegKit remains a compatibility fallback while the rest of the operation set is incomplete.
- Native job handles use shared ownership so releasing the registry handle does not invalidate an in-flight native operation.
- JNI result payloads use valid JSON string escaping.
- `NativeMediaEngineImpl` exposes typed jobs for PROBE, STREAM_COPY_TRIM, EXTRACT_SUBTITLES, CONCATENATE, EXTRACT_AUDIO_WAV, EXTRACT_AUDIO_PCM_S16LE, ENCODE_PCM_M4A, CREATE_EDITING_PROXY, and NORMALIZE_FRAME_RATE, executes work off the main thread, and releases native handles deterministically. Trim/transcode/encode results are re-probed where applicable to return verified stream metadata.
- Native subtitle-track extraction remuxes a selected subtitle stream (or the best available subtitle stream) through libavformat, preserves stream codec parameters and timestamps, rejects empty output, and uses same-directory temporary output plus atomic destination publication.
- Native concatenation remuxes two or more compatible inputs without decoding, validates stream counts and codec parameters (including profile, extradata and channel layout), offsets packet timestamps, supports cancellation, and publishes output atomically.
- Native audio extraction decodes and resamples the first audio stream to PCM S16LE, with either a WAV container or raw `.s16le` output, explicit sample-rate/channel validation, cancellation, and atomic output publication.
- Native proxy/frame-rate transcode decodes video, scales to an optional target height, converts to a constant target frame rate by dropping/duplicating frames, and encodes an MPEG-4 Part 2 intermediate while stream-copying compatible audio tracks. It is an initial native implementation, not yet parity-accepted for all source codecs or audio layouts.
- Typed job events now report operation start and terminal completion. Fine-grained in-flight progress is not yet available from the native operations.
- A separate Android API 35 emulator workflow, `.github/workflows/native-media-phase3-device-validation.yml`, installs the preserved x86_64 FFmpeg runtime and runs focused native bridge/operation instrumentation tests, the QA unit suite, and the full QA connected instrumentation suite. The focused native test run passed in run [50576060182](https://github.com/AssayFluxIndia/Director-X/actions/runs/50576060182); the expanded full-suite steps are enabled for subsequent runs.

## Not yet complete

The typed `NativeMediaEngine.submit` implementation currently supports **PROBE, STREAM_COPY_TRIM, EXTRACT_SUBTITLES, CONCATENATE, EXTRACT_AUDIO_WAV, EXTRACT_AUDIO_PCM_S16LE, ENCODE_PCM_M4A, CREATE_EDITING_PROXY, and NORMALIZE_FRAME_RATE**. These newly added operations still require passing Android runtime tests and parity checks before they can be considered production-ready. Other operation enum values remain explicitly unsupported. Start/completion progress events are emitted, but fine-grained progress is not yet implemented. The focused native bridge/operation instrumentation gate passed on an Android API 35 emulator in workflow run [50576060182](https://github.com/AssayFluxIndia/Director-X/actions/runs/50576060182). This validates the focused test classes only; it does not establish full operation parity.

The following operations remain unsupported in the native engine and must not be routed to FFmpegKit implicitly:

- Reverse video/audio
- Subtitle burn-in
- Loudness normalization
- Image-sequence encoding with audio

Progress events currently report start and terminal completion only; in-flight native progress is not yet implemented. Native SAF staging exists for trim, subtitle extraction, audio extraction, concatenation, and video transcode; probing supports seekable descriptor-backed sources only. SAF output destinations are not yet supported by the typed operation dispatcher. Remaining editing consumers still call the FFmpegKit-backed `FFmpegEngine` for reverse rendering and AI image-sequence encoding; FFmpegKit remains packaged. The migrated native paths above must pass Android parity tests before the AAR can be removed.

## Latest validation snapshot

- Four-ABI JNI compile/link and 16 KB ELF LOAD alignment passed for armeabi-v7a (NEON runtime), arm64-v8a, x86, and x86_64 using the preserved FFmpeg runtime artifacts. Validation run: [50576067335](https://github.com/AssayFluxIndia/Director-X/actions/runs/50576067335).
- Android API 35 focused native instrumentation validation passed: [50576060182](https://github.com/AssayFluxIndia/Director-X/actions/runs/50576060182). The expanded full QA unit + connected instrumentation suite has been added to the workflow and will be evaluated on the next run.
- Feature consumers now route subtitle sidecar extraction, noise-reduction PCM decode/M4A encode, proxy fallback transcode, CFR normalization, and mixed-render concatenation through the native C++ operations. The proxy fallback preserves the existing AVC/HEVC source-codec allowlist; native progress currently reports stage boundaries rather than in-flight frame progress.
- Native runtime loading is guarded so devices without the packaged C runtime report a typed unavailable result instead of crashing class initialization. The operation implementations and consumer migrations are not production-accepted until the Android runtime tests and parity checks pass.

## Phase 3 acceptance gates

- Build and publish the standalone runtime for all four app ABIs, with the ARMv7 NEON build handled by the correct suffixed library names.
- Compile the JNI library against the actual packaged FFmpeg headers and libraries for every ABI.
- Implement every operation above with explicit input validation, cancellation, safe temporary-output handling, and operation-specific error results.
- Add operation-specific instrumentation tests and compare outputs against the current FFmpegKit behavior using deterministic fixtures and media metadata checks.
- Verify SAF file and descriptor handling, cancellation, concurrent jobs, output cleanup, and existing-destination preservation on Android.
- Run the full Android unit and instrumentation test suites.
- Review the native dependency/license inventory and restore required source-offer, license, and notice materials before removing the wrapper dependency.
- Remove FFmpegKit only after no production source or packaged dependency references remain and all native acceptance gates pass.

## Phase 4 entry gate

Feature-consumer migration is being performed alongside Phase 3 parity work for operations whose native replacements already exist. The remaining Phase 4 entry gate still requires all Phase 3 acceptance gates to pass. Media3 remains responsible for final composition/export, and Room 3 + SQLite remains unchanged.


## Target architecture alignment (added 2026-12-20)

Phase 3 is aligned with the Director X multi-language target architecture documented in [DIRECTOR-X-MULTI-LANGUAGE-ARCHITECTURE.md](../architecture/DIRECTOR-X-MULTI-LANGUAGE-ARCHITECTURE.md):

- Kotlin remains the Android UI/UX and platform-permission layer. Feature code should consume typed media contracts rather than construct FFmpeg commands.
- C++ remains the media data plane: decoding, encoding, frame/audio processing, and native buffer ownership.
- Rust is the planned security/control plane for request validation, resource budgets, job supervision, cancellation and recovery. Rust is not yet implemented by this Phase 3 work.
- Python is the planned AI orchestration layer. AI proposals must be serialized as bounded, versioned edit plans and validated before C++ execution. Python is not yet integrated by this Phase 3 work.
- C++ and Rust jointly provide the reliability foundation: C++ uses RAII, bounded pools and atomic output publication; Rust will enforce quotas and supervise jobs. Process isolation is required for stronger containment of native crashes; Rust alone cannot make C++ crash-proof.
- Room 3 + SQLite is unchanged.

This architecture does not change Phase 3's acceptance criteria. Reverse, subtitle burn-in, loudness normalization and image-sequence operations still require implementation and parity validation. FFmpegKit must not be removed until all production call sites are migrated and the dependency/license audit passes.
