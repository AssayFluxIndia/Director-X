package com.directorx.editor.engine

/**
 * Versioned, language-neutral edit-plan contract.
 *
 * This is a proposal format, not an execution API. Callers must validate the
 * plan against the current project snapshot before adapting it to Media3/C++.
 */
data class CanonicalEditPlan(
    val schemaVersion: Int,
    val projectFingerprint: String,
    val timelineDurationMs: Long,
    val clips: List<CanonicalClipEdit>,
) {
    fun validate(): CanonicalEditPlan {
        require(schemaVersion == CURRENT_SCHEMA_VERSION) { "Unsupported edit-plan schema" }
        require(projectFingerprint.isNotBlank()) { "Project fingerprint is required" }
        require(timelineDurationMs in 1L..MAX_TIMELINE_DURATION_MS) {
            "Timeline duration is outside the supported range"
        }
        require(clips.size <= MAX_CLIPS) { "Edit plan contains too many clips" }
        require(clips.map { it.clipId }.toSet().size == clips.size) {
            "Clip IDs must be unique within an edit plan"
        }
        clips.forEach { clip ->
            require(clip.clipId.isNotBlank()) { "Clip ID is required" }
            require(clip.mediaAssetId.isNotBlank()) { "Media asset ID is required" }
            require(clip.trackId.isNotBlank()) { "Track ID is required" }
            require(clip.sourceStartMs >= 0L && clip.sourceEndMs > clip.sourceStartMs) {
                "Source range is invalid"
            }
            require(clip.timelineStartMs >= 0L && clip.timelineEndMs > clip.timelineStartMs) {
                "Timeline range is invalid"
            }
            require(clip.timelineEndMs <= timelineDurationMs) {
                "Clip exceeds the declared timeline duration"
            }
            require(clip.speed.isFinite() && clip.speed in MIN_SPEED..MAX_SPEED) {
                "Clip speed is outside the supported range"
            }
            require(clip.volume.isFinite() && clip.volume in MIN_VOLUME..MAX_VOLUME) {
                "Clip volume is outside the supported range"
            }
            require(clip.sourceEndMs - clip.sourceStartMs <= MAX_SOURCE_RANGE_MS) {
                "Source range exceeds the supported duration"
            }
        }
        return this
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAX_CLIPS = 10_000
        const val MAX_TIMELINE_DURATION_MS = 24L * 60L * 60L * 1_000L
        const val MAX_SOURCE_RANGE_MS = MAX_TIMELINE_DURATION_MS
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 4.0f
        const val MIN_VOLUME = 0.0f
        const val MAX_VOLUME = 4.0f
    }
}

data class CanonicalClipEdit(
    val clipId: String,
    val mediaAssetId: String,
    val trackId: String,
    val sourceStartMs: Long,
    val sourceEndMs: Long,
    val timelineStartMs: Long,
    val timelineEndMs: Long,
    val speed: Float = 1.0f,
    val volume: Float = 1.0f,
)
