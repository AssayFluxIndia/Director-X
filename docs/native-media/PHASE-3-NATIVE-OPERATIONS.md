# Phase 3 native operations — implementation status

## Delivered in this vertical slice

- Native FFmpeg C-library linkage is enabled when all six pinned runtime libraries and configured headers are installed for the active ABI.
- JNI media probing uses libavformat and returns structured media metadata.
- SAF document probing opens a ParcelFileDescriptor in Kotlin and passes its descriptor to native code. Native duplicates the descriptor and never closes Kotlin's original descriptor.
- Native custom AVIO uses pread and explicit seek/size callbacks. It accepts regular seekable files only; pipe-like or non-seekable providers fail explicitly rather than being treated as paths.
- The Kotlin NativeMediaProbe adapter runs on Dispatchers.IO and maps the response to NativeMediaResult.
- Existing editing operations remain on FFmpegKit until each native replacement has behavioral parity.

## Not yet delivered

The current native job registry is lifecycle scaffolding, not an asynchronous execution scheduler. Progress callbacks, cancellation of in-flight demux/decode, output descriptors, non-seekable SAF staging, and the 12 media transformations beyond probing remain outstanding. Existing FFmpegEngine consumers have not been migrated. FFmpegKit is intentionally retained.

## Release gates

- Complete and verify the five-variant Phase 2 runtime workflow.
- Build against actual FFmpeg headers and shared objects for all packaged ABIs.
- Run Android instrumentation on API 26+ and a 16 KB page-size device/emulator.
- Add per-operation golden/parity tests before migrating each Kotlin consumer.
- Restore or reconstruct source-offer and license notices deleted during the earlier documentation cleanup; verify the exact LGPL profile, external components and corresponding source before production release.
