package com.directorx.editor.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeMediaBridgeInstrumentationTest {

    @Test
    fun nativeLibraryLoadsAndReportsPhaseOneBuild() {
        val info = NativeMediaBridge.diagnostics()
        assertTrue(info.contains("DirectorXNativeMedia/0.1.0"))
        assertTrue(info.contains("jni=ready"))
        assertTrue(info.contains("ffmpeg=not-linked"))
    }

    @Test
    fun nativeJobLifecycleSupportsCancelAndRelease() {
        val id = NativeMediaBridge.nativeCreateJob()
        assertTrue(id > 0L)
        assertTrue(NativeMediaBridge.nativeCancelJob(id))
        assertTrue(NativeMediaBridge.nativeReleaseJob(id))
    }

    @Test
    fun releasedJobCannotBeCancelledAgain() {
        val id = NativeMediaBridge.nativeCreateJob()
        assertTrue(NativeMediaBridge.nativeReleaseJob(id))

        try {
            NativeMediaBridge.nativeCancelJob(id)
            throw AssertionError("Expected unknown-job validation")
        } catch (_: IllegalArgumentException) {
            // Expected: native handles cannot be used after release.
        }
    }
}
