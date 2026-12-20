package com.directorx.editor.nativeengine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Native media metadata probe for app paths and seekable SAF documents.
 * This adapter does not redirect editing operations to an incomplete backend.
 */
class NativeMediaProbe {
    suspend fun probe(context: Context, source: NativeMediaSource): NativeMediaResult =
        withContext(Dispatchers.IO) {
            val payload = when (source) {
                is NativeMediaSource.FilePath -> NativeMediaBridge.probeFile(source.absolutePath)
                is NativeMediaSource.ContentUri -> NativeMediaBridge.probeContentUri(context, source.uri)
            }
            val json = JSONObject(payload)
            if (!json.optBoolean("success", false)) {
                val code = json.optInt("errorCode", -1)
                throw NativeMediaException(
                    NativeMediaFailure(
                        code = "NATIVE_PROBE_FAILED",
                        message = "Unable to inspect this media file (native error $code).",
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
}
