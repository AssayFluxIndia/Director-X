# Director X Native Media Engine — Phase 3 C API Integration

**Status:** Initial native C API vertical slice committed; full operation parity remains in progress  
**API:** FFmpeg libavformat / libavcodec / libavutil  
**JNI library:** libdirectorx_media.so  
**Room:** Room 3 + SQLite unchanged  
**Composition:** Media3 remains the final composition/export path

## Implemented in this slice

- CMake links the six imported FFmpeg shared libraries when the Phase 2 runtime and configured headers are installed for the active ABI.
- CMake fails early when a partial runtime is present but required public headers are missing.
- JNI diagnostics report whether the FFmpeg C runtime is actually linked.
- A native file-probe operation opens a local media file with libavformat, discovers streams, and returns duration, dimensions, and audio/video presence as structured JSON.
- JNI returns stable structured results rather than exposing raw FFmpeg logs.
- Instrumentation covers diagnostics, job lifecycle, stale-handle rejection, and structured probe failure.

## Runtime and I/O boundary

The initial probe accepts an app-accessible absolute file path only. It does not accept a content URI as a filesystem path. SAF descriptor-backed custom AVIO, output descriptors, cancellation during blocking I/O, progress callbacks, and URI staging are not implemented. Do not route SAF sources into this method.

## Explicitly not migrated

The following FFmpegEngine behavior remains on FFmpegKit until a matching native operation and parity tests are complete: arbitrary command execution and image-sequence encode; WAV and PCM extraction; PCM-to-M4A encode; editing proxy encode and codec fallback policy; reverse clip and constant-frame-rate normalization; subtitle burn-in and embedded subtitle extraction; loudness normalization; stream-copy trim and concat; encoder discovery and progress reporting.

Kotlin feature call sites are intentionally unchanged. No existing FFmpegKit call has been silently redirected to an incomplete native implementation.

## Required next gates

1. Complete Phase 2's five-variant native runtime build and publish its artifact.
2. Install and hash-verify the runtime locally for every target ABI; run CMake/NDK builds.
3. Add descriptor-backed SAF AVIO for content URI inputs and outputs, including seek and cancellation semantics.
4. Implement typed native jobs with bounded worker scheduling, progress, cancellation, and deterministic teardown.
5. Implement each operation listed above using the C API, preserving codec, filter, stream-map, muxing, and output-verification behavior.
6. Add golden/parity instrumentation tests against the current engine for each operation.
7. Only after parity passes, migrate consumers and remove the FFmpegKit AAR and Java wrapper dependency.
8. Reconcile FFmpeg/third-party license notices and corresponding-source offer for the exact native payload before release.

## Validation

A no-runtime stub keeps source builds compilable before the Phase 2 artifact is installed. A successful compile against actual FFmpeg headers/shared objects and device instrumentation is required before declaring C API integration complete.
