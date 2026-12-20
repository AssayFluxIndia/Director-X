package com.directorx.editor.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeMediaBridgeInstrumentationTest {
    @Test fun nativeLibraryLoadsAndReportsPhaseThreeBuild() {
        val info = NativeMediaBridge.diagnostics()
        assertTrue(info.contains("DirectorXNativeMedia/0.3.1"))
        assertTrue(info.contains("phase=3"))
        assertTrue(info.contains("jni=ready"))
    }
    @Test fun nativeJobLifecycleSupportsCancelAndRelease() {
        val id = NativeMediaBridge.nativeCreateJob()
        assertTrue(id > 0L)
        assertTrue(NativeMediaBridge.nativeCancelJob(id))
        assertTrue(NativeMediaBridge.nativeReleaseJob(id))
    }
    @Test fun releasedJobCannotBeCancelledAgain() {
        val id = NativeMediaBridge.nativeCreateJob()
        assertTrue(NativeMediaBridge.nativeReleaseJob(id))
        try {
            NativeMediaBridge.nativeCancelJob(id)
            throw AssertionError("Expected unknown-job validation")
        } catch (_: IllegalArgumentException) { }
    }
    @Test fun nativeProbeReturnsStructuredFailureForMissingInput() {
        val result = NativeMediaBridge.probeFile("/data/user/0/com.directorx.editor/cache/missing-directorx.mp4")
        assertTrue(result.contains("\\"success\\":false"))
        assertFalse(result.contains("Exception"))
    }
    @Test fun nativeProbeRejectsInvalidSafDescriptor() {
        try {
            NativeMediaBridge.nativeProbeFd(-1)
            throw AssertionError("Expected invalid descriptor validation")
        } catch (_: IllegalArgumentException) { }
    }
}
