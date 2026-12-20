# Phase 0 — repository baseline and safety rails

Repository: AssayFluxIndia/Director-X  
Production branch: Alpha  
Baseline revision: 1c944784209b135a32e9392bea253e1d9223ce2f  
Audit date: 2026-12-20  
Status: Inventory and safety-rail implementation established; Android execution acceptance pending.

## Scope

scripts/phase0_audit.py generates a deterministic inventory of production/test/native source counts; Android SDK, NDK, CMake, C++ and ABI configuration; FFmpeg C components; declared operations versus dispatcher coverage; Kotlin JNI declarations versus C++ entry points; production reverse, subtitle-burn, image-sequence and loudness call sites; repository-wide FFmpegKit references; and workflow-file presence.

Run from the repository root:

    python3 scripts/phase0_audit.py --output-dir app/build/reports/phase0 --check

The task writes phase0-baseline.json and phase0-baseline.md under the output directory.

## Migration safety rail

scripts/guard_ffmpegkit_migration.py allows exactly one temporary Kotlin adapter: app/src/main/java/com/directorx/editor/engine/FFmpegEngine.kt. New FFmpegKit API references in other main, QA or release Kotlin/Java source sets fail the guard. Unit-test fixtures are excluded. The guard is unit-tested and wired into Android check through :app:verifyFfmpegKitMigrationBoundary.

## Verified repository facts

- Android ABI configuration: arm64-v8a, armeabi-v7a, x86 and x86_64.
- App configuration: minSdk 31, compileSdk 37, targetSdk 37, NDK 27.3.13750724 and CMake minimum 3.22.1.
- CMake declares six FFmpeg C components: avutil, swresample, swscale, avcodec, avformat and avfilter.
- Nine of thirteen declared native operations are dispatched. Four Phase 3 gaps remain: REVERSE_CLIP, BURN_SUBTITLES, NORMALIZE_LOUDNESS and ENCODE_IMAGE_SEQUENCE.
- FFmpegEngine.kt remains the only approved legacy Kotlin execution adapter. Its AAR/dependency, metadata and build/provenance references have not been retired.
- Alpha currently has no .github/workflows files. GitHub Actions cannot provide a fresh QA, lint or native ABI result until a workflow or another CI runner is deliberately configured.

## Verification commands

    python3 -m unittest discover -s scripts -p 'test_*.py' -v
    python3 scripts/guard_ffmpegkit_migration.py
    python3 scripts/phase0_audit.py --output-dir app/build/reports/phase0 --check
    ./gradlew :app:verifyFfmpegKitMigrationBoundary :app:phase0RepositoryAudit
    ./gradlew :app:assembleQa :app:testQaUnitTest :app:lintQa

Python inventory tests do not replace Android compilation, JVM tests or lint.

## Acceptance state

| Gate | State |
|---|---|
| Reproducible source/build/native inventory | Implemented; generate revision-specific report locally |
| Production FFmpegKit boundary guard | Implemented, unit-tested and wired to check |
| Native operation and JNI mismatch inventory | Implemented |
| Production legacy-call inventory | Implemented |
| Four-ABI configuration inventory | Implemented |
| Python audit/guard tests | Test modules added; committed versions still require execution |
| QA assemble, JVM tests and lint on Alpha | Pending; no active GitHub Actions workflows or local Android SDK/Gradle execution in this session |
| Physical-device/native ABI runtime baseline | Tracked under Phases 2–3; not inferred from configuration |

Phase 0 implementation is in place, but Phase 0 must not be marked accepted until the Android Gradle baseline commands pass and output is archived. Historical CI evidence recorded 42 failing tests out of 2,009; obtain a fresh run rather than treating that baseline as green.
