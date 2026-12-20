# Phase 0 execution record — Alpha

Target: Alpha  
Baseline: 1c944784209b135a32e9392bea253e1d9223ce2f  
Date: 2026-12-20

## Changes made

1. Added scripts/phase0_audit.py: deterministic inventory of source counts, Android/NDK/CMake configuration, FFmpeg C components, native operation dispatch coverage, Kotlin/JNI/C++ method parity, legacy production callers, FFmpegKit references and workflow presence.
2. Hardened scripts/guard_ffmpegkit_migration.py to scan main, QA and release production source sets while preserving exactly one temporary adapter allowlist.
3. Added unit tests for the FFmpegKit guard and Phase 0 inventory parser.
4. Added :app:verifyFfmpegKitMigrationBoundary and wired it into Android check.
5. Added :app:phase0RepositoryAudit to generate JSON and Markdown reports under app/build/reports/phase0.
6. Replaced stale branch-specific Phase 0 baseline notes with Alpha-specific configuration and acceptance requirements.

## Implementation test evidence

The two Python test modules were executed against temporary fixture repositories:
- test_guard_ffmpegkit_migration.py: 4 passed.
- test_phase0_audit.py: 3 passed.
- Total: 7 passed.

These test only the new audit/guard tooling, not the app QA suite.

## Findings carried forward

- Nine of thirteen declared native operations are dispatched.
- Four Phase 3 operations remain unimplemented: reverse, subtitle burn-in, loudness normalization and image-sequence encoding.
- FFmpegKit remains in the single approved legacy adapter and its AAR/dependency/provenance surfaces remain.
- The configured Android ABI set is arm64-v8a, armeabi-v7a, x86 and x86_64.
- No GitHub Actions workflow files are present on Alpha.

## Remaining acceptance action

Run and archive:

    ./gradlew :app:verifyFfmpegKitMigrationBoundary :app:phase0RepositoryAudit
    ./gradlew :app:assembleQa :app:testQaUnitTest :app:lintQa

Until Android tasks pass, Phase 0 is implemented but not accepted. Do not report the app QA baseline as green without fresh test output.
