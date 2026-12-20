package com.directorx.editor.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderAdmissionPolicyTest {
    private val estimate = RenderAdmissionPolicy.Estimate(
        memoryBytes = 100,
        temporaryDiskBytes = 200,
        decoderInstances = 1,
        encoderInstances = 1,
        aiMemoryBytes = 50,
    )

    private fun device(
        thermal: RenderAdmissionPolicy.ThermalBand = RenderAdmissionPolicy.ThermalBand.NOMINAL,
        active: Int = 0,
    ) = RenderAdmissionPolicy.DeviceSnapshot(
        availableMemoryBytes = 1_000,
        availableDiskBytes = 2_000,
        activeJobs = active,
        thermalBand = thermal,
        maxConcurrentJobs = 3,
        maxDecoderInstances = 2,
        maxEncoderInstances = 2,
        maxAiMemoryBytes = 500,
    )

    @Test
    fun admitsWithinAllBudgets() {
        val result = RenderAdmissionPolicy.evaluate(estimate, device())
        assertTrue(result.admitted)
        assertEquals(RenderAdmissionPolicy.Rejection.NONE, result.rejection)
    }

    @Test
    fun rejectsMemoryAndStorageOvercommit() {
        assertEquals(
            RenderAdmissionPolicy.Rejection.MEMORY_BUDGET,
            RenderAdmissionPolicy.evaluate(estimate.copy(memoryBytes = 2_000), device()).rejection,
        )
        assertEquals(
            RenderAdmissionPolicy.Rejection.STORAGE_BUDGET,
            RenderAdmissionPolicy.evaluate(estimate.copy(temporaryDiskBytes = 3_000), device()).rejection,
        )
    }

    @Test
    fun limitsConcurrencyWhenHotAndRejectsCriticalThermalState() {
        val hot = RenderAdmissionPolicy.evaluate(
            estimate,
            device(thermal = RenderAdmissionPolicy.ThermalBand.HOT),
        )
        assertTrue(hot.admitted)
        assertEquals(1, hot.recommendedConcurrency)
        assertEquals(
            RenderAdmissionPolicy.Rejection.THERMAL_LIMIT,
            RenderAdmissionPolicy.evaluate(
                estimate,
                device(thermal = RenderAdmissionPolicy.ThermalBand.CRITICAL),
            ).rejection,
        )
    }

    @Test
    fun rejectsInvalidEstimatesAndExhaustedConcurrency() {
        assertEquals(
            RenderAdmissionPolicy.Rejection.INVALID_ESTIMATE,
            RenderAdmissionPolicy.evaluate(estimate.copy(memoryBytes = -1), device()).rejection,
        )
        assertEquals(
            RenderAdmissionPolicy.Rejection.CONCURRENCY_LIMIT,
            RenderAdmissionPolicy.evaluate(estimate, device(active = 3)).rejection,
        )
    }
}
