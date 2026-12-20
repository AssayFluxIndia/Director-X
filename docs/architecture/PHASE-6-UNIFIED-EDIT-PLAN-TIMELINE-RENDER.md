# Phase 6 — Unified Edit Plan, Timeline and Render Orchestration

**Status:** Architecture specification only. This document does not claim a unified planner or render graph is implemented.
**Target branch:** `Alpha`, after Phase 3 native parity and the required Phase 4 execution boundary are stable.
**Persistence:** retain Room 3 + SQLite as the authoritative project store.
**Execution engines:** reuse Media3 for its existing preview/composition responsibilities; use typed C++ native jobs for specialist media operations; accept Phase 5 AI proposals only after host validation.

## 1. Objective

Create one versioned, declarative project-edit model that represents the user's edit independently of the UI, AI provider and execution backend. Manual UI actions and accepted AI plans must converge on the same validated model. Preview, background processing and final export must be planned from that model so they do not develop separate interpretations of timing, transforms, audio, captions or ordering.

The unified model is not a replacement for Room, Media3, C++ or the native job supervisor. It coordinates them.

## 2. Core invariants

1. Room 3 + SQLite remains authoritative for durable project metadata and edit state.
2. The edit plan is declarative data; it contains no executable scripts, FFmpeg command strings, JNI pointers or filesystem authority.
3. Every plan is versioned and bound to a project revision.
4. UI and AI produce the same operation types and pass the same validator.
5. Preview and final export share semantic interpretation, even when execution backends differ.
6. All media jobs have bounded resources, typed outcomes, cancellation and safe output publication.
7. Intermediate artifacts are cacheable only with complete dependency fingerprints and explicit invalidation.
8. A failed stage cannot corrupt the last committed project or published export.
9. Missing source media is represented explicitly; relinking never silently substitutes another asset.
10. Existing projects and migrations remain readable; schema changes are additive and tested.

## 3. Logical architecture

```text
UI gestures ---------+
                     +--> Edit Command Adapter
Phase 5 AI proposal -+          |
                                v
                       Edit Plan Validator
                                |
                       Versioned Project Plan
                                |
                   Room repository / transaction
                                |
                        Render Planner
                                |
                   Dependency / Stage Graph
             +------------------+------------------+
             |                  |                  |
        Media3 path       Native C++ jobs     AI frame stage
      preview/compose     typed operation      optional adapter
             |                  |                  |
             +------------------+------------------+
                                |
                      Output validation/commit
                                |
                     Project/export state in Room
```

The diagram is a logical boundary, not a requirement to run every component in one process. A stage may be skipped when its operation is a no-op or is handled by the chosen backend.

## 4. Canonical data model

The initial model below is illustrative and must be converted into a formally versioned schema plus Kotlin types and migration rules before implementation.

### Project plan envelope

```json
{
  "schema_version": 1,
  "project_id": "project-stable-id",
  "revision": 27,
  "timebase": {
    "unit": "microseconds",
    "frame_rate_num": 30000,
    "frame_rate_den": 1001
  },
  "canvas": {
    "width": 1920,
    "height": 1080,
    "pixel_aspect_num": 1,
    "pixel_aspect_den": 1
  },
  "tracks": [],
  "assets": [],
  "operations": []
}
```

Persist exact rational frame rates and integer timestamps. Do not use binary floating-point as the canonical representation of time, frame rate or audio sample position. Define rounding at conversion boundaries and test it.

### Asset descriptor

An asset record contains a stable project-local ID, media kind, safe display metadata, duration, dimensions, rotation, frame rate/audio facts where known, content fingerprint and availability state. It does not store an open file descriptor, native pointer or permission token as durable authority. Android URI and persisted-grant handling stays in the platform/data layer; access is resolved at execution time.

### Track and clip

A track has stable ID, kind, ordering and supported mix/compositing policy. A clip references an asset ID and stores source in/out, timeline start, playback rate, transform/crop, volume/fades and optional effect/caption references. All intervals have documented inclusive/exclusive semantics. Overlap, transition and z-order rules must be explicit.

### Operation

Each operation has stable ID, kind, target IDs, typed parameters, dependency references and preconditions. Operation kinds are allowlisted and versioned. Unknown kinds fail closed. Operations must be deterministic where possible and declare whether they are preview-capable, export-only, AI-assisted or require a native render stage.

## 5. Command and transaction model

- UI gestures are converted to domain commands; UI widgets do not mutate Room rows ad hoc.
- AI plans are converted into the same command/plan model after Phase 5 validation.
- Commands carry expected project revision and stable IDs.
- Validate the entire command batch before mutation.
- Apply accepted changes in a Room transaction and increment project revision once per logical batch.
- Undo/redo records domain-level inverse/forward commands or immutable plan snapshots; do not rely on reversing native side effects.
- If the revision changed while a plan was being prepared, reject or explicitly rebase with conflict resolution. Never silently overwrite concurrent edits.
- Persist schema version and migration provenance; test opening, editing and exporting projects across supported schema upgrades.

## 6. Preview and export semantic parity

Define one semantics specification for:
- Source trim boundaries and timestamp normalization.
- Timeline ordering, overlap and transition behavior.
- Frame-rate conversion and variable-frame-rate handling.
- Transform, crop, rotation, pixel aspect and scaling.
- Audio track selection, channel layout, gain, fades and synchronization.
- Subtitle/caption text, font resolution, cue timing and burn-in policy.
- Color space, transfer function, HDR/SDR conversion and metadata.
- Missing media, unsupported codecs and degraded preview behavior.

Media3 preview may use platform effects and composition while final export may use a C++ operation or another approved backend. The backend adapters must conform to the same semantics contract. Where exact visual equivalence is impossible, document tolerances and surface a capability warning before export rather than silently changing the edit.

## 7. Render planner and stage graph

The render planner converts the validated plan into a directed acyclic graph of typed stages. Example stage categories:
- Resolve and validate source assets.
- Probe media facts when missing or stale.
- Decode/transform/AI frame processing when required.
- Native trim, concatenate, subtitle, audio or image-sequence operation.
- Media3 composition/preview path.
- Mix/mux and final encode.
- Validate output metadata/playability and atomically publish.

Each stage declares:
- Stable stage ID and implementation/version.
- Input asset/intermediate fingerprints.
- Output contract and expected media facts.
- Resource estimates and hard limits.
- Dependencies and cacheability.
- Cancellation/deadline behavior.
- Retry policy and idempotency.
- Temporary output location policy and commit action.

The graph must be acyclic and bounded in stage count, fan-out, memory, disk use and wall time. Detect cycles and impossible dependencies before execution. A stage must not depend on an uncommitted or partially written artifact.

## 8. Cache, intermediate and cleanup policy

A cache key includes the canonical operation parameters, source content fingerprints, relevant metadata, schema version, stage implementation version, model/version when AI is involved, codec/runtime build identity and all upstream dependency keys. A path or filename alone is never a cache key.

Invalidate downstream stages whenever an upstream input or relevant implementation changes. Cache entries are disposable; project correctness must not depend on their existence. Enforce per-project/global storage budgets, LRU or policy-based eviction, and cleanup of abandoned temporary outputs. Never delete user source media as cache cleanup.

## 9. Job orchestration and persistence

- Use the stable job lifecycle and cancellation semantics defined by the native execution boundary.
- Persist durable job intent/state only where recovery is meaningful; never persist live pointers, descriptors or in-memory buffers.
- Separate queued, running, committing, succeeded, failed and cancelled states. A committing job must not report cancellation as if no output was published.
- Record input revision, plan hash, stage graph version, progress and final output asset reference.
- On process death, reconcile incomplete jobs and temporary outputs; do not resume a stage unless its checkpoint and inputs are verified.
- Output publication uses temporary files, validation and atomic rename/commit where supported.
- Duplicate requests must be idempotent or receive distinct job IDs and isolated outputs.

## 10. Project portability and relinking

Define a versioned project package containing project metadata, plan/schema version, safe asset descriptors, optional user-selected proxies/thumbnails and dependency metadata. Original media is included only when the user explicitly chooses it and has sufficient storage. Never package credentials, URI grants or native runtime state.

Import must validate archive paths, sizes, entry counts, schema versions, checksums and media references before applying changes. Relinking is an explicit mapping from missing asset ID to a user-selected file, followed by media-fact verification. Do not infer a replacement solely from filename. Export/import must preserve edit semantics or report unsupported features.

## 11. Implementation work packages

| Work package | Deliverables | Evidence |
|---|---|---|
| 6.0 Domain model RFC | Versioned plan, asset/track/clip/operation/timebase schema | Schema review and fixtures |
| 6.1 Command layer | UI command adapters, shared validator, revision checks | Domain and concurrency tests |
| 6.2 Room integration | Repositories, transactions, migrations, undo/redo strategy | Migration and recovery tests |
| 6.3 Semantic adapters | Media3 preview and native execution mappings | Golden preview/export fixtures |
| 6.4 Render DAG | Planner, dependency validation, stage contracts and budgets | Graph/property tests |
| 6.5 Cache/intermediates | Fingerprints, invalidation, cleanup and quotas | Cache correctness and storage tests |
| 6.6 Job lifecycle | Progress, cancellation, commit boundary, process-death reconciliation | Instrumentation and fault injection |
| 6.7 Portability | Versioned package, import/export validation, relink UX | Round-trip and adversarial archive tests |
| 6.8 AI convergence | Phase 5 proposal adapter into shared plan validator | Same-fixture manual/AI plan equivalence tests |

## 12. Test strategy

- Golden edit plans for trims, multi-track edits, transitions, audio, captions, transforms and mixed frame rates.
- Round-trip serialize/deserialize and schema migration tests.
- Manual UI command and AI proposal producing equivalent canonical plans.
- Preview/export parity checks for duration, frame count, timestamps, audio sync, crop/rotation, subtitle timing and color metadata.
- DAG cycle, missing dependency, duplicate stage, fan-out and resource-budget property tests.
- Cache invalidation after source replacement, trim/effect change, schema update, model update and codec runtime update.
- Process death at every job state, especially committing; verify no partial publication or project corruption.
- Cancellation races, duplicate submissions, provider revocation, low storage and corrupted intermediates.
- Import archive traversal, zip bomb limits, duplicate IDs, missing assets, unknown schema and invalid checksum.
- Existing project fixtures across Room migrations and export regression.
- No-AI path and missing-media relink behavior.

## 13. Acceptance gates

Phase 6 is accepted only when:
- UI and accepted AI edits converge on the same versioned validated plan.
- Room 3 + SQLite safely persists revisions and migrations.
- Preview and export conform to shared timing/audio/transform/caption/color semantics with documented tolerances.
- Render DAG is bounded, validated, cancellable and recoverable.
- Cache keys and invalidation are complete and tested.
- Temporary outputs are validated before atomic publication.
- Project import/export and relinking preserve supported edit semantics.
- Regression, instrumentation, process-death, low-storage and device tests pass.
- Roadmap links implementation commits and evidence; this specification is not used as completion evidence.

**Current state:** the unified architecture is a target. Existing timeline, Media3 and export components must be audited and incrementally adapted; no wholesale rewrite is implied.
