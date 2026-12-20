package com.directorx.editor.nativeengine

import android.net.Uri
import kotlinx.coroutines.flow.Flow

/**
 * Stable application-facing contract for the Director X native media subsystem.
 *
 * This API intentionally describes media work, not FFmpeg command lines. New
 * operations are added as typed request models and must not expose FFmpeg
 * arguments, native pointers, or JNI implementation details to feature code.
 */
enum class NativeMediaOperation {
    PROBE,
    CREATE_EDITING_PROXY,
    REVERSE_CLIP,
    NORMALIZE_FRAME_RATE,
    EXTRACT_AUDIO_WAV,
    EXTRACT_AUDIO_PCM_S16LE,
    ENCODE_PCM_M4A,
    BURN_SUBTITLES,
    EXTRACT_SUBTITLES,
    NORMALIZE_LOUDNESS,
    STREAM_COPY_TRIM,
    CONCATENATE,
    ENCODE_IMAGE_SEQUENCE,
}

/** A source that the Android layer can authorize and open for native I/O. */
sealed interface NativeMediaSource {
    data class FilePath(val absolutePath: String) : NativeMediaSource
    data class ContentUri(val uri: Uri) : NativeMediaSource
}

/** Destination for generated media. SAF destinations are opened by Kotlin. */
sealed interface NativeMediaDestination {
    data class FilePath(val absolutePath: String) : NativeMediaDestination
    data class ContentUri(val uri: Uri) : NativeMediaDestination
}

/** Codec choices are policy-level values, never raw FFmpeg encoder names. */
enum class NativeVideoCodec { H264, HEVC, MPEG4 }
enum class NativeAudioCodec { AAC, PCM_S16LE, OPUS }

/**
 * Operation options shared by the first native feature set.
 * Null means that the operation's documented default applies.
 */
data class NativeMediaOptions(
    val trimStartMs: Long? = null,
    val trimEndMs: Long? = null,
    val frameRate: Int? = null,
    val targetHeight: Int? = null,
    val playbackSpeed: Double? = null,
    val sampleRateHz: Int? = null,
    val channelCount: Int? = null,
    val targetLufs: Double? = null,
    val truePeakDb: Double? = null,
    val videoCodec: NativeVideoCodec? = null,
    val audioCodec: NativeAudioCodec? = null,
    val subtitleSource: NativeMediaSource? = null,
    val subtitleStreamIndex: Int = -1,
    val expectedDurationMs: Long? = null,
    val overwrite: Boolean = false,
    val imageSequence: NativeImageSequenceDescriptor? = null,
)

/** Immutable request passed from a feature into the native engine. */
data class NativeMediaRequest(
    val operation: NativeMediaOperation,
    val sources: List<NativeMediaSource>,
    val destination: NativeMediaDestination? = null,
    val options: NativeMediaOptions = NativeMediaOptions(),
    val executionTimeoutMs: Long = 30L * 60L * 1000L,
) {
    init {
        require(executionTimeoutMs in 1_000L..3_600_000L) { "Execution timeout must be between 1 second and 1 hour" }
        require(sources.isNotEmpty() || operation == NativeMediaOperation.ENCODE_IMAGE_SEQUENCE) {
            "At least one source is required for this operation"
        }
        require(sources.none { it is NativeMediaSource.FilePath && it.absolutePath.isBlank() }) {
            "Source file paths must not be blank"
        }
        require(destination !is NativeMediaDestination.FilePath || destination.absolutePath.isNotBlank()) {
            "Destination file path must not be blank"
        }
        require(options.trimStartMs == null || options.trimStartMs >= 0L)
        require(options.trimEndMs == null || options.trimEndMs >= 0L)
        require(
            options.trimStartMs == null || options.trimEndMs == null ||
                options.trimEndMs > options.trimStartMs
        ) { "Trim end must be greater than trim start" }
        require(options.frameRate == null || options.frameRate in 1..120)
        require(options.targetHeight == null || options.targetHeight in 144..2160)
        require(options.playbackSpeed == null || options.playbackSpeed.isFinite() && options.playbackSpeed > 0.0)
        require(options.sampleRateHz == null || options.sampleRateHz in 8_000..192_000)
        require(options.channelCount == null || options.channelCount in 1..8)
        require(options.subtitleStreamIndex >= -1)
        require((operation == NativeMediaOperation.ENCODE_IMAGE_SEQUENCE) == (options.imageSequence != null)) {
            "Image-sequence requests require an explicit frame/audio descriptor"
        }
    }
}

sealed interface NativeMediaEvent {
    data class Progress(
        val fraction: Double,
        val processedDurationMs: Long?,
        val totalDurationMs: Long?,
    ) : NativeMediaEvent {
        init { require(fraction.isFinite() && fraction in 0.0..1.0) }
    }

    data class Warning(val code: String, val message: String) : NativeMediaEvent
    data class StateChanged(val state: NativeMediaJobState) : NativeMediaEvent
}

data class NativeMediaResult(
    val output: NativeMediaDestination?,
    val durationMs: Long?,
    val videoWidth: Int?,
    val videoHeight: Int?,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
)

data class NativeMediaFailure(
    val code: String,
    val message: String,
    val recoverable: Boolean,
)

/**
 * A submitted native operation. Events are ordered and may be collected more
 * than once; await() returns the terminal result and cancel() is idempotent.
 */
interface NativeMediaJob {
    val state: NativeMediaJobState
    val id: Long
    val events: Flow<NativeMediaEvent>
    suspend fun await(): NativeMediaResult
    suspend fun cancel()
}

/** Feature-facing abstraction; the JNI implementation is introduced later. */
interface NativeMediaEngine {
    suspend fun submit(request: NativeMediaRequest): NativeMediaJob
}

/** Stable, user-safe failure surface for callers and UI presentation. */
class NativeMediaException(
    val failure: NativeMediaFailure,
    cause: Throwable? = null,
) : Exception(failure.message, cause)
