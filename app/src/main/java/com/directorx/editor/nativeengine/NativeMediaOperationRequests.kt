package com.directorx.editor.nativeengine

/**
 * Explicit, ordered inputs for image-sequence encoding. Timestamps are relative
 * to the first frame and must be strictly increasing.
 */
data class NativeImageSequenceFrame(
    val source: NativeMediaSource,
    val presentationTimeMs: Long,
) {
    init { require(presentationTimeMs >= 0L) }
}

data class NativeImageSequenceAudio(
    val source: NativeMediaSource,
    val offsetMs: Long = 0L,
    val durationMs: Long? = null,
) {
    init {
        require(offsetMs >= 0L)
        require(durationMs == null || durationMs > 0L)
    }
}

data class NativeImageSequenceDescriptor(
    val frames: List<NativeImageSequenceFrame>,
    val frameRate: Int,
    val width: Int,
    val height: Int,
    val audio: NativeImageSequenceAudio? = null,
) {
    init {
        require(frames.isNotEmpty()) { "An image sequence must contain at least one frame" }
        require(frameRate in 1..120)
        require(width in 1..8192 && height in 1..8192)
        require(frames.zipWithNext().all { (a, b) -> b.presentationTimeMs > a.presentationTimeMs }) {
            "Image-sequence timestamps must be strictly increasing"
        }
        require(frames.all { sourceIsValid(it.source) })
        require(audio == null || sourceIsValid(audio.source))
    }

    private fun sourceIsValid(source: NativeMediaSource): Boolean =
        source !is NativeMediaSource.FilePath || source.absolutePath.isNotBlank()
}

/** Operation-specific request models keep feature code away from generic option bags. */
sealed interface NativeMediaOperationRequest {
    fun toNativeMediaRequest(): NativeMediaRequest

    data class Probe(val source: NativeMediaSource) : NativeMediaOperationRequest {
        override fun toNativeMediaRequest() = NativeMediaRequest(NativeMediaOperation.PROBE, listOf(source))
    }

    data class CreateEditingProxy(
        val source: NativeMediaSource,
        val destination: NativeMediaDestination,
        val targetHeight: Int = 480,
        val frameRate: Int = 30,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        init { require(targetHeight in 144..2160); require(frameRate in 1..120) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.CREATE_EDITING_PROXY, listOf(source), destination,
            NativeMediaOptions(targetHeight = targetHeight, frameRate = frameRate, overwrite = overwrite),
        )
    }

    data class ReverseClip(
        val source: NativeMediaSource,
        val destination: NativeMediaDestination,
        val playbackSpeed: Double = 1.0,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        init { require(playbackSpeed.isFinite() && playbackSpeed > 0.0) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.REVERSE_CLIP, listOf(source), destination,
            NativeMediaOptions(playbackSpeed = playbackSpeed, overwrite = overwrite),
        )
    }

    data class NormalizeFrameRate(
        val source: NativeMediaSource,
        val destination: NativeMediaDestination,
        val frameRate: Int,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        init { require(frameRate in 1..120) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.NORMALIZE_FRAME_RATE, listOf(source), destination,
            NativeMediaOptions(frameRate = frameRate, overwrite = overwrite),
        )
    }

    data class ExtractAudio(
        val source: NativeMediaSource,
        val destination: NativeMediaDestination,
        val format: AudioFormat,
        val sampleRateHz: Int = 16_000,
        val channelCount: Int = 1,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        enum class AudioFormat { WAV, PCM_S16LE }
        init { require(sampleRateHz in 8_000..192_000); require(channelCount in 1..8) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            if (format == AudioFormat.WAV) NativeMediaOperation.EXTRACT_AUDIO_WAV
            else NativeMediaOperation.EXTRACT_AUDIO_PCM_S16LE,
            listOf(source), destination,
            NativeMediaOptions(sampleRateHz = sampleRateHz, channelCount = channelCount, overwrite = overwrite),
        )
    }

    data class EncodePcmToM4a(
        val source: NativeMediaSource,
        val destination: NativeMediaDestination,
        val sampleRateHz: Int,
        val channelCount: Int = 1,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        init { require(sampleRateHz in 8_000..192_000); require(channelCount in 1..8) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.ENCODE_PCM_M4A, listOf(source), destination,
            NativeMediaOptions(sampleRateHz = sampleRateHz, channelCount = channelCount, overwrite = overwrite),
        )
    }

    data class BurnSubtitles(
        val source: NativeMediaSource,
        val subtitleSource: NativeMediaSource,
        val destination: NativeMediaDestination,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.BURN_SUBTITLES, listOf(source), destination,
            NativeMediaOptions(subtitleSource = subtitleSource, overwrite = overwrite),
        )
    }

    data class ExtractSubtitles(
        val source: NativeMediaSource,
        val destination: NativeMediaDestination,
        val streamIndex: Int = -1,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        init { require(streamIndex >= -1) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.EXTRACT_SUBTITLES, listOf(source), destination,
            NativeMediaOptions(overwrite = overwrite, subtitleStreamIndex = streamIndex),
        )
    }

    data class NormalizeLoudness(
        val source: NativeMediaSource,
        val destination: NativeMediaDestination,
        val targetLufs: Double = -16.0,
        val truePeakDb: Double = -1.5,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        init { require(targetLufs.isFinite() && targetLufs in -36.0..-5.0); require(truePeakDb.isFinite() && truePeakDb in -9.0..0.0) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.NORMALIZE_LOUDNESS, listOf(source), destination,
            NativeMediaOptions(targetLufs = targetLufs, truePeakDb = truePeakDb, overwrite = overwrite),
        )
    }

    data class StreamCopyTrim(
        val source: NativeMediaSource,
        val destination: NativeMediaDestination,
        val startMs: Long,
        val endMs: Long,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        init { require(startMs >= 0L && endMs > startMs) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.STREAM_COPY_TRIM, listOf(source), destination,
            NativeMediaOptions(trimStartMs = startMs, trimEndMs = endMs, overwrite = overwrite),
        )
    }

    data class Concatenate(
        val sources: List<NativeMediaSource>,
        val destination: NativeMediaDestination,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        init { require(sources.size >= 2) }
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.CONCATENATE, sources, destination,
            NativeMediaOptions(overwrite = overwrite),
        )
    }

    data class EncodeImageSequence(
        val sequence: NativeImageSequenceDescriptor,
        val destination: NativeMediaDestination,
        val overwrite: Boolean = false,
    ) : NativeMediaOperationRequest {
        override fun toNativeMediaRequest() = NativeMediaRequest(
            NativeMediaOperation.ENCODE_IMAGE_SEQUENCE,
            sequence.frames.map { it.source } + listOfNotNull(sequence.audio?.source),
            destination,
            NativeMediaOptions(frameRate = sequence.frameRate, overwrite = overwrite, imageSequence = sequence),
        )
    }
}

