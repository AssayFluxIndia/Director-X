# Phase 0–3 repository audit baseline

**Repository:** AssayFluxIndia/Director-X  
**Audit branch:** migration/complete-native-media-phases-1-3  
**Baseline commit:** 15700bae9335daabffd5911f53d5315c0d216622  
**Audit date:** 2026-12-20

This is a code and repository-state audit. It is not a phase-completion declaration.

## Phase 0 — baseline and safety rails

- [x] Identified the production branch and the isolated Phase 1–3 branch.
- [x] Fast-forwarded the Phase 1–3 branch to the audited Alpha baseline without rewriting history.
- [x] Enumerated native-media contracts, JNI/C++, CMake, FFmpeg build workflows, runtime packaging, provenance and production adapter references.
- [ ] Establish a repository-wide caller-to-operation migration ledger and verify all call sites.
- [ ] Make QA JVM and lint baseline green; earlier CI evidence recorded 42 failures in 2,009 tests.
- [ ] Record successful native runtime packaging, JNI linking and real operation tests for each supported ABI.
- [x] Add a guard against new FFmpegKit references outside the single legacy migration adapter.

## Phase 1 — typed boundary

Existing: Kotlin contracts, JNI bridge, C++ implementation, job handles, cancellation, SAF staging and typed failures.

Open audit findings:
- The request still uses a broad shared options bag rather than operation-specific request types.
- Several operation paths accept filesystem destinations only; SAF output publication is not consistently exposed.
- The dispatcher admits nine operations and rejects four enum values. Admission is not equivalent to full contract validation.
- Progress events currently report stage boundaries rather than continuous native progress.
- Job lifecycle, cancellation races, terminal immutability and concurrent output ownership require broader tests.

## Phase 2 — standalone FFmpeg runtime

Existing: pinned FFmpeg source/build inputs, five build artifacts (including ARMv7 NEON variant), standalone C runtime packaging, provenance verification, CMake integration and separate cached-artifact JNI workflow.

Open audit findings:
- App delivery matrix is four Android ABIs; the fifth ARMv7 NEON package is a build/runtime variant, not a fifth Android ABI.
- Verify ABI-to-artifact selection, ELF machine/class, DT_NEEDED closure, exported symbols, 16 KB alignment and final APK/AAB contents.
- Verify all headers used by the implementation, including libavfilter.
- The native build pipeline still uses FFmpegKitNext as source/build transport. The final app should link FFmpeg C libraries only; distinguish transport from runtime and retain required source/license obligations.
- Successful CMake JNI linking alone does not prove runtime loading or media operations on physical devices.

## Phase 3 — operation parity and FFmpegKit retirement

The dispatcher currently implements:
1. PROBE
2. STREAM_COPY_TRIM
3. EXTRACT_SUBTITLES
4. CONCATENATE
5. EXTRACT_AUDIO_WAV
6. EXTRACT_AUDIO_PCM_S16LE
7. ENCODE_PCM_M4A
8. CREATE_EDITING_PROXY
9. NORMALIZE_FRAME_RATE

The following enum operations are not dispatched and fail closed:
- REVERSE_CLIP
- BURN_SUBTITLES
- NORMALIZE_LOUDNESS
- ENCODE_IMAGE_SEQUENCE

Production reverse and image-sequence call sites remain on the legacy adapter. FFmpegKit imports/execution, the AAR dependency, capability metadata, source-offer notices and build/provenance tooling remain. Do not remove the wrapper transport, source offers or legal materials until standalone build independence and license obligations are reviewed.

## Acceptance policy

A phase is accepted only when implementation, caller migration, automated tests, Android instrumentation, supported ABI packaging/runtime, failure/cancellation/SAF behavior, and supply-chain/license evidence all pass. A successful build or a documentation checkbox alone is insufficient.
