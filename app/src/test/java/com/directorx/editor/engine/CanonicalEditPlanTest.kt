package com.directorx.editor.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class CanonicalEditPlanTest {
    private fun validPlan() = CanonicalEditPlan(
        schemaVersion = CanonicalEditPlan.CURRENT_SCHEMA_VERSION,
        projectFingerprint = "project-sha256",
        timelineDurationMs = 20_000L,
        clips = listOf(
            CanonicalClipEdit(
                clipId = "clip-1",
                mediaAssetId = "asset-1",
                trackId = "video-1",
                sourceStartMs = 0L,
                sourceEndMs = 5_000L,
                timelineStartMs = 1_000L,
                timelineEndMs = 6_000L,
            )
        ),
    )

    @Test
    fun acceptsVersionedPlanAndReturnsSameValue() {
        val plan = validPlan()
        assertSame(plan, plan.validate())
    }

    @Test
    fun rejectsUnsupportedSchema() {
        assertThrows(IllegalArgumentException::class.java) {
            validPlan().copy(schemaVersion = 99).validate()
        }
    }

    @Test
    fun rejectsDuplicateClipIds() {
        val clip = validPlan().clips.single()
        assertThrows(IllegalArgumentException::class.java) {
            validPlan().copy(clips = listOf(clip, clip.copy(trackId = "video-2"))).validate()
        }
    }

    @Test
    fun rejectsClipBeyondTimeline() {
        val clip = validPlan().clips.single().copy(timelineEndMs = 25_000L)
        assertThrows(IllegalArgumentException::class.java) {
            validPlan().copy(clips = listOf(clip)).validate()
        }
    }

    @Test
    fun rejectsNonFiniteSpeedAndVolume() {
        assertThrows(IllegalArgumentException::class.java) {
            validPlan().copy(clips = listOf(validPlan().clips.single().copy(speed = Float.NaN))).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            validPlan().copy(clips = listOf(validPlan().clips.single().copy(volume = Float.POSITIVE_INFINITY))).validate()
        }
    }
}
