package com.directorx.editor.nativeengine

/** JNI boundary. Feature code depends on NativeMediaEngine contracts, never this object. */
internal object NativeMediaBridge {
    init { System.loadLibrary("directorx_media") }
    external fun nativeBuildInfo(): String
    external fun nativeCreateJob(): Long
    external fun nativeCancelJob(jobId: Long): Boolean
    external fun nativeReleaseJob(jobId: Long): Boolean
    external fun nativeProbeFile(absolutePath: String): String
    fun diagnostics(): String = nativeBuildInfo()
    /** Must be called from an IO dispatcher; returns structured JSON, not FFmpeg logs. */
    fun probeFile(absolutePath: String): String {
        require(absolutePath.isNotBlank()) { "Media path must not be blank" }
        return nativeProbeFile(absolutePath)
    }
}
