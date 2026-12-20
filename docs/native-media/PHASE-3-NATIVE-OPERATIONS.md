# Phase 3 native operations — implementation status

## Implemented native vertical slices

- CMake imports the six pinned FFmpeg C libraries when the per-ABI runtime and headers are installed.
- libavformat probing supports app-accessible file paths and SAF document descriptors.
- A native libavformat stream-copy trim primitive accepts local paths, preserves stream codec parameters, seeks to the nearest prior keyframe, retains video keyframe preroll, adjusts timestamps, and writes a remuxed output with negative-timestamp normalization. It exposes a JNI entry point and validates the requested range.
- `NativeMediaOperations.streamCopyTrim` stages SAF sources (including non-seekable providers), writes to a same-directory temporary output, checks the native result and output length, then atomically replaces the destination. Failed trims preserve an existing destination.
- `FFmpegEngine.streamCopyTrim` now prefers the native operation when the standalone C runtime is present; until the other operations reach parity, its old FFmpegKit implementation remains a temporary fallback when the native runtime is absent.
- SAF input uses ParcelFileDescriptor plus native dup() and custom AVIO read/seek/size callbacks. Kotlin retains ownership of its original descriptor.
- Native job handles use shared ownership so release cannot invalidate an in-flight probe.
- Cancellation reaches libavformat through AVIO read checks and AVFormatContext interrupt callbacks.
- NativeMediaEngineImpl exposes the typed application contract for PROBE, runs work off the main thread, and releases native handles deterministically.
- Unsupported operations fail closed with UNSUPPORTED_OPERATION; they are not silently sent to FFmpegKit through the native interface.
- Existing feature consumers continue to use the known-good FFmpegKit implementation until each operation passes parity.

## Not yet complete

The native engine currently implements PROBE only. It does not yet implement proxy creation, reverse, frame-rate normalization, WAV/PCM extraction, PCM-to-M4A encoding, subtitle burn/extraction, loudness normalization, stream-copy trim, concatenation, or image-sequence encoding. Progress events are not emitted for the probe operation. Non-seekable SAF providers are rejected rather than staged. No editing consumer has been migrated, and FFmpegKit remains packaged.

## Validation gates

- Complete all five Phase 2 ABI builds and publish the standalone C runtime.
- Compile the JNI library against the actual packaged FFmpeg headers and libraries in CI.
- Run the Android instrumentation suite and verify descriptor probing/cancellation on a device.
- Implement each transformation with operation-specific tests and golden parity against the existing FFmpegEngine.
- Migrate Kotlin consumers one operation at a time; remove FFmpegKit only after every dependency has parity coverage.
- Restore/reconstruct the source-offer and license notices deleted during the earlier documentation cleanup and verify the exact native dependency/license inventory before release.
