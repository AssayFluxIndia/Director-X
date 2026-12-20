package com.directorx.editor.nativeengine

import android.content.Context
import android.net.Uri

/** JNI boundary. Feature code depends on NativeMediaEngine contracts, never this object. */
internal object NativeMediaBridge {
    init { System.loadLibrary("directorx_media") }
    external fun nativeBuildInfo(): String
    external fun nativeCreateJob(): Long
    external fun nativeCancelJob(jobId: Long): Boolean
    external fun nativeReleaseJob(jobId: Long): Boolean
    external fun nativeProbeFile(jobId: Long, absolutePath: String): String
    external fun nativeProbeFd(jobId: Long, fileDescriptor: Int): String

    fun diagnostics(): String = nativeBuildInfo()

    fun probeFile(jobId: Long, absolutePath: String): String {
        require(absolutePath.isNotBlank()) { "Media path must not be blank" }
        return nativeProbeFile(jobId, absolutePath)
    }

    /** Native duplicates the descriptor; the ParcelFileDescriptor remains Kotlin-owned. */
    fun probeContentUri(context: Context, uri: Uri, jobId: Long): String {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("Unable to open media document")
        return descriptor.use { nativeProbeFd(jobId, it.fd) }
    }
}
