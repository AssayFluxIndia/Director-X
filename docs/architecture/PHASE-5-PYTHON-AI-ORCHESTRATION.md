# Phase 5 — Python AI Orchestration

**Status:** Architecture specification only. No production Python runtime, model adapter, or Kotlin/Rust integration is claimed by this document.
**Target branch:** `Alpha`, after prerequisite phase gates.
**Depends on:** Phase 1 typed contracts; Phase 2 packaged native/runtime baseline; Phase 3 native operation contracts and safe execution; Phase 4 stable job lifecycle where adopted.
**Persistence decision:** Room 3 + SQLite remains the project source of truth.

## 1. Purpose and scope

Phase 5 introduces an optional AI orchestration layer that translates user intent and selected project context into a constrained, versioned edit plan. It does not execute media operations, mutate project storage directly, or generate executable code.

The layer is optional: core editing, project recovery, preview and export must continue to work when AI is disabled, unavailable, offline, out of memory, or rejected by policy.

### In scope
- Intent/context packaging with explicit user consent and data minimization.
- Model and inference-backend selection behind replaceable adapters.
- Structured edit-plan generation, validation, explanation and revision.
- Bounded inference scheduling, cancellation, deadlines and resource budgets.
- Local/offline capability detection and explicit remote-service policy, if one is ever added.
- Versioned model, prompt, schema and policy metadata for reproducibility.

### Explicitly out of scope
- Arbitrary generated Python, shell, SQL, Kotlin, C++, JNI or FFmpeg command execution.
- Direct database writes or Room entity ownership by Python.
- Native media decoding/encoding or access to C++ pointers and buffers.
- Silent upload of source media, thumbnails, transcripts or project data.
- AI being required for ordinary editing or opening existing projects.

## 2. Architectural position

Python is an orchestration and inference client, not a privileged execution environment. The authoritative validation and execution boundary remains in the host application and its typed native/job APIs.

```text
User intent + user-approved context
             |
             v
Kotlin AI coordinator ---- consent / capability / budget policy
             |
       versioned request
             v
Python orchestration runtime
   | model registry / adapter
   | prompt and context assembly
   | inference / constrained planning
   v
Versioned structured EditPlan
             |
             v
Kotlin schema + semantic validation
             |
       accepted plan only
             v
Phase 6 planner / timeline / render graph
             |
             v
Media3 | native C++ jobs | approved platform APIs
```

Python must not be able to bypass Kotlin validation by invoking native methods, accessing Android permissions, opening arbitrary file paths or importing application persistence internals. The runtime receives only an explicitly constructed request envelope and returns data.

## 3. Runtime placement decision

The implementation must compare these deployment options before selecting one:

| Option | Benefits | Risks / costs | Decision gate |
|---|---|---|---|
| Embedded Python runtime | In-process call path; simple local orchestration | APK size, ABI packaging, native dependency/licence burden, memory and lifecycle coupling | Benchmark size, cold start, RSS and ABI support |
| Isolated local process/service | Better fault containment and lifecycle boundary | IPC/schema complexity, process management and Android restrictions | Demonstrate robust bounded IPC and cancellation |
| Optional remote inference | Small local model footprint; access to larger models | Network dependency, privacy, service cost, availability and data-transfer consent | Explicit opt-in, documented data flow, offline fallback and security review |

No option is selected by this specification. A decision record must include measured APK/AAB delta, per-ABI availability, cold-start latency, peak RSS, thermal/battery impact, licensing, security isolation and maintenance cost. A remote provider must never receive media or identifying project data by default.

## 4. Versioned protocol

All requests and responses are UTF-8 JSON (or an equivalently specified schema-validated transport) with explicit protocol and schema versions. The initial schema is a proposal, not an implemented API.

### Request envelope

```json
{
  "protocol_version": 1,
  "request_id": "opaque-host-generated-id",
  "project_context": {
    "project_revision": 12,
    "timeline_schema_version": 1,
    "selected_clip_ids": ["clip-1"],
    "available_media_facts": []
  },
  "user_intent": {
    "text": "Create a short highlight from the selected clips",
    "locale": "en"
  },
  "capabilities": ["trim", "crop", "caption"],
  "constraints": {
    "max_plan_operations": 40,
    "max_duration_ms": 60000,
    "allow_network": false
  },
  "consent": {
    "context_scope": "selected_items_only",
    "media_upload": false
  }
}
```

Host-generated identifiers and enumerated capability names are data, not authority. Do not include filesystem paths, URI grant tokens, credentials, arbitrary SQL, native handles or unbounded media payloads. The host may provide derived metadata (duration, dimensions, rotation, audio presence) and user-selected text; include thumbnails/transcripts only under a separately defined consent and retention policy.

### Response envelope

```json
{
  "protocol_version": 1,
  "request_id": "same-opaque-id",
  "status": "proposal",
  "edit_plan": {
    "schema_version": 1,
    "base_project_revision": 12,
    "operations": []
  },
  "explanation": "A concise description of the proposed edit",
  "warnings": []
}
```

The host rejects mismatched versions, unknown operation kinds, unknown fields where strictness is required, invalid identifiers, excessive operation counts, out-of-range values, unsupported capabilities and stale project revisions. The host must not silently reinterpret unknown schema versions.

### Edit-plan operation model

The shared plan should contain declarative operations only, such as:
- Select/reorder existing clips by stable project-local ID.
- Trim using bounded source-time intervals.
- Set supported transforms, crop, speed and transitions.
- Add caption/subtitle cues with plain text and bounded timing.
- Set supported audio gain/mix/fade parameters.
- Request a supported render/export preset.

Each operation must specify a stable operation ID, target clip/track, parameters, and any required preconditions. Numeric units and time bases must be explicit (for example, integer microseconds or rational frame rates); floating-point ambiguity is not acceptable for persisted timing. Paths, filter graphs, codec command strings, arbitrary expressions and code are forbidden in AI output.

## 5. Validation and trust model

Validation is performed by the host, not trusted to the model or Python:
1. Parse with payload-size, nesting-depth, string-length and collection limits.
2. Validate protocol/schema versions and required fields.
3. Resolve all referenced project/clip/asset IDs against the current project revision.
4. Check operation capability allowlists and parameter ranges.
5. Check media constraints, duration limits, track rules and resource budgets.
6. Build a previewable diff; require user confirmation before applying a material plan.
7. Revalidate against the latest project revision at apply time.
8. Persist accepted edits through existing Room repositories and migration-safe transactions.

A rejected plan is inert. Never partially apply an invalid plan. Model explanations are advisory and must not be treated as validation evidence.

## 6. Scheduling, resource and lifecycle rules

- AI work never runs on the main/UI thread.
- Every request has a host-generated ID, deadline, cancellation token and bounded resource budget.
- Bound prompt/context size, output tokens, concurrent requests, retries, model memory and intermediate data.
- Cancellation must stop scheduling and release model/session resources; late results are discarded by request ID and project revision.
- Do not starve native media jobs or preview rendering. AI scheduling must respect thermal, memory and foreground/background policy.
- A timeout, unavailable model or invalid response returns a typed failure and leaves the project unchanged.
- Avoid automatic retries for non-idempotent host actions; inference itself should be treated as proposal generation only.

## 7. Privacy, security and offline policy

- Default to on-device inference where a supported model is installed; do not imply every device can run every model.
- Remote inference, if approved later, requires a separate explicit opt-in and a clear list of data fields transmitted.
- No silent upload of original media, face/voice data, thumbnails, transcripts, filenames or location metadata.
- Strip unnecessary metadata and use selected-item context only.
- Document retention, deletion, logging, crash-report redaction and provider-side handling before enabling remote requests.
- Never place secrets or provider credentials in the APK, model prompt, logs or repository.
- Model files and updates require authenticated provenance, integrity hashes, licence review and rollback.
- Treat model output and project text as untrusted data; defend against prompt injection in captions, filenames, metadata and imported project content.
- Core editing must remain functional offline and with AI features disabled.

## 8. Observability and reproducibility

Record only privacy-safe operational metadata: protocol/schema version, model identifier/version/hash, adapter/backend, duration, resource class, outcome category and cancellation/timeout reason. Do not log raw prompts, media content or generated text by default. Provide an opt-in diagnostic export with explicit redaction.

For reproducible bug reports, retain the validated plan and model metadata only when the user explicitly chooses to include them. Never claim deterministic output across different model/runtime/hardware versions unless verified.

## 9. Implementation work packages

| Work package | Deliverables | Required evidence |
|---|---|---|
| 5.0 Protocol RFC | JSON schema, units, limits, error taxonomy, compatibility rules | Schema fixtures and review |
| 5.1 Host coordinator | Kotlin request builder, consent, capabilities, budgets, cancellation | Unit and lifecycle tests |
| 5.2 Runtime spike | Comparative embedded/process/remote benchmark; decision record | APK size, cold-start, RSS, ABI and licence report |
| 5.3 Python adapter | Runtime bootstrap, model registry, adapter interface, typed result | Per-supported-ABI build and adapter tests |
| 5.4 Plan generation | Intent/context to declarative plan; no executable output | Golden fixtures, malformed-output rejection |
| 5.5 Host validation | Strict parser, semantic validation, stale-revision handling, diff UI | Fuzz/property tests and no-partial-apply tests |
| 5.6 Privacy/reliability | Offline behavior, consent UX, redaction, timeouts, cancellation | Privacy review and device tests |

## 10. Test strategy

Required test groups:
- Schema compatibility, unknown versions, unknown operations and malformed JSON.
- Oversized payloads, deep nesting, huge strings, duplicate IDs and numeric overflow.
- Prompt-injection strings in user text, filenames, captions and imported metadata.
- Stale project revision and deleted/missing clip references.
- Invalid time ranges, unsupported effects and over-budget plans.
- Cancellation before inference, during inference and after a late response.
- Memory pressure, low storage, process death, app backgrounding and thermal throttling.
- AI disabled, model missing, offline, remote opt-out and provider failure.
- Regression proving ordinary manual edit/preview/export works with Python absent.
- Privacy tests proving no media/network transfer without explicit consent.

## 11. Acceptance gates

Phase 5 is accepted only when:
- The runtime placement ADR is approved with measurements and licence/security review.
- Protocol and plan schemas are versioned and documented.
- Python can only return declarative proposals; no arbitrary code/command execution exists.
- Host validation rejects malformed, stale, unsafe and unsupported plans atomically.
- Consent, offline behavior, cancellation, budgets and privacy logging pass tests.
- AI-disabled editing and export work normally.
- Supported ABI/device tests and dependency/provenance checks pass.
- Implementation, limitations and evidence are reflected in the roadmap.

**Current state:** none of these implementation gates are asserted as passed by this document.
