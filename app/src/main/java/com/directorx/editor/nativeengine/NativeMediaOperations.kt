package com.directorx.editor.nativeengine

import android.content.Context
import android.net.Uri
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
    ): File {
        require(startMs >= 0L && endMs > startMs) { "Invalid trim range" }
        val parent = output.absoluteFile.parentFile
            ?: throw IOException("Output must have a parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Unable to create output directory")
        if (!parent.isDirectory) throw IOException("Output parent is not a directory")

        val id = NativeMediaBridge.nativeCreateJob()
        val stagedInput = when (input) {
            is NativeMediaSource.FilePath -> File(input.absolutePath).also {
                require(it.isFile && it.canRead()) { "Input file is unavailable" }
            }
            is NativeMediaSource.ContentUri -> stageContentUri(input.uri)
        }
        val temporaryOutput = File(parent, ".${output.name}.native-${id}.tmp")
        val nativeFinished = CompletableDeferred<Unit>()
        try {
            temporaryOutput.delete()
            val response = runNativeTrim(
                id,
                stagedInput.absolutePath,
                temporaryOutput.absolutePath,
                startMs,
                endMs,
                nativeFinished,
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
            // Same-directory rename is atomic on Android's app-private filesystem.
            Os.rename(temporaryOutput.absolutePath, output.absolutePath)
            return output
        } catch (cancelled: CancellationException) {
            // Keep staged files alive until the native worker has actually exited.
            withContext(NonCancellable) { nativeFinished.await() }
            throw cancelled
        } finally {
            temporaryOutput.delete()
            if (input is NativeMediaSource.ContentUri) stagedInput.delete()
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }

    private fun stageContentUri(uri: Uri): File {
        val staged = File.createTempFile("directorx-native-input-", ".media", appContext.cacheDir)
        try {
            val source = appContext.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open selected media document")
            source.use { input ->
                staged.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            if (staged.length() <= 0L) throw IOException("Selected media document is empty")
            return staged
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
    ): String = suspendCancellableCoroutine { continuation ->
        val cancellationSent = AtomicBoolean(false)
        continuation.invokeOnCancellation {
            if (cancellationSent.compareAndSet(false, true)) {
                runCatching { NativeMediaBridge.nativeCancelJob(jobId) }
            }
        }
        try {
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
