# Director X — Phases 5–8 implementation plan

**Working branch:** `phases5-8/ai-timeline-reliability-release`  
**Base:** `phase4/rust-control-plane-foundation`  
**Status:** Implementation branch created; phase work is acceptance-gated.  
**Database:** Room 3 + SQLite remains unchanged.  
**Media execution:** C++/FFmpeg C runtime; Media3 retains its existing composition/export responsibilities.

This branch is intentionally isolated. It does not merge Phase 4 or change Alpha. Phase 3 native parity remains a prerequisite for final production acceptance.

## Phase 5 — Python AI orchestration

### First implementation increment
- Add a versioned, length-prefixed JSON IPC envelope.
- Bound frame size, clip count, operation count, prompt length and timeline duration.
- Use opaque project/media identifiers; do not pass filesystem paths, file descriptors, native pointers or FFmpeg commands to Python.
- Treat model output as an untrusted proposal; allow only a typed edit-operation allowlist and known clip IDs.
- Keep Python independent of Android and model-provider SDKs until the Android runtime and packaging strategy is selected.

### Remaining work
- Select and pin the Android Python runtime/packaging strategy.
- Add provider/model routing, inference cancellation, deadlines, memory budgets and offline fallback.
- Connect bounded IPC to the Rust control plane.
- Add model artifact integrity, privacy, disclosure and licensing checks.
- Add golden proposal tests and adversarial/fuzz tests.

### Exit gate
A device-hosted Python worker exchanges versioned messages with Rust, malformed/oversized proposals are rejected, model output cannot directly mutate project state, and AI latency/memory/privacy budgets pass on the supported device matrix.

## Phase 6 — Unified edit-plan, timeline and render orchestration

### Implementation requirements
- Define a versioned canonical edit-plan schema shared by Python, Rust, Kotlin and C++.
- Resolve every media reference to a project-owned asset ID and fingerprint.
- Validate clip ranges, timeline bounds, transitions, keyframes, track ordering, timebase and render capabilities before admission.
- Convert accepted plans into deterministic timeline operations; do not let Python or Rust own media buffers.
- Keep preview and final export behavior consistent with the existing Media3 boundary.
- Persist plan revision, source fingerprints and render configuration with Room-managed project state.

### Exit gate
Golden projects round-trip through import, plan validation, preview and export; deterministic plans produce equivalent timeline metadata; unsupported effects/codecs are reported before rendering; no untrusted path or command crosses the boundary.

## Phase 7 — Reliability, performance and device qualification

### Implementation requirements
- Enforce per-job and global memory, disk, decoder, encoder, inference and concurrency budgets.
- Propagate cancellation through Kotlin -> Rust -> C++ and wait for teardown before releasing handles.
- Add deadlines, bounded queues, back-pressure and thermal-aware admission.
- Use same-directory temporary output and atomic publication; preserve existing outputs on failure.
- Add crash/restart recovery metadata and ensure incomplete output is never marked successful.
- Stress-test large timelines, low storage, low memory, thermal throttling, concurrent jobs and process death.
- Profile representative low-, mid- and high-tier Android devices before setting defaults.

### Exit gate
Unit, property, fuzz, native sanitizer, instrumentation, stress and device-matrix tests pass; no unbounded queue or allocation path remains; cancellation and recovery tests prove terminal-state correctness.

## Phase 8 — Production hardening and release

### Implementation requirements
- Pin and audit all runtime/model dependencies; generate SBOM and provenance.
- Verify native ABI payloads, symbols, 16 KB page alignment, signing identity and reproducible artifact checksums.
- Run license/source-offer review for FFmpeg and every model/runtime component.
- Verify privacy disclosures, AI consent, data retention and telemetry redaction.
- Gate release on Phase 1–7 evidence, complete Phase 3 native parity, migration away from FFmpegKit, database migration tests, QA, accessibility, localization and Play policy checks.
- Produce signed AAB/APK artifacts and release sidecars; never publish from this work branch automatically.

### Exit gate
A release candidate is reproducible, signed with the approved identity, passes all CI/device/security/license/privacy gates, has verified rollback and recovery procedures, and is explicitly approved for release.

## Branch execution order

1. Phase 5 protocol and worker boundary.
2. Phase 6 canonical edit-plan and deterministic timeline adapter.
3. Phase 7 resource admission, cancellation, recovery and stress gates.
4. Phase 8 supply-chain, release evidence and promotion gates.

A phase is not complete because its document, interface, or stub exists. Each exit gate requires recorded implementation and test evidence.
