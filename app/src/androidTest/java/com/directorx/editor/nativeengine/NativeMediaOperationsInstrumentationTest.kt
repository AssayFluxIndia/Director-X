package com.directorx.editor.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class NativeMediaOperationsInstrumentationTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun streamCopyTrimRejectsInvalidRangeBeforeNativeExecution() = runBlocking {
        val output = File(context.cacheDir, "invalid-trim.mp4")
        var rejected = false
        try {
            NativeMediaOperations(context).streamCopyTrim(
                NativeMediaSource.FilePath("/missing/input.mp4"),
                1000L,
                1000L,
                output,
            )
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("invalid trim range must be rejected", rejected)
    }

    @Test fun failedNativeTrimDoesNotReplaceExistingOutput() = runBlocking {
        val output = File(context.cacheDir, "preserve-existing-trim.mp4")
        output.writeText("existing-valid-artifact")
        val before = output.readBytes()
        try {
            NativeMediaOperations(context).streamCopyTrim(
                NativeMediaSource.FilePath("/missing/directorx-source.mp4"),
                0L,
                1000L,
                output,
            )
        } catch (_: Exception) {
        }
        assertEquals(before.toList(), output.readBytes().toList())
        output.delete()
    }
    @Test fun nativeTrimReturnsStructuredFailureForMissingInput() {
        val id = NativeMediaBridge.nativeCreateJob()
        try {
            val output = File(context.cacheDir, "native-trim-missing-${System.nanoTime()}.mp4")
            val response = NativeMediaBridge.streamCopyTrim(
                id,
                File(context.cacheDir, "missing-native-input.mp4").absolutePath,
                output.absolutePath,
                0L,
                1000L,
            )
            assertFalse("missing source must not report success", org.json.JSONObject(response).optBoolean("success", false))
            assertTrue("failed native trim must not create an output", !output.exists())
        } finally {
            NativeMediaBridge.nativeReleaseJob(id)
        }
    }

    @Test fun nativeStreamCopyTrimProducesReadableMp4FromFixture() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "native-trim-source-${System.nanoTime()}.mp4")
        val output = File(context.cacheDir, "native-trim-output-${System.nanoTime()}.mp4")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        try {
            NativeMediaOperations(context).streamCopyTrim(
                NativeMediaSource.FilePath(source.absolutePath),
                250L,
                750L,
                output,
            )
            assertTrue("native trim output missing or empty", output.isFile && output.length() > 0L)
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(output.absolutePath)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                assertTrue("native trim output has no readable duration", duration > 0L)
                assertTrue("native trim output is unexpectedly long: $duration ms", duration <= 1500L)
            } finally {
                retriever.release()
            }
        } finally {
            source.delete()
            output.delete()
        }
    }


    @Test fun typedNativeEngineRunsStreamCopyTrimJob() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "typed-native-trim-source-" + System.nanoTime() + ".mp4")
        val output = File(context.cacheDir, "typed-native-trim-output-" + System.nanoTime() + ".mp4")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val job = NativeMediaEngineImpl(context, engineScope).submit(
                NativeMediaRequest(
                    operation = NativeMediaOperation.STREAM_COPY_TRIM,
                    sources = listOf(NativeMediaSource.FilePath(source.absolutePath)),
                    destination = NativeMediaDestination.FilePath(output.absolutePath),
                    options = NativeMediaOptions(trimStartMs = 250L, trimEndMs = 750L),
                )
            )
            val result = job.await()
            assertTrue("typed trim output missing", output.isFile && output.length() > 0L)
            assertEquals(NativeMediaDestination.FilePath(output.absolutePath), result.output)
            assertTrue("typed trim result should report video", result.hasVideo)
        } finally {
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            source.delete()
            output.delete()
        }
    }

    @Test fun typedNativeEngineProbesFixture() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "typed-native-probe-" + System.nanoTime() + ".mp4")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val job = NativeMediaEngineImpl(context, engineScope).submit(
                NativeMediaRequest(
                    operation = NativeMediaOperation.PROBE,
                    sources = listOf(NativeMediaSource.FilePath(source.absolutePath)),
                )
            )
            val result = job.await()
            assertTrue("typed probe should find video", result.hasVideo)
            assertTrue("typed probe should return dimensions", (result.videoWidth ?: 0) > 0 && (result.videoHeight ?: 0) > 0)
            assertTrue("typed probe should return duration", (result.durationMs ?: 0L) > 0L)
        } finally {
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            source.delete()
        }
    }

    @Test fun typedNativeEngineEncodesPcm16leToReadableM4a() = runBlocking {
        val source = File(context.cacheDir, "pcm-m4a-input-${System.nanoTime()}.s16le")
        val output = File(context.cacheDir, "pcm-m4a-output-${System.nanoTime()}.m4a")
        // 0.75 seconds of mono 48 kHz signed 16-bit silence.
        source.outputStream().use { stream -> stream.write(ByteArray(48_000 * 2 * 3 / 4)) }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val job = NativeMediaEngineImpl(context, engineScope).submit(
                NativeMediaRequest(
                    operation = NativeMediaOperation.ENCODE_PCM_M4A,
                    sources = listOf(NativeMediaSource.FilePath(source.absolutePath)),
                    destination = NativeMediaDestination.FilePath(output.absolutePath),
                    options = NativeMediaOptions(sampleRateHz = 48_000, channelCount = 1),
                )
            )
            val result = job.await()
            assertTrue("AAC/M4A output missing", output.isFile && output.length() > 0L)
            assertEquals(NativeMediaDestination.FilePath(output.absolutePath), result.output)
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(output.absolutePath)
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                assertTrue("M4A duration should be readable", duration > 0L)
            } finally {
                retriever.release()
            }
        } finally {
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            source.delete()
            output.delete()
        }
    }

    @Test fun typedNativeEngineRejectsUnimplementedOperationExplicitly() = runBlocking {
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            try {
                NativeMediaEngineImpl(context, engineScope).submit(
                    NativeMediaRequest(
                        operation = NativeMediaOperation.REVERSE_CLIP,
                        sources = listOf(NativeMediaSource.FilePath("/unused/input.mp4")),
                        destination = NativeMediaDestination.FilePath(File(context.cacheDir, "unused.mp4").absolutePath),
                    )
                )
                throw AssertionError("Unimplemented operation must fail closed")
            } catch (error: NativeMediaException) {
                assertEquals("UNSUPPORTED_OPERATION", error.failure.code)
            }
        } finally {
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test fun trimDoesNotReplaceExistingDestinationWhenOverwriteIsDisabled() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "no-overwrite-source-" + System.nanoTime() + ".mp4")
        val output = File(context.cacheDir, "no-overwrite-destination-" + System.nanoTime() + ".mp4")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        val original = "preserve-this-destination".toByteArray()
        output.writeBytes(original)
        try {
            try {
                NativeMediaOperations(context).streamCopyTrim(
                    NativeMediaSource.FilePath(source.absolutePath),
                    250L,
                    750L,
                    output,
                    overwrite = false,
                )
                throw AssertionError("Existing output must not be replaced")
            } catch (_: java.io.IOException) {
            }
            assertEquals(original.toList(), output.readBytes().toList())
        } finally {
            source.delete()
            output.delete()
        }
    }


    @Test fun typedNativeEngineConcatenatesMatchingMediaStreams() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "native-concat-source-${System.nanoTime()}.mp4")
        val output = File(context.cacheDir, "native-concat-output-${System.nanoTime()}.mp4")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val job = NativeMediaEngineImpl(context, engineScope).submit(
                NativeMediaRequest(
                    operation = NativeMediaOperation.CONCATENATE,
                    sources = listOf(
                        NativeMediaSource.FilePath(source.absolutePath),
                        NativeMediaSource.FilePath(source.absolutePath),
                    ),
                    destination = NativeMediaDestination.FilePath(output.absolutePath),
                )
            )
            val result = job.await()
            assertTrue("concatenated output missing", output.isFile && output.length() > 0L)
            assertEquals(NativeMediaDestination.FilePath(output.absolutePath), result.output)
            assertTrue("concatenated output should contain video", result.hasVideo)
        } finally {
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            source.delete()
            output.delete()
        }
    }

    @Test fun nativeSubtitleExtractionFailsClosedWhenFixtureHasNoSubtitleStream() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "native-subtitle-source-${System.nanoTime()}.mp4")
        val output = File(context.cacheDir, "native-subtitle-output-${System.nanoTime()}.srt")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        val id = NativeMediaBridge.nativeCreateJob()
        try {
            val response = NativeMediaBridge.extractSubtitleTrack(
                id, source.absolutePath, output.absolutePath, -1
            )
            assertFalse("source without subtitles must fail", org.json.JSONObject(response).optBoolean("success", false))
            assertFalse("failed extraction must not publish an output", output.exists())
        } finally {
            NativeMediaBridge.nativeReleaseJob(id)
            source.delete()
            output.delete()
        }
    }


    @Test fun typedNativeEngineExtractsPcmWavWhenFixtureHasAudio() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "native-wav-source-${System.nanoTime()}.mp4")
        val output = File(context.cacheDir, "native-wav-output-${System.nanoTime()}.wav")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val probeId = NativeMediaBridge.nativeCreateJob()
            val hasAudio = try {
                val probe = org.json.JSONObject(NativeMediaBridge.probeFile(probeId, source.absolutePath))
                probe.optBoolean("hasAudio", false)
            } finally {
                NativeMediaBridge.nativeReleaseJob(probeId)
            }
            org.junit.Assume.assumeTrue("trim-boundary fixture has no audio stream", hasAudio)
            val job = NativeMediaEngineImpl(context, engineScope).submit(
                NativeMediaRequest(
                    operation = NativeMediaOperation.EXTRACT_AUDIO_WAV,
                    sources = listOf(NativeMediaSource.FilePath(source.absolutePath)),
                    destination = NativeMediaDestination.FilePath(output.absolutePath),
                    options = NativeMediaOptions(sampleRateHz = 16_000, channelCount = 1),
                )
            )
            val result = job.await()
            assertTrue("WAV output missing or empty", output.isFile && output.length() > 44L)
            assertTrue("WAV result should expose audio", result.hasAudio)
        } finally {
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            source.delete()
            output.delete()
        }
    }


    @Test fun typedNativeEngineExtractsRawPcm16leWhenFixtureHasAudio() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "native-pcm-source-${System.nanoTime()}.mp4")
        val output = File(context.cacheDir, "native-pcm-output-${System.nanoTime()}.s16le")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val probeId = NativeMediaBridge.nativeCreateJob()
            val hasAudio = try {
                org.json.JSONObject(NativeMediaBridge.probeFile(probeId, source.absolutePath)).optBoolean("hasAudio", false)
            } finally {
                NativeMediaBridge.nativeReleaseJob(probeId)
            }
            org.junit.Assume.assumeTrue("trim-boundary fixture has no audio stream", hasAudio)
            val job = NativeMediaEngineImpl(context, engineScope).submit(
                NativeMediaRequest(
                    operation = NativeMediaOperation.EXTRACT_AUDIO_PCM_S16LE,
                    sources = listOf(NativeMediaSource.FilePath(source.absolutePath)),
                    destination = NativeMediaDestination.FilePath(output.absolutePath),
                    options = NativeMediaOptions(sampleRateHz = 16_000, channelCount = 1),
                )
            )
            val result = job.await()
            assertTrue("raw PCM output missing or empty", output.isFile && output.length() > 0L)
            assertEquals(0L, output.length() % 2L)
            assertTrue(result.hasAudio)
            assertFalse(result.hasVideo)
        } finally {
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            source.delete()
            output.delete()
        }
    }


    @Test fun typedNativeEngineCreatesProxyAndNormalizesFrameRate() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = File(context.cacheDir, "native-video-source-${System.nanoTime()}.mp4")
        val proxy = File(context.cacheDir, "native-video-proxy-${System.nanoTime()}.mp4")
        val normalized = File(context.cacheDir, "native-video-fps-${System.nanoTime()}.mp4")
        instrumentation.context.assets.open("trim-boundary.mp4").use { input ->
            source.outputStream().use(input::copyTo)
        }
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val proxyJob = NativeMediaEngineImpl(context, engineScope).submit(
                NativeMediaRequest(
                    operation = NativeMediaOperation.CREATE_EDITING_PROXY,
                    sources = listOf(NativeMediaSource.FilePath(source.absolutePath)),
                    destination = NativeMediaDestination.FilePath(proxy.absolutePath),
                    options = NativeMediaOptions(targetHeight = 360, frameRate = 24),
                )
            )
            val proxyResult = proxyJob.await()
            assertTrue("proxy output missing", proxy.isFile && proxy.length() > 0L)
            assertTrue(proxyResult.hasVideo)
            assertTrue((proxyResult.videoHeight ?: Int.MAX_VALUE) <= 360)

            val fpsJob = NativeMediaEngineImpl(context, engineScope).submit(
                NativeMediaRequest(
                    operation = NativeMediaOperation.NORMALIZE_FRAME_RATE,
                    sources = listOf(NativeMediaSource.FilePath(source.absolutePath)),
                    destination = NativeMediaDestination.FilePath(normalized.absolutePath),
                    options = NativeMediaOptions(frameRate = 24),
                )
            )
            val fpsResult = fpsJob.await()
            assertTrue("normalized output missing", normalized.isFile && normalized.length() > 0L)
            assertTrue(fpsResult.hasVideo)
        } finally {
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            source.delete()
            proxy.delete()
            normalized.delete()
        }
    }

}
