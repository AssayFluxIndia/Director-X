package com.directorx.editor.nativeengine

/**
 * Minimal JNI boundary. Feature code must depend on NativeMediaEngine, never
 * on this object. Phase 1 exposes lifecycle and build diagnostics only.
 */
internal object NativeMediaBridge {
    init {
        System.loadLibrary("directorx_media")
    }

    external fun nativeBuildInfo(): String
    external fun nativeCreateJob(): Long
    external fun nativeCancelJob(jobId: Long): Boolean
    external fun nativeReleaseJob(jobId: Long): Boolean

    fun diagnostics(): String = nativeBuildInfo()
}
