package com.directorx.editor.nativeengine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal suspend fun executeNativeProbe(
    context: Context,
    source: NativeMediaSource,
    jobId: Long,
): NativeMediaResult = withContext(Dispatchers.IO) {
    val payload = when (source) {
        is NativeMediaSource.FilePath -> NativeMediaBridge.probeFile(jobId, source.absolutePath)
        is NativeMediaSource.ContentUri -> NativeMediaBridge.probeContentUri(context, source.uri, jobId)
    }
    val json = JSONObject(payload)
    if (!json.optBoolean("success", false)) {
        val code = json.optInt("errorCode", -1)
        throw NativeMediaException(
            NativeMediaFailure(
                code = if (code == -1414092869) "CANCELLED" else "NATIVE_PROBE_FAILED",
                message = if (code == -1414092869) "Media inspection was cancelled." else "Unable to inspect this media file (native error $code).",
                recoverable = true,
            )
        )
    }
    NativeMediaResult(
        output = null,
        durationMs = json.optLong("durationMs", -1L).takeIf { it >= 0L },
        videoWidth = json.optInt("width", 0).takeIf { it > 0 },
        videoHeight = json.optInt("height", 0).takeIf { it > 0 },
        hasVideo = json.optBoolean("hasVideo", false),
        hasAudio = json.optBoolean("hasAudio", false),
    )
}
