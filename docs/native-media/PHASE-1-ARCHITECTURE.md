# Director X Native Media Engine — Phase 1 Architecture

**Status:** Phase 1 implementation baseline  
**Application package:** `com.directorx.editor`  
**Native library:** `libdirectorx_media.so`  
**Language boundary:** Kotlin/JNI/C++20  
**Database decision:** Room 3 + SQLite remains unchanged  
**Composition decision:** Media3 remains responsible for its existing preview and final composition/export work.

## 1. Purpose and scope

Phase 1 establishes the application/native boundary, operation contracts, job lifecycle model, JNI naming, native build target and architecture rules. It does not implement media decoding, encoding, filtering, muxing or FFmpeg integration.

The native library currently reports `ffmpeg=not-linked`. This is intentional. Phase 2 will add pinned FFmpeg source builds and shared-library linking; Phase 3 will implement actual operations.

## 2. Layer responsibilities

1. **Feature/UI layer (Kotlin):** builds typed requests, observes job events, presents progress and handles user cancellation.
2. **NativeMediaEngine contract (Kotlin):** stable feature-facing submission abstraction. Feature code must not construct FFmpeg command strings or depend on JNI details.
3. **Android I/O adapter (Kotlin, Phase 2/3):** validates URI grants and opens file descriptors through ContentResolver.
4. **JNI bridge:** validates handles and transfers primitive/serialized request data. It must not own UI state or Room objects.
5. **C++ media engine:** owns native job state, FFmpeg contexts, decoder/encoder/filter/muxer lifetimes and native worker threads.
6. **FFmpeg libraries:** linked as pinned shared libraries in Phase 2, not as an AAR wrapper.
7. **Media3:** remains an independent Android composition path. Native FFmpeg operations produce intermediates or perform specialist processing; they do not silently replace Media3.

## 3. Kotlin contract

The initial contract lives in `NativeMediaContracts.kt`.

### Operation identifiers

- Probe
- Create editing proxy
- Reverse clip
- Normalize frame rate
- Extract WAV
- Extract PCM S16LE
- Encode PCM to M4A
- Burn subtitles
- Extract subtitles
- Normalize loudness
- Stream-copy trim
- Concatenate
- Encode image sequence

These identifiers are application-level operations, not a promise that every operation is implemented yet. Implementations must reject unsupported operations with a stable typed failure.

### Media locations

A source or destination is either an app-accessible file path or a SAF Content URI. A URI string is not a filesystem path and must never be passed to FFmpeg as if it were one.

The Android adapter owns URI permission checks and descriptor opening. The native layer receives a duplicated descriptor or a native I/O adapter backed by a descriptor. The native layer must not persist Android URI grants or access Room.

### Request validation

The Kotlin contract validates basic ranges before submission. Native code must repeat all safety-critical validation because JNI is a trust boundary. Validation includes trim ranges, frame rates, sample rates, channel counts, playback speed, source count and destination requirements for each operation.

### Job lifecycle

A job has a monotonically assigned process-local ID and a single terminal state:

- Created
- Queued
- Running
- Cancelling
- Succeeded
- Failed
- Cancelled

Terminal states are immutable. Cancel is idempotent. Release is allowed only after native work has stopped and callbacks have been detached. A released ID is invalid and must never be reused during the process lifetime.

Progress is monotonic where the operation can determine a duration. Unknown-duration operations may report indeterminate progress. Progress callbacks must not retain an Activity, View, Fragment or screen-scoped object.

## 4. JNI contract and ownership

The Phase 1 bridge exposes:

- `nativeBuildInfo()`
- `nativeCreateJob()`
- `nativeCancelJob(jobId)`
- `nativeReleaseJob(jobId)`

The C++ job registry is protected by a mutex. Cancellation state is atomic. A native job handle is an opaque identifier, never a pointer exposed to Kotlin.

Future JNI entry points must:
- Catch all C++ exceptions before crossing JNI.
- Validate IDs and request fields.
- Avoid holding the registry mutex while doing media work or invoking Kotlin callbacks.
- Attach native worker threads to the JVM only when required and detach them before exit.
- Use global references only for bounded callback lifetimes, deleting them at terminal completion/cancellation.
- Never invoke callbacks while holding internal engine locks.
- Avoid copying complete video frames across JNI. Frame processing stays native or uses Android hardware surfaces.
- Return stable application error codes rather than raw FFmpeg log strings.

## 5. SAF and file-descriptor policy

For Content URIs, Kotlin must:
1. Confirm the required read/write grant is present.
2. Open a `ParcelFileDescriptor` with the appropriate mode.
3. Pass a duplicated descriptor to native code.
4. Keep the original descriptor alive until native ownership is established.
5. Close Kotlin-owned descriptors in `finally` blocks.

Native code must close only descriptors it owns. For seekable formats, the native I/O adapter must implement seek semantics. If a provider cannot supply a seekable descriptor, the adapter may stage data into app-private cache and must clean it up on success, failure and cancellation. Output URI truncation/creation behavior must be explicit; never overwrite a user document without an explicit request.

## 6. Threading, memory and cancellation

- No decode/encode work runs on the Android main thread.
- Each job owns its FFmpeg contexts and scratch buffers.
- Concurrency is bounded by an engine-level scheduler; the initial default should be conservative (one heavy transcode at a time) until device benchmarks justify more.
- Cancellation must reach blocking demux/decode operations through an interrupt callback and be checked in frame/filter/encode loops.
- Native memory is released on every terminal path, including JNI exceptions and process shutdown.
- Large frame buffers are not accumulated without a configured bound.
- Kotlin coroutine cancellation must request native cancellation and await native teardown before releasing the job handle.

## 7. Error model

The Kotlin-facing failure has:
- Stable code (for example `INVALID_INPUT`, `UNSUPPORTED_OPERATION`, `PERMISSION_DENIED`, `CODEC_UNAVAILABLE`, `OUT_OF_MEMORY`, `CANCELLED`, `IO_ERROR`, `NATIVE_FAILURE`).
- Safe user-facing message.
- Recoverability flag.

Detailed FFmpeg diagnostics belong in bounded internal logs with paths and personally identifying URI data redacted. Raw native exception text must not be shown directly to users.

## 8. Codec and licensing policy

The previous integration used an LGPL-oriented FFmpegKitNext build and intentionally avoided a GPL-only x264 dependency. The native build must preserve an explicitly reviewed LGPL-compatible configuration unless the product owner separately approves a licensing change.

The initial codec policy prefers Android MediaCodec where supported and provides a tested software fallback. The native layer must query actual encoder availability; it must not assume a codec exists merely because a device advertises a media profile. GPL components must not be enabled implicitly.

Before shipping, publish the exact FFmpeg configuration, component notices, corresponding-source offer/material, source revisions, patch hashes, SBOM and build provenance. The old AAR's notices/provenance cannot simply be copied as proof for a new native build.

## 9. Build integration

The Android app uses NDK `27.3.13750724` and CMake `3.22.1`. CMake currently builds only `libdirectorx_media.so` from the JNI lifecycle skeleton using C++20. FFmpeg libraries are not linked in Phase 1.

The Gradle configuration retains the four existing packaged ABIs:
- `arm64-v8a`
- `armeabi-v7a`
- `x86`
- `x86_64`

Generated CMake and NDK outputs remain ignored by Git.

## 10. Database and project persistence

Room 3 + SQLite is unchanged. Native jobs do not open the project database. Project metadata and job persistence remain Kotlin responsibilities. If durable export recovery is required later, Kotlin/WorkManager records job intent and state; C++ receives a request and does not become a second persistence authority.

## 11. Phase 1 acceptance criteria

- [x] Typed Kotlin operation, source, destination, options, result, event and job contracts added.
- [x] JNI bridge class and native library identity defined.
- [x] C++20 CMake shared-library target added.
- [x] Native opaque job registry with cancel/release lifecycle added.
- [x] Gradle wired to CMake and the existing four ABI targets.
- [x] R8 rule added for JNI bridge methods; obsolete FFmpegKit class keep removed.
- [x] Android instrumentation smoke tests added for load, diagnostics and job lifecycle.
- [x] SAF, memory, threading, error, licensing and ownership policies documented.
- [x] Room 3 + SQLite and Media3 boundaries preserved.
- [ ] Build and run instrumentation tests on an Android device/emulator. This requires an Android SDK/NDK build environment and is not claimed as completed by the repository edit itself.

## 12. Phase 2 entry criteria

Before importing FFmpeg:
1. Select and pin the FFmpeg source revision and all external library revisions.
2. Decide shared-library dependency layout and Android linker search paths.
3. Add deterministic per-ABI build and symbol/provenance verification.
4. Validate 16 KB page-size compatibility and minimum application API 31 (Android 12).
5. Reconcile the new native licensing inventory with the app's generated open-source notices.
6. Produce one ABI build and verify it on a real Android device before expanding to all ABIs.
