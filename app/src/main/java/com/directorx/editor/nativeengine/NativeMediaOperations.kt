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
