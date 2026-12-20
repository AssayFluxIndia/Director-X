package com.directorx.editor.nativeengine

import android.content.Context
import android.net.Uri

/** JNI boundary. Feature code depends on NativeMediaEngine contracts, never this object. */
internal object NativeMediaBridge {
    private val libraryLoaded: Boolean = runCatching {
        System.loadLibrary("directorx_media")
        true
    }.getOrDefault(false)
    external fun nativeBuildInfo(): String
    external fun nativeFilterCapabilities(): String
    external fun nativeCreateJob(): Long
    external fun nativeCancelJob(jobId: Long): Boolean
    external fun nativeReleaseJob(jobId: Long): Boolean
    external fun nativeProbeFile(jobId: Long, absolutePath: String): String
    external fun nativeProbeFd(jobId: Long, fileDescriptor: Int): String
    external fun nativeStreamCopyTrim(jobId: Long, inputPath: String, outputPath: String, startMs: Long, endMs: Long): String
    external fun nativeExtractSubtitleTrack(jobId: Long, inputPath: String, outputPath: String, streamIndex: Int): String
    external fun nativeConcatenate(jobId: Long, inputPaths: Array<String>, outputPath: String): String
    external fun nativeExtractAudioWav(jobId: Long, inputPath: String, outputPath: String, sampleRate: Int, channels: Int): String
    external fun nativeExtractAudioPcm16le(jobId: Long, inputPath: String, outputPath: String, sampleRate: Int, channels: Int): String
    external fun nativeEncodePcm16leToM4a(jobId: Long, inputPath: String, outputPath: String, sampleRate: Int, channels: Int, bitrate: Int): String
    external fun nativeTranscodeVideo(jobId: Long, inputPath: String, outputPath: String, targetHeight: Int, targetFps: Int): String

    fun diagnostics(): String = nativeBuildInfo()

    fun filterCapabilities(): org.json.JSONObject = org.json.JSONObject(nativeFilterCapabilities())

    fun encodePcm16leToM4a(jobId: Long, inputPath: String, outputPath: String, sampleRate: Int, channels: Int, bitrate: Int): String {
        require(inputPath.isNotBlank() && outputPath.isNotBlank())
        require(sampleRate in 8_000..192_000 && channels in 1..8)
        require(bitrate in 32_000..512_000)
        return nativeEncodePcm16leToM4a(jobId, inputPath, outputPath, sampleRate, channels, bitrate)
    }

    fun transcodeVideo(jobId: Long, inputPath: String, outputPath: String, targetHeight: Int, targetFps: Int): String {
        require(inputPath.isNotBlank() && outputPath.isNotBlank())
        require(targetHeight == 0 || targetHeight in 144..2160)
        require(targetFps in 1..120)
        return nativeTranscodeVideo(jobId, inputPath, outputPath, targetHeight, targetFps)
    }

    fun extractAudioPcm16le(jobId: Long, inputPath: String, outputPath: String, sampleRate: Int, channels: Int): String {
        require(inputPath.isNotBlank() && outputPath.isNotBlank())
        require(sampleRate in 8_000..192_000 && channels in 1..8)
        return nativeExtractAudioPcm16le(jobId, inputPath, outputPath, sampleRate, channels)
    }

    fun extractAudioWav(jobId: Long, inputPath: String, outputPath: String, sampleRate: Int, channels: Int): String {
        require(inputPath.isNotBlank() && outputPath.isNotBlank())
        require(sampleRate in 8_000..192_000 && channels in 1..8)
        return nativeExtractAudioWav(jobId, inputPath, outputPath, sampleRate, channels)
    }

    fun concatenate(jobId: Long, inputPaths: Array<String>, outputPath: String): String {
        require(inputPaths.size >= 2 && inputPaths.all { it.isNotBlank() } && outputPath.isNotBlank())
        return nativeConcatenate(jobId, inputPaths, outputPath)
    }

    fun extractSubtitleTrack(jobId: Long, inputPath: String, outputPath: String, streamIndex: Int = -1): String {
        require(inputPath.isNotBlank() && outputPath.isNotBlank())
        require(streamIndex >= -1)
        return nativeExtractSubtitleTrack(jobId, inputPath, outputPath, streamIndex)
    }

    fun isFfmpegLinked(): Boolean = libraryLoaded &&
        runCatching { diagnostics().contains("ffmpeg=c-api-linked") }.getOrDefault(false)

    fun probeFile(jobId: Long, absolutePath: String): String {
        require(absolutePath.isNotBlank()) { "Media path must not be blank" }
        return nativeProbeFile(jobId, absolutePath)
    }

    fun streamCopyTrim(jobId: Long, inputPath: String, outputPath: String, startMs: Long, endMs: Long): String {
        require(inputPath.isNotBlank() && outputPath.isNotBlank())
        require(startMs >= 0L && endMs > startMs)
        return nativeStreamCopyTrim(jobId, inputPath, outputPath, startMs, endMs)
    }

    /** Native duplicates the descriptor; the ParcelFileDescriptor remains Kotlin-owned. */
    fun probeContentUri(context: Context, uri: Uri, jobId: Long): String {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("Unable to open media document")
        return descriptor.use { nativeProbeFd(jobId, it.fd) }
    }
}
