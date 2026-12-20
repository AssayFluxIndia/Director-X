package com.directorx.editor.nativeengine

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NativeMediaPhase1ContractsTest {
    private val file = NativeMediaSource.FilePath("/tmp/frame.png")
    private val output = NativeMediaDestination.FilePath("/tmp/out.mp4")

    @Test fun typedRequestsMapToStableOperationIds() {
        assertEquals(NativeMediaOperation.PROBE, NativeMediaOperationRequest.Probe(file).toNativeMediaRequest().operation)
        assertEquals(NativeMediaOperation.STREAM_COPY_TRIM,
            NativeMediaOperationRequest.StreamCopyTrim(file, output, 10, 100).toNativeMediaRequest().operation)
        assertEquals(NativeMediaOperation.CONCATENATE,
            NativeMediaOperationRequest.Concatenate(listOf(file, file), output).toNativeMediaRequest().operation)
        assertEquals(NativeMediaOperation.ENCODE_IMAGE_SEQUENCE,
            NativeMediaOperationRequest.EncodeImageSequence(
                NativeImageSequenceDescriptor(listOf(NativeImageSequenceFrame(file, 0)), 30, 1920, 1080),
                output,
            ).toNativeMediaRequest().operation)
    }


    @Test fun operationSpecificSubtitleRequestPreservesStreamSelection() {
        val request = NativeMediaOperationRequest.ExtractSubtitles(file, output, streamIndex = 3).toNativeMediaRequest()
        assertEquals(NativeMediaOperation.EXTRACT_SUBTITLES, request.operation)
        assertEquals(3, request.options.subtitleStreamIndex)
    }

    @Test fun executionTimeoutMustStayWithinSupportedBudget() {
        try {
            NativeMediaRequest(NativeMediaOperation.PROBE, listOf(file), executionTimeoutMs = 999)
            fail("sub-second execution budgets must be rejected")
        } catch (_: IllegalArgumentException) { }
        try {
            NativeMediaRequest(NativeMediaOperation.PROBE, listOf(file), executionTimeoutMs = 3_600_001)
            fail("budgets above one hour must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun genericImageSequenceRequestCannotOmitDescriptor() {
        try {
            NativeMediaRequest(NativeMediaOperation.ENCODE_IMAGE_SEQUENCE, listOf(file), output)
            fail("image sequence requires an explicit descriptor")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun imageSequenceRequiresStrictlyIncreasingPresentationTimes() {
        try {
            NativeImageSequenceDescriptor(
                listOf(NativeImageSequenceFrame(file, 100), NativeImageSequenceFrame(file, 100)),
                30, 1920, 1080,
            )
            fail("duplicate frame timestamps must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun imageSequenceCarriesOptionalAudioDescriptorIntoRequest() {
        val audio = NativeImageSequenceAudio(NativeMediaSource.FilePath("/tmp/music.wav"), 250, 2_000)
        val descriptor = NativeImageSequenceDescriptor(
            listOf(NativeImageSequenceFrame(file, 0), NativeImageSequenceFrame(file, 33)),
            30, 1280, 720, audio,
        )
        val request = NativeMediaOperationRequest.EncodeImageSequence(descriptor, output).toNativeMediaRequest()
        assertSame(descriptor, request.options.imageSequence)
        assertEquals(2, request.sources.size)
    }

    @Test fun terminalJobStateCannotBeOverwritten() {
        val state = NativeMediaJobStateMachine()
        assertTrue(state.transition(NativeMediaJobState.QUEUED))
        assertTrue(state.transition(NativeMediaJobState.RUNNING))
        assertTrue(state.transition(NativeMediaJobState.SUCCEEDED))
        assertFalse(state.transition(NativeMediaJobState.CANCELLED))
        assertFalse(state.transition(NativeMediaJobState.FAILED))
        assertEquals(NativeMediaJobState.SUCCEEDED, state.state)
    }

    @Test fun concurrentSuccessAndCancellationHaveExactlyOneTerminalWinner() {
        repeat(100) {
            val state = NativeMediaJobStateMachine()
            state.transition(NativeMediaJobState.QUEUED)
            state.transition(NativeMediaJobState.RUNNING)
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val success = pool.submit<Boolean> { start.await(); state.transition(NativeMediaJobState.SUCCEEDED) }
                val cancel = pool.submit<Boolean> {
                    start.await()
                    state.transition(NativeMediaJobState.CANCELLING)
                    state.transition(NativeMediaJobState.CANCELLED)
                }
                start.countDown()
                success.get(2, TimeUnit.SECONDS)
                cancel.get(2, TimeUnit.SECONDS)
                assertTrue(state.isTerminal)
                assertTrue(state.state == NativeMediaJobState.SUCCEEDED || state.state == NativeMediaJobState.CANCELLED)
            } finally {
                pool.shutdownNow()
            }
        }
    }
}
