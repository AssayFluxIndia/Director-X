# Phase 3 native operations — implementation status

## Native C++ runtime and supported operations

The application uses the standalone FFmpeg C shared libraries through Director X JNI. The FFmpegKit AAR, Java API, and JNI wrapper are removed. Production Kotlin source must not import or reflectively load FFmpegKit classes, and no command-string execution fallback is retained.

The typed native dispatcher currently supports PROBE, STREAM_COPY_TRIM, EXTRACT_SUBTITLES, CONCATENATE, EXTRACT_AUDIO_WAV, EXTRACT_AUDIO_PCM_S16LE, ENCODE_PCM_M4A, CREATE_EDITING_PROXY, and NORMALIZE_FRAME_RATE. These operations use the standalone C runtime and their existing operation-specific SAF staging, cancellation, temporary-output, and atomic-publication policies. Runtime parity and full Android acceptance remain separate validation gates.

## Deferred native operations — explicitly documented for follow-up

The following four operations are intentionally deferred. Their public compatibility entry points fail closed and do not invoke an alternate FFmpeg runtime. They must be implemented in C++/JNI, exposed through NativeMediaBridge and NativeMediaOperations, dispatched by NativeMediaEngineImpl, and then migrated through their production consumers.

1. **Reverse clip (video and audio).** Decode the selected trim range, buffer or spool frames under a bounded memory policy, emit video frames in reverse presentation order, reverse audio samples with correct channel layout/timestamps, preserve optional-audio behavior, encode/mux a valid intermediate, support cancellation, and publish atomically. Validate VFR inputs, long clips, audio/video duration alignment, rotation metadata, and resource exhaustion.
2. **Subtitle burn-in.** Stage local/SAF video and subtitle inputs, configure libavfilter with the enabled libass/subtitles filter, preserve ASS/SSA styling and font fallback, decode/filter/re-encode video while preserving compatible audio, validate subtitle path escaping and fonts, support cancellation, and publish atomically. Validate SRT/VTT/ASS/SSA, Unicode, missing fonts, long subtitles, and videos without audio.
3. **Loudness normalization.** Implement EBU R128 loudness measurement and normalization using the native loudnorm filter or an equivalent libavfilter graph. Define integrated LUFS, true-peak and LRA targets, two-pass analysis policy, clipping behavior, audio-only and video-with-audio handling, metadata preservation, cancellation, and atomic output. Validate quiet/loud material, silence, peaks, channel layouts, and target tolerance.
4. **Image-sequence encoding with audio.** Accept an explicit ordered frame descriptor with timestamps, frame rate, dimensions, and optional source audio/offset/duration. Decode or ingest each image, honor presentation timestamps and gaps/duplicates, encode a video stream, mix/map optional audio correctly, validate image dimensions/formats and sequence bounds, support cancellation, and publish atomically. Validate variable timestamps, single-frame sequences, missing frames, audio offsets, and video-only output.

## Current limitations

- Typed job events report start and terminal completion; fine-grained native progress is not yet available.
- SAF staging exists for the currently implemented operations; SAF output destinations are not yet supported by the typed dispatcher.
- Raw FFmpeg command-string execution has been removed. Callers must use typed native operations.
- The four deferred operations above are not implemented and must not be represented as production-ready functionality.
- No FFmpegKit fallback, Java wrapper, AAR, or wrapper JNI library is retained.

## Phase 3 acceptance gates

- Compile and link the standalone FFmpeg C runtime for all four app ABIs using the preserved locked artifacts.
- Implement the four deferred operations with validation, cancellation, bounded resource use, safe temporary output, and operation-specific errors.
- Add deterministic native/JNI and Android instrumentation coverage for all operations.
- Verify SAF input handling, cancellation, concurrency, cleanup, destination preservation, media metadata, and output parity.
- Run the complete Android unit and instrumentation suites.
- Preserve FFmpeg C library notices, corresponding source information, and license materials independently of the removed FFmpegKit wrapper.

## Phase 4 entry gate

Feature-consumer migration and product-level parity remain required before Phase 4 acceptance. Media3 remains responsible for final composition/export, and Room 3 + SQLite remains unchanged.

## Target architecture alignment

- Kotlin remains the Android UI/UX and platform-permission layer. Feature code consumes typed media contracts rather than constructing FFmpeg commands.
- C++ remains the media data plane: decoding, encoding, frame/audio processing, and native buffer ownership.
- Rust remains a planned security/control plane; it is not implemented by this Phase 3 work.
- Python remains a planned AI orchestration layer; it is not integrated by this Phase 3 work.
- Room 3 + SQLite is unchanged.
