package com.directorx.editor.nativeengine

import android.content.Context
import android.net.Uri
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Native operations that are ready for explicit use.
 *
 * SAF inputs are staged into app-private cache first. This deliberately handles
 * providers whose descriptors are pipes or do not implement reliable seeking.
 * Outputs are written beside the destination and atomically renamed only after
 * FFmpeg has completed and produced a non-empty artifact.
 */
class NativeMediaOperations(context: Context) {
    private val appContext = context.applicationContext

    suspend fun streamCopyTrim(
        input: NativeMediaSource,
        startMs: Long,
        endMs: Long,
        output: File,
        overwrite: Boolean = true,
    ): File {
        require(startMs >= 0L && endMs > startMs) { "Invalid trim range" }
        val parent = output.absoluteFile.parentFile
            ?: throw IOException("Output must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Unable to create output directory")
        if (!parent.isDirectory) throw IOException("Output parent is not a directory")
        if (output.exists() && !overwrite) throw IOException("Output already exists and overwrite is disabled")

        val inputFile = when (input) {
            is NativeMediaSource.FilePath -> File(input.absolutePath).also {
                require(it.isAbsolute && it.isFile && it.canRead()) { "Input file is unavailable" }
            }
            is NativeMediaSource.ContentUri -> null
        }
        if (inputFile != null && runCatching { inputFile.canonicalFile == output.canonicalFile }.getOrDefault(true)) {
            throw IllegalArgumentException("Input and output must be different files")
        }

        val id = NativeMediaBridge.nativeCreateJob()
        val extension = output.extension.ifBlank { "mp4" }
        val stem = output.nameWithoutExtension.ifBlank { "trim" }
        val temporaryOutput = File(parent, ".$stem.native-$id.$extension")
        val nativeFinished = CompletableDeferred<Unit>()
        val workerDispatched = AtomicBoolean(false)
        var stagedInput: File? = null
        try {
            val actualInput = inputFile ?: stageContentUri((input as NativeMediaSource.ContentUri).uri)
            stagedInput = actualInput
            temporaryOutput.delete()
            val response = runNativeTrim(
                id,
                actualInput.absolutePath,
                temporaryOutput.absolutePath,
                startMs,
                endMs,
                nativeFinished,
                workerDispatched,
            )
            val result = JSONObject(response)
            if (!result.optBoolean("success", false)) {
                val code = result.optInt("errorCode", -1)
                throw NativeMediaException(
                    NativeMediaFailure(
                        code = if (code == -1414092869) "CANCELLED" else "NATIVE_TRIM_FAILED",
                        message = "Native stream-copy trim failed (FFmpeg error $code).",
                        recoverable = true,
                    )
                )
            }
            if (!temporaryOutput.isFile || temporaryOutput.length() <= 0L) {
                throw NativeMediaException(
                    NativeMediaFailure("INVALID_OUTPUT", "Native trim produced no usable output.", true)
                )
            }
            if (overwrite) {
                Os.rename(temporaryOutput.absolutePath, output.absolutePath)
            } else {
                // link(2) creates the final name atomically and fails with EEXIST
                // if another writer created it while the native operation ran.
                Os.link(temporaryOutput.absolutePath, output.absolutePath)
                if (!temporaryOutput.delete()) {
                    // The destination link is already valid; failure to remove the
                    // temporary name is cleanup-only and must not invalidate output.
                }
            }
            return output
        } catch (cancelled: CancellationException) {
            if (workerDispatched.get()) {
                // Keep staged files alive until libavformat has actually exited.
                withContext(NonCancellable) { nativeFinished.await() }
            }
            throw cancelled
        } finally {
            temporaryOutput.delete()
            if (input is NativeMediaSource.ContentUri) stagedInput?.delete()
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }

    suspend fun extractSubtitleTrack(
        input: NativeMediaSource,
        output: File,
        streamIndex: Int = -1,
        overwrite: Boolean = false,
    ): File = withContext(Dispatchers.IO) {
        require(streamIndex >= -1) { "Subtitle stream index must be -1 or a valid stream index" }
        val parent = output.absoluteFile.parentFile ?: throw IOException("Output must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Unable to create output directory")
        if (!parent.isDirectory) throw IOException("Output parent is not a directory")
        if (output.exists() && !overwrite) throw IOException("Output already exists and overwrite is disabled")
        val sourceFile = when (input) {
            is NativeMediaSource.FilePath -> File(input.absolutePath).also {
                require(it.isAbsolute && it.isFile && it.canRead()) { "Input file is unavailable" }
            }
            is NativeMediaSource.ContentUri -> stageContentUri(input.uri)
        }
        val id = NativeMediaBridge.nativeCreateJob()
        val temp = File(parent, ".${output.nameWithoutExtension}.subtitle-$id.${output.extension.ifBlank { "mks" }}")
        try {
            val nativeFinished = CompletableDeferred<Unit>()
            val workerDispatched = AtomicBoolean(false)
            val response = try {
                runNativeSubtitleExtraction(id, sourceFile.absolutePath, temp.absolutePath, streamIndex, nativeFinished, workerDispatched)
            } catch (cancelled: CancellationException) {
                if (workerDispatched.get()) withContext(NonCancellable) { nativeFinished.await() }
                throw cancelled
            }
            if (!JSONObject(response).optBoolean("success", false)) {
                val code = JSONObject(response).optInt("errorCode", -1)
                throw NativeMediaException(NativeMediaFailure("SUBTITLE_EXTRACTION_FAILED", "Native subtitle extraction failed (FFmpeg error $code).", true))
            }
            if (!temp.isFile || temp.length() <= 0L) throw IOException("Native subtitle extraction produced an empty file")
            if (overwrite) Os.rename(temp.absolutePath, output.absolutePath)
            else {
                Os.link(temp.absolutePath, output.absolutePath)
                temp.delete()
            }
            output
        } finally {
            temp.delete()
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }

    private suspend fun runNativeSubtitleExtraction(
        jobId: Long,
        inputPath: String,
        outputPath: String,
        streamIndex: Int,
        nativeFinished: CompletableDeferred<Unit>,
        workerDispatched: AtomicBoolean,
    ): String = suspendCancellableCoroutine { continuation ->
        val cancellationSent = AtomicBoolean(false)
        continuation.invokeOnCancellation {
            if (cancellationSent.compareAndSet(false, true)) {
                runCatching { NativeMediaBridge.nativeCancelJob(jobId) }
            }
        }
        try {
            workerDispatched.set(true)
            Dispatchers.IO.dispatch(continuation.context) {
                try {
                    if (!continuation.isActive) return@dispatch
                    val response = NativeMediaBridge.extractSubtitleTrack(jobId, inputPath, outputPath, streamIndex)
                    if (continuation.isActive) continuation.resume(response)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } finally {
                    nativeFinished.complete(Unit)
                }
            }
        } catch (error: Throwable) {
            nativeFinished.complete(Unit)
            throw error
        }
    }

    suspend fun concatenate(
        inputs: List<NativeMediaSource>,
        output: File,
        overwrite: Boolean = false,
    ): File = withContext(Dispatchers.IO) {
        require(inputs.size >= 2) { "Concatenation requires at least two source files" }
        val parent = output.absoluteFile.parentFile ?: throw IOException("Output must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Unable to create output directory")
        if (!parent.isDirectory) throw IOException("Output parent is not a directory")
        if (output.exists() && !overwrite) throw IOException("Output already exists and overwrite is disabled")
        val staged = mutableListOf<File>()
        val id = NativeMediaBridge.nativeCreateJob()
        val temp = File(parent, ".${output.nameWithoutExtension}.concat-$id.${output.extension.ifBlank { "mp4" }}")
        try {
            for (source in inputs) {
                val file = when (source) {
                    is NativeMediaSource.FilePath -> File(source.absolutePath).also {
                        require(it.isAbsolute && it.isFile && it.canRead()) { "A concatenation source is unavailable" }
                    }
                    is NativeMediaSource.ContentUri -> stageContentUri(source.uri).also(staged::add)
                }
                if (runCatching { file.canonicalFile == output.canonicalFile }.getOrDefault(true)) {
                    throw IllegalArgumentException("An input cannot also be the output file")
                }
                if (source is NativeMediaSource.FilePath) staged.add(file)
            }
            val finished = CompletableDeferred<Unit>()
            val dispatched = AtomicBoolean(false)
            val response = try {
                runNativeConcatenate(id, staged.filter { it.isFile }.map { it.absolutePath }.toTypedArray(), temp.absolutePath, finished, dispatched)
            } catch (cancelled: CancellationException) {
                if (dispatched.get()) withContext(NonCancellable) { finished.await() }
                throw cancelled
            }
            val result = JSONObject(response)
            if (!result.optBoolean("success", false)) {
                val code = result.optInt("errorCode", -1)
                throw NativeMediaException(NativeMediaFailure("CONCATENATION_FAILED", "Native concatenation failed (FFmpeg error $code). Inputs must have matching stream layouts and codec parameters.", true))
            }
            if (!temp.isFile || temp.length() <= 0L) throw IOException("Native concatenation produced an empty output")
            if (overwrite) Os.rename(temp.absolutePath, output.absolutePath)
            else {
                Os.link(temp.absolutePath, output.absolutePath)
                temp.delete()
            }
            output
        } finally {
            temp.delete()
            staged.filter { file -> inputs.any { it is NativeMediaSource.ContentUri } && file.name.startsWith("directorx-native-input-") }.forEach(File::delete)
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }

    private suspend fun runNativeConcatenate(
        jobId: Long,
        inputPaths: Array<String>,
        outputPath: String,
        nativeFinished: CompletableDeferred<Unit>,
        workerDispatched: AtomicBoolean,
    ): String = suspendCancellableCoroutine { continuation ->
        val cancellationSent = AtomicBoolean(false)
        continuation.invokeOnCancellation {
            if (cancellationSent.compareAndSet(false, true)) runCatching { NativeMediaBridge.nativeCancelJob(jobId) }
        }
        try {
            workerDispatched.set(true)
            Dispatchers.IO.dispatch(continuation.context) {
                try {
                    if (!continuation.isActive) return@dispatch
                    val response = NativeMediaBridge.concatenate(jobId, inputPaths, outputPath)
                    if (continuation.isActive) continuation.resume(response)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } finally {
                    nativeFinished.complete(Unit)
                }
            }
        } catch (error: Throwable) {
            nativeFinished.complete(Unit)
            throw error
        }
    }

    suspend fun extractAudioWav(
        input: NativeMediaSource,
        output: File,
        sampleRateHz: Int = 16_000,
        channelCount: Int = 1,
        overwrite: Boolean = false,
    ): File = withContext(Dispatchers.IO) {
        require(sampleRateHz in 8_000..192_000 && channelCount in 1..8) { "Invalid audio output format" }
        val parent = output.absoluteFile.parentFile ?: throw IOException("Output must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Unable to create output directory")
        if (!parent.isDirectory) throw IOException("Output parent is not a directory")
        if (output.exists() && !overwrite) throw IOException("Output already exists and overwrite is disabled")
        val sourceFile = when (input) {
            is NativeMediaSource.FilePath -> File(input.absolutePath).also {
                require(it.isAbsolute && it.isFile && it.canRead()) { "Input file is unavailable" }
            }
            is NativeMediaSource.ContentUri -> stageContentUri(input.uri)
        }
        if (runCatching { sourceFile.canonicalFile == output.canonicalFile }.getOrDefault(true)) {
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            throw IllegalArgumentException("Input and output must be different files")
        }
        val id = NativeMediaBridge.nativeCreateJob()
        val temp = File(parent, ".${output.nameWithoutExtension}.audio-$id.wav")
        try {
            val finished = CompletableDeferred<Unit>()
            val dispatched = AtomicBoolean(false)
            val response = try {
                runNativeAudioWav(id, sourceFile.absolutePath, temp.absolutePath, sampleRateHz, channelCount, rawPcm = false, nativeFinished = finished, workerDispatched = dispatched)
            } catch (cancelled: CancellationException) {
                if (dispatched.get()) withContext(NonCancellable) { finished.await() }
                throw cancelled
            }
            val result = JSONObject(response)
            if (!result.optBoolean("success", false)) {
                val code = result.optInt("errorCode", -1)
                throw NativeMediaException(NativeMediaFailure("AUDIO_EXTRACTION_FAILED", "Native PCM WAV extraction failed (FFmpeg error $code).", true))
            }
            if (!temp.isFile || temp.length() <= 44L) throw IOException("Native audio extraction produced an empty WAV")
            if (overwrite) Os.rename(temp.absolutePath, output.absolutePath)
            else {
                Os.link(temp.absolutePath, output.absolutePath)
                temp.delete()
            }
            output
        } finally {
            temp.delete()
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }

    suspend fun extractAudioPcm16le(
        input: NativeMediaSource,
        output: File,
        sampleRateHz: Int = 16_000,
        channelCount: Int = 1,
        overwrite: Boolean = false,
    ): File = withContext(Dispatchers.IO) {
        require(sampleRateHz in 8_000..192_000 && channelCount in 1..8) { "Invalid PCM output format" }
        val parent = output.absoluteFile.parentFile ?: throw IOException("Output must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Unable to create output directory")
        if (!parent.isDirectory) throw IOException("Output parent is not a directory")
        if (output.exists() && !overwrite) throw IOException("Output already exists and overwrite is disabled")
        val sourceFile = when (input) {
            is NativeMediaSource.FilePath -> File(input.absolutePath).also {
                require(it.isAbsolute && it.isFile && it.canRead()) { "Input file is unavailable" }
            }
            is NativeMediaSource.ContentUri -> stageContentUri(input.uri)
        }
        if (runCatching { sourceFile.canonicalFile == output.canonicalFile }.getOrDefault(true)) {
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            throw IllegalArgumentException("Input and output must be different files")
        }
        val id = NativeMediaBridge.nativeCreateJob()
        val temp = File(parent, ".${output.nameWithoutExtension}.pcm-$id.s16le")
        try {
            val finished = CompletableDeferred<Unit>()
            val dispatched = AtomicBoolean(false)
            val response = try {
                runNativeAudioWav(id, sourceFile.absolutePath, temp.absolutePath, sampleRateHz, channelCount, rawPcm = true, nativeFinished = finished, workerDispatched = dispatched)
            } catch (cancelled: CancellationException) {
                if (dispatched.get()) withContext(NonCancellable) { finished.await() }
                throw cancelled
            }
            val result = JSONObject(response)
            if (!result.optBoolean("success", false)) {
                val code = result.optInt("errorCode", -1)
                throw NativeMediaException(NativeMediaFailure("AUDIO_EXTRACTION_FAILED", "Native PCM16LE extraction failed (FFmpeg error $code).", true))
            }
            if (!temp.isFile || temp.length() <= 0L) throw IOException("Native PCM extraction produced an empty file")
            if (overwrite) Os.rename(temp.absolutePath, output.absolutePath)
            else {
                Os.link(temp.absolutePath, output.absolutePath)
                temp.delete()
            }
            output
        } finally {
            temp.delete()
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }

    private suspend fun runNativeAudioWav(
        jobId: Long,
        inputPath: String,
        outputPath: String,
        sampleRateHz: Int,
        channelCount: Int,
        rawPcm: Boolean,
        nativeFinished: CompletableDeferred<Unit>,
        workerDispatched: AtomicBoolean,
    ): String = suspendCancellableCoroutine { continuation ->
        val cancellationSent = AtomicBoolean(false)
        continuation.invokeOnCancellation {
            if (cancellationSent.compareAndSet(false, true)) runCatching { NativeMediaBridge.nativeCancelJob(jobId) }
        }
        try {
            workerDispatched.set(true)
            Dispatchers.IO.dispatch(continuation.context) {
                try {
                    if (!continuation.isActive) return@dispatch
                    val response = if (rawPcm) NativeMediaBridge.extractAudioPcm16le(jobId, inputPath, outputPath, sampleRateHz, channelCount) else NativeMediaBridge.extractAudioWav(jobId, inputPath, outputPath, sampleRateHz, channelCount)
                    if (continuation.isActive) continuation.resume(response)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } finally {
                    nativeFinished.complete(Unit)
                }
            }
        } catch (error: Throwable) {
            nativeFinished.complete(Unit)
            throw error
        }
    }

    /**
     * Encode interleaved signed 16-bit little-endian PCM into an AAC/M4A file.
     * Input is staged only when supplied through SAF; output is committed by
     * atomic rename after the native muxer has closed and produced data.
     */
    suspend fun encodePcm16leToM4a(
        input: NativeMediaSource,
        output: File,
        sampleRateHz: Int,
        channelCount: Int = 1,
        bitrate: Int = 128_000,
        overwrite: Boolean = false,
    ): File = withContext(Dispatchers.IO) {
        require(sampleRateHz in 8_000..192_000 && channelCount in 1..8)
        require(bitrate in 32_000..512_000)
        val parent = output.absoluteFile.parentFile ?: throw IOException("Output must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Unable to create output directory")
        if (!parent.isDirectory) throw IOException("Output parent is not a directory")
        if (output.exists() && !overwrite) throw IOException("Output already exists and overwrite is disabled")
        val sourceFile = when (input) {
            is NativeMediaSource.FilePath -> File(input.absolutePath).also {
                require(it.isAbsolute && it.isFile && it.canRead() && it.length() > 0L) { "PCM input is unavailable" }
            }
            is NativeMediaSource.ContentUri -> stageContentUri(input.uri)
        }
        if (sourceFile.length() % (channelCount.toLong() * 2L) != 0L) {
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            throw IllegalArgumentException("PCM16LE input length must contain complete interleaved samples")
        }
        if (runCatching { sourceFile.canonicalFile == output.canonicalFile }.getOrDefault(true)) {
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            throw IllegalArgumentException("Input and output must be different files")
        }
        val id = NativeMediaBridge.nativeCreateJob()
        val temp = File(parent, ".${output.nameWithoutExtension}.aac-$id.m4a")
        try {
            val finished = CompletableDeferred<Unit>()
            val dispatched = AtomicBoolean(false)
            val response = try {
                runNativePcmM4a(id, sourceFile.absolutePath, temp.absolutePath, sampleRateHz, channelCount, bitrate, finished, dispatched)
            } catch (cancelled: CancellationException) {
                if (dispatched.get()) withContext(NonCancellable) { finished.await() }
                throw cancelled
            }
            val result = JSONObject(response)
            if (!result.optBoolean("success", false)) {
                val code = result.optInt("errorCode", -1)
                throw NativeMediaException(NativeMediaFailure("PCM_M4A_ENCODING_FAILED", "Native PCM16LE-to-M4A encoding failed (FFmpeg error $code).", true))
            }
            if (!temp.isFile || temp.length() <= 0L) throw IOException("Native AAC encoder produced an empty M4A file")
            if (overwrite) Os.rename(temp.absolutePath, output.absolutePath)
            else {
                Os.link(temp.absolutePath, output.absolutePath)
                temp.delete()
            }
            output
        } finally {
            temp.delete()
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }

    private suspend fun runNativePcmM4a(
        jobId: Long,
        inputPath: String,
        outputPath: String,
        sampleRateHz: Int,
        channelCount: Int,
        bitrate: Int,
        nativeFinished: CompletableDeferred<Unit>,
        workerDispatched: AtomicBoolean,
    ): String = suspendCancellableCoroutine { continuation ->
        val cancellationSent = AtomicBoolean(false)
        continuation.invokeOnCancellation {
            if (cancellationSent.compareAndSet(false, true)) runCatching { NativeMediaBridge.nativeCancelJob(jobId) }
        }
        try {
            workerDispatched.set(true)
            Dispatchers.IO.dispatch(continuation.context) {
                try {
                    if (!continuation.isActive) return@dispatch
                    val response = NativeMediaBridge.encodePcm16leToM4a(
                        jobId, inputPath, outputPath, sampleRateHz, channelCount, bitrate
                    )
                    if (continuation.isActive) continuation.resume(response)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } finally {
                    nativeFinished.complete(Unit)
                }
            }
        } catch (error: Throwable) {
            nativeFinished.complete(Unit)
            throw error
        }
    }

    suspend fun transcodeVideo(
        input: NativeMediaSource,
        output: File,
        targetHeight: Int = 0,
        targetFps: Int = 30,
        overwrite: Boolean = false,
    ): File = withContext(Dispatchers.IO) {
        require(targetHeight == 0 || targetHeight in 144..2160)
        require(targetFps in 1..120)
        val parent = output.absoluteFile.parentFile ?: throw IOException("Output must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Unable to create output directory")
        if (!parent.isDirectory) throw IOException("Output parent is not a directory")
        if (output.exists() && !overwrite) throw IOException("Output already exists and overwrite is disabled")
        val sourceFile = when (input) {
            is NativeMediaSource.FilePath -> File(input.absolutePath).also {
                require(it.isAbsolute && it.isFile && it.canRead()) { "Input file is unavailable" }
            }
            is NativeMediaSource.ContentUri -> stageContentUri(input.uri)
        }
        if (runCatching { sourceFile.canonicalFile == output.canonicalFile }.getOrDefault(true)) {
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            throw IllegalArgumentException("Input and output must be different files")
        }
        val id = NativeMediaBridge.nativeCreateJob()
        val temp = File(parent, ".${output.nameWithoutExtension}.transcode-$id.${output.extension.ifBlank { "mp4" }}")
        try {
            val finished = CompletableDeferred<Unit>()
            val dispatched = AtomicBoolean(false)
            val response = try {
                runNativeTranscodeVideo(id, sourceFile.absolutePath, temp.absolutePath, targetHeight, targetFps, finished, dispatched)
            } catch (cancelled: CancellationException) {
                if (dispatched.get()) withContext(NonCancellable) { finished.await() }
                throw cancelled
            }
            val result = JSONObject(response)
            if (!result.optBoolean("success", false)) {
                val code = result.optInt("errorCode", -1)
                throw NativeMediaException(NativeMediaFailure("VIDEO_TRANSCODE_FAILED", "Native video transcode failed (FFmpeg error $code).", true))
            }
            if (!temp.isFile || temp.length() <= 0L) throw IOException("Native video transcode produced an empty output")
            if (overwrite) Os.rename(temp.absolutePath, output.absolutePath)
            else {
                Os.link(temp.absolutePath, output.absolutePath)
                temp.delete()
            }
            output
        } finally {
            temp.delete()
            if (input is NativeMediaSource.ContentUri) sourceFile.delete()
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }

    private suspend fun runNativeTranscodeVideo(
        jobId: Long,
        inputPath: String,
        outputPath: String,
        targetHeight: Int,
        targetFps: Int,
        nativeFinished: CompletableDeferred<Unit>,
        workerDispatched: AtomicBoolean,
    ): String = suspendCancellableCoroutine { continuation ->
        val cancellationSent = AtomicBoolean(false)
        continuation.invokeOnCancellation {
            if (cancellationSent.compareAndSet(false, true)) runCatching { NativeMediaBridge.nativeCancelJob(jobId) }
        }
        try {
            workerDispatched.set(true)
            Dispatchers.IO.dispatch(continuation.context) {
                try {
                    if (!continuation.isActive) return@dispatch
                    val response = NativeMediaBridge.transcodeVideo(jobId, inputPath, outputPath, targetHeight, targetFps)
                    if (continuation.isActive) continuation.resume(response)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } finally {
                    nativeFinished.complete(Unit)
                }
            }
        } catch (error: Throwable) {
            nativeFinished.complete(Unit)
            throw error
        }
    }

    private suspend fun stageContentUri(uri: Uri): File = withContext(Dispatchers.IO) {
        val staged = File.createTempFile("directorx-native-input-", ".media", appContext.cacheDir)
        try {
            val source = appContext.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open selected media document")
            source.use { input ->
                staged.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count > 0) output.write(buffer, 0, count)
                    }
                }
            }
            if (staged.length() <= 0L) throw IOException("Selected media document is empty")
            staged
        } catch (error: Throwable) {
            staged.delete()
            throw error
        }
    }

    private suspend fun runNativeTrim(
        jobId: Long,
        inputPath: String,
        outputPath: String,
        startMs: Long,
        endMs: Long,
        nativeFinished: CompletableDeferred<Unit>,
        workerDispatched: AtomicBoolean,
    ): String = suspendCancellableCoroutine { continuation ->
        val cancellationSent = AtomicBoolean(false)
        continuation.invokeOnCancellation {
            if (cancellationSent.compareAndSet(false, true)) {
                runCatching { NativeMediaBridge.nativeCancelJob(jobId) }
            }
        }
        try {
            workerDispatched.set(true)
            Dispatchers.IO.dispatch(continuation.context) {
                try {
                    if (!continuation.isActive) return@dispatch
                    val response = NativeMediaBridge.streamCopyTrim(
                        jobId, inputPath, outputPath, startMs, endMs
                    )
                    if (continuation.isActive) continuation.resume(response)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } finally {
                    nativeFinished.complete(Unit)
                }
            }
        } catch (error: Throwable) {
            nativeFinished.complete(Unit)
            throw error
        }
    }
}
