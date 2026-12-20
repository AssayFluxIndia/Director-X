package com.directorx.editor.engine

import android.content.Context
import android.net.Uri
import com.directorx.editor.engine.AppLog
import com.directorx.editor.nativeengine.NativeMediaBridge
import com.directorx.editor.nativeengine.NativeMediaOperations
import com.directorx.editor.nativeengine.NativeMediaSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

internal fun isSupportedEditingProxyMimeType(mimeType: String?): Boolean =
    mimeType == "video/avc" || mimeType == "video/hevc"

internal fun buildEditingProxyArguments(
    inputPath: String,
    outputPath: String,
    targetHeight: Int,
    videoEncoder: String,
    includeAudio: Boolean,
): List<String> {
    val height = (targetHeight.coerceIn(ProxyResolutionPolicy.MIN_PROXY_HEIGHT, 2160) / 2) * 2
    require(height >= ProxyResolutionPolicy.MIN_PROXY_HEIGHT)
    require(inputPath.isNotBlank() && outputPath.isNotBlank() && videoEncoder.isNotBlank())
    return buildList {
        addAll(listOf("-y", "-i", inputPath, "-map", "0:v:0"))
        if (includeAudio) addAll(listOf("-map", "0:a:0?"))
        addAll(listOf("-vf", "scale=-2:$height:flags=lanczos"))
        addAll(listOf("-c:v", videoEncoder, "-pix_fmt", "yuv420p"))
        if (includeAudio) addAll(listOf("-c:a", "aac", "-b:a", "128k"))
        addAll(listOf("-movflags", "+faststart", outputPath))
    }
}

/**
 * Compatibility surface for existing feature consumers. All supported media work
 * is delegated to the standalone FFmpeg C/JNI runtime. No command-string runtime,
 * Java wrapper, or implicit legacy fallback exists in this class.
 *
 * Reverse, subtitle burn-in, loudness normalization, and image-sequence encoding
 * deliberately fail closed until their native C++ implementations are added.
 */
@Singleton
class FFmpegEngine @Inject constructor(
    @ApplicationContext private val context: Context
) {
    enum class H264Encoder(val ffmpegName: String, val isGpl: Boolean) {
        MEDIACODEC("h264_mediacodec", false),
        X264("libx264", true),
        MPEG4("mpeg4", false),
    }

    private fun source(uri: Uri): NativeMediaSource =
        if (uri.scheme == "file") NativeMediaSource.FilePath(uri.path ?: uri.toString())
        else NativeMediaSource.ContentUri(uri)

    private fun nativeReady(): Boolean = runCatching { NativeMediaBridge.isFfmpegLinked() }.getOrDefault(false)

    private fun unsupported(operation: String): Boolean {
        AppLog.w(TAG, "$operation is deferred: native C++ implementation is not available; no legacy execution fallback exists")
        return false
    }

    suspend fun execute(command: String, onProgress: (Float) -> Unit = {}): Int {
        AppLog.w(TAG, "Raw FFmpeg command execution was removed; use typed native operations")
        return -1
    }

    suspend fun encodeImageSequenceWithAudio(
        inputUri: Uri, framePattern: String, fps: Int, outputFile: File,
        onProgress: (Float) -> Unit = {},
    ): Boolean = unsupported("Image-sequence encoding with audio")

    suspend fun extractAudioToWav(
        inputUri: String, outputFile: File, sampleRate: Int = 16000, channels: Int = 1,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady()) return@withContext false
        runCatching {
            NativeMediaOperations(context).extractAudioWav(
                NativeMediaSource.FilePath(File(inputUri).absolutePath), outputFile,
                sampleRate.coerceIn(8_000, 192_000), channels.coerceIn(1, 8),
            )
            true
        }.getOrElse { logFailure("WAV extraction", it); false }
    }

    suspend fun extractAudioToWav(
        inputUri: Uri, outputFile: File, sampleRate: Int = 16000, channels: Int = 1,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady()) return@withContext false
        runCatching {
            NativeMediaOperations(context).extractAudioWav(
                source(inputUri), outputFile, sampleRate.coerceIn(8_000, 192_000),
                channels.coerceIn(1, 8),
            )
            true
        }.getOrElse { logFailure("WAV extraction", it); false }
    }

    suspend fun createEditingProxy(
        inputUri: Uri, outputFile: File, targetHeight: Int, onProgress: (Float) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady()) return@withContext false
        runCatching {
            NativeMediaOperations(context).transcodeVideo(
                source(inputUri), outputFile, targetHeight.coerceIn(144, 2160), 30,
            )
            onProgress(1f)
            true
        }.getOrElse { logFailure("Editing proxy transcode", it); false }
    }

    suspend fun reverseClipToFile(
        inputUri: Uri, outputFile: File, trimStartMs: Long = 0L,
        trimEndMs: Long = Long.MAX_VALUE, hasAudio: Boolean = true,
        onProgress: (Float) -> Unit = {},
    ): Boolean = unsupported("Reverse video/audio")

    suspend fun normalizeVideoFrameRate(
        inputUri: Uri, outputFile: File, frameRate: Int, onProgress: (Float) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady()) return@withContext false
        runCatching {
            NativeMediaOperations(context).transcodeVideo(source(inputUri), outputFile, 0, frameRate.coerceIn(1, 120))
            onProgress(1f)
            true
        }.getOrElse { logFailure("Frame-rate normalization", it); false }
    }

    suspend fun extractAudioToPcm16le(
        inputUri: Uri, outputFile: File, sampleRate: Int, channels: Int = 1,
        onProgress: (Float) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady()) return@withContext false
        runCatching {
            NativeMediaOperations(context).extractAudioPcm16le(
                source(inputUri), outputFile, sampleRate.coerceIn(8_000, 192_000),
                channels.coerceIn(1, 8),
            )
            onProgress(1f)
            true
        }.getOrElse { logFailure("PCM extraction", it); false }
    }

    suspend fun encodePcm16leToM4a(
        inputFile: File, outputFile: File, sampleRate: Int, channels: Int = 1,
        bitrate: String = "128k", onProgress: (Float) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady() || !inputFile.isFile || inputFile.length() <= 0L) return@withContext false
        val kbps = bitrate.removeSuffix("k").toIntOrNull()?.times(1000) ?: 128_000
        runCatching {
            NativeMediaOperations(context).encodePcm16leToM4a(
                NativeMediaSource.FilePath(inputFile.absolutePath), outputFile,
                sampleRate.coerceIn(8_000, 192_000), channels.coerceIn(1, 8),
                kbps.coerceIn(32_000, 512_000),
            )
            onProgress(1f)
            true
        }.getOrElse { logFailure("PCM-to-M4A encoding", it); false }
    }

    suspend fun burnSubtitles(
        inputFile: File, subtitleFile: File, outputFile: File, onProgress: (Float) -> Unit = {},
    ): Boolean = unsupported("Subtitle burn-in")

    suspend fun extractSubtitleTrack(
        inputUri: Uri, trackIndex: Int, format: MetadataSidecarFormat, outputFile: File,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady() || trackIndex < 0 ||
            format !in setOf(MetadataSidecarFormat.VTT, MetadataSidecarFormat.SRT)
        ) return@withContext false
        runCatching {
            NativeMediaOperations(context).extractSubtitleTrack(source(inputUri), outputFile, trackIndex)
            true
        }.getOrElse { logFailure("Subtitle extraction", it); false }
    }

    suspend fun normalizeLoudness(
        inputFile: File, outputFile: File, targetLufs: Float = -14f,
        truePeakDb: Float = -1f, onProgress: (Float) -> Unit = {},
    ): Boolean = unsupported("Loudness normalization")

    fun isAvailable(): Boolean = nativeReady()

    suspend fun preferredIntermediateEncoder(): H264Encoder = H264Encoder.MPEG4

    internal fun encoderAttempts(preferred: H264Encoder): List<H264Encoder> =
        listOf(preferred, H264Encoder.MPEG4).distinct()

    internal fun intermediateQualityArgs(encoder: H264Encoder): List<String> = when (encoder) {
        H264Encoder.X264 -> listOf("-preset", "fast", "-crf", "18")
        H264Encoder.MEDIACODEC -> listOf("-b:v", "20M")
        H264Encoder.MPEG4 -> listOf("-b:v", "24M")
    }

    suspend fun streamCopyTrim(
        inputUri: Uri, startMs: Long, endMs: Long, outputPath: String,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady() || startMs < 0L || endMs <= startMs) return@withContext false
        runCatching {
            NativeMediaOperations(context).streamCopyTrim(
                source(inputUri), startMs, endMs, File(outputPath),
            )
            true
        }.getOrElse { logFailure("Stream-copy trim", it); false }
    }

    suspend fun concat(
        inputFiles: List<File>, outputFile: File, onProgress: (Float) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        if (!nativeReady() || inputFiles.size < 2) return@withContext false
        runCatching {
            NativeMediaOperations(context).concatenate(
                inputFiles.map { NativeMediaSource.FilePath(it.absolutePath) }, outputFile,
            )
            onProgress(1f)
            true
        }.getOrElse { logFailure("Native concatenation", it); false }
    }

    private fun logFailure(operation: String, error: Throwable) {
        if (error is CancellationException) throw error
        AppLog.e(TAG, "$operation failed in native media runtime", error)
    }

    internal fun escapeFilterPath(path: String): String = Companion.escapeFilterPath(path)
    internal fun escapeConcatPath(path: String): String = Companion.escapeConcatPath(path)
    internal fun msToSeconds(ms: Long): String = Companion.msToSeconds(ms)

    companion object {
        private const val TAG = "NativeMediaCompatibility"

        fun escapeFilterPath(path: String): String = path
            .replace("\\", "\\\\").replace(":", "\\:")
            .replace("'", "\\'").replace("[", "\\[")
            .replace("]", "\\]").replace(",", "\\,").replace(";", "\\;")

        fun subtitleFilter(subtitlePath: String): String =
            "subtitles=${escapeFilterPath(subtitlePath)}:" +
                "fontsdir=${escapeFilterPath(CaptionFontFallbackPolicy.ANDROID_SYSTEM_FONT_DIRECTORY)}"

        fun escapeConcatPath(path: String): String = path.replace("'", "'\\''")
        fun msToSeconds(ms: Long): String = String.format(Locale.US, "%.3f", ms / 1000.0)

        fun buildAtempoChain(speed: Float): String {
            val parts = mutableListOf<String>()
            var remaining = speed.toDouble().coerceIn(0.25, 16.0)
            while (remaining > 2.0) { parts.add("atempo=2.0"); remaining /= 2.0 }
            while (remaining < 0.5) { parts.add("atempo=0.5"); remaining /= 0.5 }
            parts.add("atempo=${String.format(Locale.US, "%.4f", remaining)}")
            return parts.joinToString(",")
        }
    }
}
