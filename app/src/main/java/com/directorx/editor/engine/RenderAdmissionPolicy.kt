package com.directorx.editor.engine

/** Deterministic resource admission gate for render and AI jobs. */
object RenderAdmissionPolicy {
    enum class ThermalBand { NOMINAL, WARM, HOT, CRITICAL }

    enum class Rejection {
        NONE,
        INVALID_ESTIMATE,
        MEMORY_BUDGET,
        STORAGE_BUDGET,
        DECODER_LIMIT,
        ENCODER_LIMIT,
        AI_MEMORY_BUDGET,
        CONCURRENCY_LIMIT,
        THERMAL_LIMIT,
    }

    data class Estimate(
        val memoryBytes: Long,
        val temporaryDiskBytes: Long,
        val decoderInstances: Int,
        val encoderInstances: Int,
        val aiMemoryBytes: Long = 0L,
    )

    data class DeviceSnapshot(
        val availableMemoryBytes: Long,
        val availableDiskBytes: Long,
        val activeJobs: Int,
        val thermalBand: ThermalBand,
        val maxConcurrentJobs: Int,
        val maxDecoderInstances: Int,
        val maxEncoderInstances: Int,
        val maxAiMemoryBytes: Long,
    )

    data class Decision(
        val admitted: Boolean,
        val rejection: Rejection,
        val recommendedConcurrency: Int,
    )

    fun evaluate(estimate: Estimate, device: DeviceSnapshot): Decision {
        fun reject(reason: Rejection) = Decision(false, reason, 0)
        if (
            estimate.memoryBytes < 0L || estimate.temporaryDiskBytes < 0L ||
            estimate.aiMemoryBytes < 0L || estimate.decoderInstances < 0 ||
            estimate.encoderInstances < 0 || device.availableMemoryBytes < 0L ||
            device.availableDiskBytes < 0L || device.activeJobs < 0 ||
            device.maxConcurrentJobs < 1 || device.maxDecoderInstances < 0 ||
            device.maxEncoderInstances < 0 || device.maxAiMemoryBytes < 0L
        ) return reject(Rejection.INVALID_ESTIMATE)

        if (estimate.memoryBytes > device.availableMemoryBytes) return reject(Rejection.MEMORY_BUDGET)
        if (estimate.temporaryDiskBytes > device.availableDiskBytes) return reject(Rejection.STORAGE_BUDGET)
        if (estimate.decoderInstances > device.maxDecoderInstances) return reject(Rejection.DECODER_LIMIT)
        if (estimate.encoderInstances > device.maxEncoderInstances) return reject(Rejection.ENCODER_LIMIT)
        if (estimate.aiMemoryBytes > device.maxAiMemoryBytes) return reject(Rejection.AI_MEMORY_BUDGET)
        if (device.thermalBand == ThermalBand.CRITICAL) return reject(Rejection.THERMAL_LIMIT)
        if (device.activeJobs >= device.maxConcurrentJobs) return reject(Rejection.CONCURRENCY_LIMIT)

        val thermalCap = when (device.thermalBand) {
            ThermalBand.NOMINAL -> device.maxConcurrentJobs
            ThermalBand.WARM -> minOf(device.maxConcurrentJobs, 2)
            ThermalBand.HOT -> 1
            ThermalBand.CRITICAL -> 0
        }
        val remaining = (thermalCap - device.activeJobs).coerceAtLeast(0)
        if (remaining == 0) return reject(Rejection.THERMAL_LIMIT)
        return Decision(true, Rejection.NONE, remaining)
    }
}
