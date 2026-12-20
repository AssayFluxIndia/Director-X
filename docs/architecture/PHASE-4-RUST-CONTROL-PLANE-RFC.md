# Phase 4 — Rust control-plane foundation

Status: Initial isolated implementation; not production-integrated.
Database decision: Room 3 + SQLite remains unchanged.

## First increment

The native/directorx-control-plane crate establishes bounded request validation and opaque job handles. It provides a versioned C ABI, strict JSON parsing, a 1 MiB request limit, a stable status/event layout, handle polling/cancellation/release, and panic containment at exported functions. All output memory is caller-owned; Rust allocations and pointers do not cross the ABI.

This increment does not yet dispatch work to C++, supervise worker threads, persist jobs, or integrate with Kotlin/JNI. It is not a completed Phase 4.

## Request policy

The request envelope requires schema_version 1, an operation identifier, and positive max_output_bytes and max_duration_ms budgets. Non-probe operations require non-empty source and destination identifiers. Unknown fields are rejected. A path or URI is not authorization: Kotlin must acquire Android permissions and pass authorized capabilities in a later interface revision.

The current allowlist contains only native operations already present in the C++ dispatcher: PROBE, STREAM_COPY_TRIM, EXTRACT_SUBTITLES, CONCATENATE, EXTRACT_AUDIO_WAV, EXTRACT_AUDIO_PCM_S16LE, ENCODE_PCM_M4A, CREATE_EDITING_PROXY, and NORMALIZE_FRAME_RATE.

The four outstanding Phase 3 operations are deliberately rejected: REVERSE_CLIP, BURN_SUBTITLES, NORMALIZE_LOUDNESS, and ENCODE_IMAGE_SEQUENCE.

## ABI v1

Header: native/directorx-control-plane/include/directorx_control_plane.h.

- dx_runtime_abi_version returns 0x00010000.
- dx_job_create admits a validated request and returns an opaque 64-bit handle.
- dx_job_poll copies a fixed-size event to caller-owned memory.
- dx_job_cancel requests cancellation of a queued/running handle.
- dx_job_release removes the handle.

No C++ object, Rust String/Vec, reference, exception, or panic may cross this boundary.

## Next implementation increments

1. Replace URI strings with typed, capability-backed source/destination descriptors.
2. Add bounded worker admission, deadlines, cancellation propagation and deterministic shutdown.
3. Define the C++ executor ABI and stable error mapping.
4. Add JNI adapter and Hilt-managed runtime lifecycle.
5. Build and test arm64-v8a, armeabi-v7a, x86 and x86_64.
6. Add fuzz/property tests for request parsing, handle lifecycle and cancellation races.
7. Add durable job journal/recovery after the in-memory state machine is stable.

## Phase 3 gate

This branch is isolated groundwork requested in parallel with Phase 3. It does not waive Phase 3 acceptance, does not authorize routing unsupported operations, and must not be merged into Alpha until native parity, Android runtime tests and licensing gates pass.
