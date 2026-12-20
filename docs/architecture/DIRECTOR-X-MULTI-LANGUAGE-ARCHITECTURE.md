# Director X multi-language architecture

**Status:** Proposed target architecture; migration is incremental and acceptance-gated.  
**Database decision:** Keep Room 3 + SQLite unchanged.

## 1. Architectural principle

- **Kotlin presents:** UI/UX, Android lifecycle integration, navigation, accessibility, user-facing state and platform permission acquisition.
- **Python thinks:** AI workflow orchestration, model selection, inference orchestration and conversion of user intent into typed edit instructions.
- **C++ edits:** media decoding/encoding, frame/audio processing, timeline execution, effects and high-throughput media operations.
- **Rust protects and supervises:** security policy, validation, job admission, resource budgets, lifecycle supervision and recovery coordination.
- **C++ + Rust provide the native reliability foundation:** C++ owns media data-plane execution and explicit memory lifetimes; Rust owns safe control-plane boundaries and resource governance.

This is a target architecture, not a claim that the current application already implements all four layers.

## 2. Responsibilities and ownership

| Concern | Primary owner | Boundary |
|---|---|---|
| Screens, gestures, navigation, accessibility | Kotlin | Compose / Android APIs |
| Android permissions and SAF grants | Kotlin | Pass authorized descriptors or staged files |
| UI state and presentation of job status | Kotlin | Observe typed job events |
| AI model orchestration and edit recommendations | Python | Structured request/response protocol |
| AI inference acceleration | Native inference runtime called by Python | ONNX Runtime / platform delegate where supported |
| Timeline execution and media processing | C++ | Native media engine |
| Codec/container operations | C++ | Pinned FFmpeg C libraries behind typed operations |
| Security policy and request validation | Rust | Validate every cross-layer request before admission |
| Job supervision, quotas and cancellation policy | Rust | Control plane |
| Media buffer allocation and release | C++ | RAII, bounded pools, explicit ownership |
| Memory/resource budgets | Rust policy + C++ enforcement | Quotas checked before allocations |
| Project persistence | Kotlin repositories using Room 3 + SQLite | Existing schema and migrations remain authoritative |

No layer may silently take ownership of another layer's responsibility. Kotlin feature code must not construct FFmpeg command strings, Python must not directly mutate editor-owned media buffers, and Rust must not expose raw pointers to UI code.

## 3. Process layout

### Initial Android-compatible deployment

1. Kotlin remains the Android application process and UI host.
2. The C++ editor engine remains a native library invoked through a narrow JNI boundary.
3. Rust is introduced as a native control-plane library. Kotlin calls its stable C ABI through a small JNI adapter; Rust calls the C++ engine through a versioned C ABI.
4. Python runs in a separately supervised AI runtime when the selected Android packaging/runtime strategy supports it. If it initially runs in-process, keep it away from raw native pointers.
5. All AI output is converted into a versioned, validated edit-plan schema before the C++ engine accepts it.

### Stronger crash isolation

A native C++ crash cannot be made impossible by Rust. For workflows where process isolation is worth the overhead, move long-running render execution into a dedicated Android service/process. A crash in that worker must not destroy the UI process. Use durable job metadata and checkpoints so the UI can reconnect and recover state.

## 4. Interfaces

### Kotlin to Rust

Use a narrow C ABI exposed through JNI. The API should be versioned and handle-based. Candidate operations:

- dx_runtime_abi_version
- dx_job_create(request_bytes, request_len, out_handle)
- dx_job_poll(handle, out_event)
- dx_job_cancel(handle)
- dx_job_release(handle)

The actual exported names and signatures must be finalized in an implementation RFC before linking. Inputs are length-delimited UTF-8 or explicitly versioned binary messages. Never pass Kotlin object layouts or managed object pointers to Rust.

### Rust to C++

Use a C-compatible ABI only. No C++ classes, exceptions, STL containers, std::string, or compiler-specific C++ ABI types cross the boundary.

- Rust validates request schema, operation support, permissions/capabilities and resource limits.
- Rust creates a job and passes an immutable, validated operation descriptor to C++.
- C++ returns stable numeric status codes and bounded result payloads.
- C++ catches all exceptions before returning across the C ABI.
- Rust translates native statuses into stable application error codes.
- All handles have explicit create/cancel/release semantics and are safe against double release.

### Python to Rust

Use a versioned IPC protocol with bounded message sizes and explicit deadlines. Python returns structured AI proposals (for example, a sequence of edits, masks, keyframes or parameter values). Rust validates schema, dimensions, media references, operation permissions and resource budgets before any edit is applied.

Do not expose C++ memory addresses, file descriptors without an authorization wrapper, or unrestricted filesystem paths to Python.

## 5. Memory and heavy-duty editing

### C++ responsibilities

- Use RAII and deterministic cleanup for FFmpeg contexts, frames, packets, filter graphs and file descriptors.
- Use bounded reusable pools for large frame/audio buffers.
- Make ownership transfer explicit; prefer move-only wrappers and immutable shared data where practical.
- Check dimensions, stride, plane sizes and multiplication overflow before allocation.
- Avoid unbounded queues between decode, effect and encode stages.
- Apply back-pressure when consumers cannot keep up.
- Use temporary output files and atomic publication; preserve an existing destination on failure.
- Keep media processing off the Android main thread.

### Rust responsibilities

- Enforce per-job and global memory budgets before dispatch.
- Limit concurrent decoders, encoders, AI jobs and temporary disk usage.
- Validate all integer sizes and time/dimension arithmetic before forwarding work.
- Supervise cancellation, deadlines, worker health and job state.
- Persist recovery metadata at safe boundaries; never checkpoint a partially written final output as complete.

### Crash resistance

Rust does not make unsafe C++ code memory-safe. Reliability must come from layered controls: bounded allocation, validation, sanitizer/test coverage, watchdogs, atomic outputs, cancellation, process isolation for risky workloads and restart/recovery behavior.

## 6. Failure and recovery contract

Every job has a stable ID and state machine:

CREATED -> VALIDATING -> QUEUED -> RUNNING -> COMMITTING -> SUCCEEDED

Terminal alternatives are FAILED, CANCELLED and INTERRUPTED. Only SUCCEEDED may publish a final output. COMMITTING must use atomic publication or a recoverable transaction protocol.

Required error categories include invalid request, permission denied, unsupported codec/operation, resource limit, native runtime unavailable, out of storage, cancelled, worker crashed and internal failure. User-facing messages are produced by Kotlin from stable error codes, not raw native logs.

## 7. Security model

- Kotlin obtains platform permissions and passes only authorized capabilities.
- Rust validates operation, source/destination policy, file type, dimensions, duration, quotas and message size.
- C++ treats every byte of media as untrusted; use pinned libraries, security patches, fuzzing and strict limits.
- Python AI output is untrusted and must be validated like external input.
- Do not log private media paths, user content, tokens or raw AI prompts by default.
- Keep network access out of the editor engine unless a separately reviewed feature explicitly requires it.

## 8. Migration sequence

### A. Complete current Phase 3 native media parity

1. Implement native reverse video/audio.
2. Implement subtitle burn-in.
3. Implement loudness normalization with defined loudness/true-peak targets and measurement tests.
4. Implement image-sequence encoding with audio.
5. Add operation-specific cancellation, atomic output publication, SAF staging and typed failures.
6. Migrate every production consumer away from FFmpegEngine/FFmpegKit.
7. Remove FFmpegKit AAR, wrapper-only dependencies, checksum tasks, stale lock/provenance entries and wrapper-only license references only after a repository-wide reference audit.
8. Run native ABI, Android instrumentation, parity, cancellation, concurrency, SAF and full application tests.

### B. Introduce Rust control plane

1. Add a Rust workspace and Android ABI builds for the supported app ABIs.
2. Define the versioned C ABI and generated/verified header.
3. Implement request validation, resource budgets, job handles and cancellation.
4. Add JNI adapter and Hilt-managed runtime lifecycle.
5. Put the C++ engine behind the Rust supervisor; preserve the typed Kotlin-facing contract.
6. Add fuzzing and property tests for the request parser and FFI boundary.

### C. Introduce Python AI runtime

1. Choose and document the Android Python runtime/packaging strategy.
2. Keep model inference in optimized native runtimes where possible.
3. Define bounded IPC and versioned AI edit-plan schemas.
4. Validate all AI proposals through Rust before they reach C++.
5. Add model lifecycle, memory budgets, cancellation and fallback behavior.

### D. Strengthen reliability

1. Add process-isolated render workers where device compatibility and performance justify them.
2. Add job journal/checkpoint recovery and atomic project/output transactions.
3. Add stress tests for large timelines, low-memory devices, storage exhaustion, thermal throttling and worker restarts.
4. Profile representative low-, mid- and high-tier Android devices before setting concurrency defaults.

## 9. Non-goals and constraints

- No Room 3 / SQLite migration.
- Kotlin remains the Android platform and UI integration layer.
- No unrestricted Python-to-C++ pointer sharing.
- No assumption that Rust can prevent native C++ crashes.
- No FFmpegKit removal before native parity and licensing gates pass.
- Media3 remains responsible for final composition/export where the existing product design requires it; native C++ operations must not silently bypass Media3 responsibilities.

## 10. Acceptance checklist

- [ ] Kotlin feature/UI modules call typed contracts, not FFmpeg command strings.
- [ ] Rust control plane owns admission, validation, budgets and job supervision.
- [ ] C++ owns media processing and all native buffer lifetimes.
- [ ] Python communicates only through bounded, versioned AI messages.
- [ ] C ABI is versioned, exception-safe and pointer-safe.
- [ ] All operations have cancellation and deterministic cleanup.
- [ ] Large allocations and queues are bounded.
- [ ] Final outputs are atomically published.
- [ ] Worker crashes cannot mark incomplete output successful.
- [ ] Room 3 + SQLite remains unchanged.
- [ ] All target ABIs and supported Android versions pass the agreed test matrix.
