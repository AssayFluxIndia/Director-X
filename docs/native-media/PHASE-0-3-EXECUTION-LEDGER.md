# Phase 0–3 Native Media Execution Ledger

## Current architecture

- Android media execution is routed through the Director X native C++/JNI engine.
- FFmpeg C libraries are tracked by `third_party/ffmpeg/native-lock.json` and immutable ABI payloads by `third_party/ffmpeg/LOCKED_ABI_ARTIFACTS.json`.
- No Java command-wrapper AAR, wrapper JNI library, or wrapper build/promotion scripts are part of the application runtime or source tree.
- Production-source enforcement is provided by `scripts/guard_no_legacy_ffmpeg_api.py` and `:app:verifyNoLegacyFfmpegApi`.

## Native operation coverage

The following operations are explicitly deferred:

| Operation | Native implementation status |
|---|---|
| Reverse clip | Deferred |
| Subtitle burn-in | Deferred |
| Loudness normalization | Deferred |
| Image-sequence encoding | Deferred |

Other operations must still satisfy codec/container, SAF, cancellation, resource-bound, output-atomicity, and device-parity requirements before production acceptance.

## Required engineering gates

1. Keep operation contracts, Kotlin dispatch, JNI declarations, and C++ entry points in parity.
2. Preserve bounded memory use, cancellation, error propagation, and atomic output behavior.
3. Validate each supported ABI and real-device media behavior.
4. Keep the FFmpeg security lock, source notices, and advisory review current.
5. Do not report a deferred operation as complete merely because a filter or library capability is present.

## Verification commands

```sh
python3 scripts/guard_no_legacy_ffmpeg_api.py
python3 scripts/phase0_audit.py --output-dir app/build/reports/phase0 --check
./gradlew :app:verifyNoLegacyFfmpegApi :app:phase0RepositoryAudit
./gradlew :app:assembleQa :app:testQaUnitTest :app:lintQa
```

Builds and tests have not been run as part of the wrapper-removal change.
