package com.directorx.editor.nativeengine

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Typed native media job dispatcher.
 *
 * Only operations with a native implementation and a defined Android I/O
 * policy are admitted here. Unsupported enum values fail closed; no implicit
 * hidden legacy-engine fallback is permitted behind this API.
 */
class NativeMediaEngineImpl(
    context: Context,
    private val scope: CoroutineScope,
) : NativeMediaEngine {
    private val appContext = context.applicationContext
    private val heavyOperationSlots = Semaphore(1)

    override suspend fun submit(request: NativeMediaRequest): NativeMediaJob {
        if (!NativeMediaBridge.isFfmpegLinked()) {
            throw NativeMediaException(
                NativeMediaFailure(
                    code = "NATIVE_RUNTIME_UNAVAILABLE",
                    message = "The native media runtime is not available on this device.",
                    recoverable = true,
                )
            )
        }
        val id = NativeMediaBridge.nativeCreateJob()
        try {
            val operation: suspend () -> NativeMediaResult = when (request.operation) {
                NativeMediaOperation.PROBE -> {
                    requireSources(request, 1)
                    val source = request.sources.single()
                    val task: suspend () -> NativeMediaResult = {
                        executeNativeProbe(appContext, source, id)
                    }
                    task
                }
                NativeMediaOperation.CREATE_EDITING_PROXY,
                NativeMediaOperation.NORMALIZE_FRAME_RATE -> {
                    requireSources(request, 1)
                    val destination = request.destination as? NativeMediaDestination.FilePath
                        ?: throw invalidRequest("Video transcode requires a file-path destination.")
                    val fps = request.options.frameRate ?: 30
                    val height = if (request.operation == NativeMediaOperation.CREATE_EDITING_PROXY) {
                        request.options.targetHeight ?: 480
                    } else {
                        0
                    }
                    val output = File(destination.absolutePath)
                    if (output.exists() && !request.options.overwrite) {
                        throw invalidRequest("Destination already exists; set overwrite=true to replace it.")
                    }
                    val source = request.sources.single()
                    val task: suspend () -> NativeMediaResult = {
                        NativeMediaOperations(appContext).transcodeVideo(
                            input = source,
                            output = output,
                            targetHeight = height,
                            targetFps = fps,
                            overwrite = request.options.overwrite,
                        )
                        executeNativeProbe(appContext, NativeMediaSource.FilePath(output.absolutePath), id)
                            .copy(output = destination)
                    }
                    task
                }
                NativeMediaOperation.EXTRACT_AUDIO_PCM_S16LE -> {
                    requireSources(request, 1)
                    val destination = request.destination as? NativeMediaDestination.FilePath
                        ?: throw invalidRequest("PCM16LE extraction requires a file-path destination.")
                    val output = File(destination.absolutePath)
                    if (output.exists() && !request.options.overwrite) {
                        throw invalidRequest("Destination already exists; set overwrite=true to replace it.")
                    }
                    val source = request.sources.single()
                    val task: suspend () -> NativeMediaResult = {
                        NativeMediaOperations(appContext).extractAudioPcm16le(
                            input = source,
                            output = output,
                            sampleRateHz = request.options.sampleRateHz ?: 16_000,
                            channelCount = request.options.channelCount ?: 1,
                            overwrite = request.options.overwrite,
                        )
                        NativeMediaResult(destination, null, null, null, false, true)
                    }
                    task
                }
                NativeMediaOperation.ENCODE_PCM_M4A -> {
                    requireSources(request, 1)
                    val destination = request.destination as? NativeMediaDestination.FilePath
                        ?: throw invalidRequest("PCM16LE-to-M4A encoding requires a file-path destination.")
                    val output = File(destination.absolutePath)
                    if (output.exists() && !request.options.overwrite) {
                        throw invalidRequest("Destination already exists; set overwrite=true to replace it.")
                    }
                    val source = request.sources.single()
                    val sampleRate = request.options.sampleRateHz
                        ?: throw invalidRequest("PCM16LE-to-M4A encoding requires sampleRateHz.")
                    val channels = request.options.channelCount ?: 1
                    val task: suspend () -> NativeMediaResult = {
                        NativeMediaOperations(appContext).encodePcm16leToM4a(
                            input = source,
                            output = output,
                            sampleRateHz = sampleRate,
                            channelCount = channels,
                            overwrite = request.options.overwrite,
                        )
                        executeNativeProbe(appContext, NativeMediaSource.FilePath(output.absolutePath), id)
                            .copy(output = destination)
                    }
                    task
                }
                NativeMediaOperation.EXTRACT_AUDIO_WAV -> {
                    requireSources(request, 1)
                    val destination = request.destination as? NativeMediaDestination.FilePath
                        ?: throw invalidRequest("WAV extraction requires a file-path destination.")
                    val output = File(destination.absolutePath)
                    if (output.exists() && !request.options.overwrite) {
                        throw invalidRequest("Destination already exists; set overwrite=true to replace it.")
                    }
                    val source = request.sources.single()
                    val task: suspend () -> NativeMediaResult = {
                        NativeMediaOperations(appContext).extractAudioWav(
                            input = source,
                            output = output,
                            sampleRateHz = request.options.sampleRateHz ?: 16_000,
                            channelCount = request.options.channelCount ?: 1,
                            overwrite = request.options.overwrite,
                        )
                        executeNativeProbe(appContext, NativeMediaSource.FilePath(output.absolutePath), id)
                            .copy(output = destination)
                    }
                    task
                }
                NativeMediaOperation.CONCATENATE -> {
                    if (request.sources.size < 2) throw invalidRequest("Concatenation requires at least two sources.")
                    val destination = request.destination as? NativeMediaDestination.FilePath
                        ?: throw invalidRequest("Concatenation requires a file-path destination.")
                    val output = File(destination.absolutePath)
                    if (output.exists() && !request.options.overwrite) {
                        throw invalidRequest("Destination already exists; set overwrite=true to replace it.")
                    }
                    val task: suspend () -> NativeMediaResult = {
                        NativeMediaOperations(appContext).concatenate(
                            inputs = request.sources,
                            output = output,
                            overwrite = request.options.overwrite,
                        )
                        executeNativeProbe(appContext, NativeMediaSource.FilePath(output.absolutePath), id)
                            .copy(output = destination)
                    }
                    task
                }
                NativeMediaOperation.EXTRACT_SUBTITLES -> {
                    requireSources(request, 1)
                    val destination = request.destination as? NativeMediaDestination.FilePath
                        ?: throw invalidRequest("Subtitle extraction requires a file-path destination.")
                    val output = File(destination.absolutePath)
                    if (output.exists() && !request.options.overwrite) {
                        throw invalidRequest("Destination already exists; set overwrite=true to replace it.")
                    }
                    val source = request.sources.single()
                    val task: suspend () -> NativeMediaResult = {
                        NativeMediaOperations(appContext).extractSubtitleTrack(
                            input = source,
                            output = output,
                            streamIndex = -1,
                            overwrite = request.options.overwrite,
                        )
                        NativeMediaResult(
                            output = destination,
                            durationMs = null,
                            videoWidth = null,
                            videoHeight = null,
                            hasVideo = false,
                            hasAudio = false,
                        )
                    }
                    task
                }
                NativeMediaOperation.STREAM_COPY_TRIM -> {
                    requireSources(request, 1)
                    val startMs = request.options.trimStartMs
                        ?: throw invalidRequest("Stream-copy trim requires trimStartMs.")
                    val endMs = request.options.trimEndMs
                        ?: throw invalidRequest("Stream-copy trim requires trimEndMs.")
                    val destination = request.destination as? NativeMediaDestination.FilePath
                        ?: throw invalidRequest("Stream-copy trim requires a file-path destination.")
                    val output = File(destination.absolutePath)
                    if (output.exists() && !request.options.overwrite) {
                        throw invalidRequest("Destination already exists; set overwrite=true to replace it.")
                    }
                    val source = request.sources.single()
                    val task: suspend () -> NativeMediaResult = {
                        NativeMediaOperations(appContext).streamCopyTrim(
                            input = source,
                            startMs = startMs,
                            endMs = endMs,
                            output = output,
                            overwrite = request.options.overwrite,
                        )
                        val inspected = executeNativeProbe(
                            appContext,
                            NativeMediaSource.FilePath(output.absolutePath),
                            id,
                        )
                        inspected.copy(output = destination)
                    }
                    task
                }
                else -> throw NativeMediaException(
                    NativeMediaFailure(
                        code = "UNSUPPORTED_OPERATION",
                        message = "Native operation ${request.operation} has not passed implementation and parity validation.",
                        recoverable = false,
                    )
                )
            }
            return NativeOperationJob(id, scope, request.executionTimeoutMs, heavyOperationSlots) { heavyOperationSlots.withPermit { operation() } }
        } catch (error: Throwable) {
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
            throw error
        }
    }

    private fun requireSources(request: NativeMediaRequest, count: Int) {
        if (request.sources.size != count) {
            throw invalidRequest("${request.operation} requires exactly $count source.")
        }
    }

    private fun invalidRequest(message: String) = NativeMediaException(
        NativeMediaFailure("INVALID_INPUT", message, recoverable = false)
    )
}

private class NativeOperationJob(
    override val id: Long,
    scope: CoroutineScope,
    private val executionTimeoutMs: Long,
    private val heavyOperationSlots: Semaphore,
    operation: suspend () -> NativeMediaResult,
) : NativeMediaJob {
    private val released = AtomicBoolean(false)
    private val lifecycle = NativeMediaJobStateMachine()
    private val mutableEvents = MutableSharedFlow<NativeMediaEvent>(replay = 8, extraBufferCapacity = 16)
    override val events: Flow<NativeMediaEvent> = mutableEvents
    override val state: NativeMediaJobState get() = lifecycle.state

    private fun transition(next: NativeMediaJobState) {
        if (lifecycle.transition(next)) mutableEvents.tryEmit(NativeMediaEvent.StateChanged(next))
    }

    init { transition(NativeMediaJobState.QUEUED) }

    private val work: Deferred<NativeMediaResult> = scope.async(
        context = Dispatchers.IO,
        start = kotlinx.coroutines.CoroutineStart.LAZY,
    ) {
        try {
            transition(NativeMediaJobState.RUNNING)
            mutableEvents.emit(NativeMediaEvent.Progress(0.0, null, null))
            try {
                val result = withTimeout(executionTimeoutMs) { operation() }
                mutableEvents.emit(NativeMediaEvent.Progress(1.0, result.durationMs, result.durationMs))
                transition(NativeMediaJobState.SUCCEEDED)
                result
            } catch (timeout: TimeoutCancellationException) {
                transition(NativeMediaJobState.CANCELLING)
                requestNativeCancellation()
                transition(NativeMediaJobState.FAILED)
                throw NativeMediaException(NativeMediaFailure("EXECUTION_TIMEOUT", "Native media operation exceeded its execution time budget.", true), timeout)
            } catch (cancelled: CancellationException) {
                transition(NativeMediaJobState.CANCELLED)
                throw cancelled
            } catch (error: Throwable) {
                transition(NativeMediaJobState.FAILED)
                throw error
            }
        } finally {
            releaseNativeHandle()
        }
    }

    override suspend fun await(): NativeMediaResult {
        try {
            return work.await()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                requestNativeCancellation()
                transition(NativeMediaJobState.CANCELLING)
                work.cancelAndJoin()
                if (!lifecycle.isTerminal) transition(NativeMediaJobState.CANCELLED)
                releaseNativeHandle()
            }
            throw cancelled
        } finally {
            if (work.isCompleted) releaseNativeHandle()
        }
    }

    override suspend fun cancel() {
        withContext(NonCancellable) {
            if (!work.isCompleted) {
                transition(NativeMediaJobState.CANCELLING)
                requestNativeCancellation()
                work.cancelAndJoin()
                if (!lifecycle.isTerminal) transition(NativeMediaJobState.CANCELLED)
            }
            releaseNativeHandle()
        }
    }

    private fun requestNativeCancellation() {
        if (!released.get()) runCatching { NativeMediaBridge.nativeCancelJob(id) }
    }

    private fun releaseNativeHandle() {
        if (released.compareAndSet(false, true)) {
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }
}
