package com.directorx.editor.nativeengine

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * First production implementation of NativeMediaEngine.
 *
 * Probe is supported by the native FFmpeg C API. Other operations fail closed
 * with UNSUPPORTED_OPERATION until their native implementation and parity tests
 * are landed; they are never silently routed to an incomplete implementation.
 */
class NativeMediaEngineImpl(
    context: Context,
    private val scope: CoroutineScope,
) : NativeMediaEngine {
    private val appContext = context.applicationContext

    override suspend fun submit(request: NativeMediaRequest): NativeMediaJob {
        if (request.operation != NativeMediaOperation.PROBE) {
            throw NativeMediaException(
                NativeMediaFailure(
                    code = "UNSUPPORTED_OPERATION",
                    message = "This native media operation has not passed its implementation and parity tests yet.",
                    recoverable = false,
                )
            )
        }
        if (request.sources.size != 1) {
            throw NativeMediaException(
                NativeMediaFailure(
                    code = "INVALID_INPUT",
                    message = "Native media probing requires exactly one source.",
                    recoverable = false,
                )
            )
        }
        val id = NativeMediaBridge.nativeCreateJob()
        return NativeProbeJob(id, appContext, request.sources.single(), scope)
    }
}

private class NativeProbeJob(
    override val id: Long,
    private val context: Context,
    private val source: NativeMediaSource,
    scope: CoroutineScope,
) : NativeMediaJob {
    private val released = AtomicBoolean(false)
    private val work: Deferred<NativeMediaResult> = scope.async(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
        try {
            executeNativeProbe(context, source, id)
        } finally {
            releaseNativeHandle()
        }
    }

    override val events: Flow<NativeMediaEvent> = emptyFlow()

    override suspend fun await(): NativeMediaResult {
        try {
            return work.await()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                requestNativeCancellation()
                work.cancelAndJoin()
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
                requestNativeCancellation()
                work.cancelAndJoin()
            }
            releaseNativeHandle()
        }
    }

    private fun requestNativeCancellation() {
        if (!released.get()) {
            runCatching { NativeMediaBridge.nativeCancelJob(id) }
        }
    }

    private fun releaseNativeHandle() {
        if (released.compareAndSet(false, true)) {
            runCatching { NativeMediaBridge.nativeReleaseJob(id) }
        }
    }
}
