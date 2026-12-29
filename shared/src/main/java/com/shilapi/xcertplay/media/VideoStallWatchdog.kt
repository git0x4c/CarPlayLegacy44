package com.shilapi.xcertplay.media

/**
 * Pure output-stall detector for legacy Android 4.3/4.4 hardware MediaCodec decoders.
 *
 * Some vendor OMX decoders accept input frames cleanly after a surface switch (e.g. returning from
 * a factory reverse camera) while stopping output buffer delivery indefinitely, leaving a black or
 * frozen screen. When sustained input arrives without any rendered output past [stallThresholdNs],
 * this watchdog triggers a bounded decoder soft-recreate + keyframe request without dropping the
 * CarPlay session.
 */
internal class VideoStallWatchdog(
    private val stallThresholdNs: Long = DEFAULT_STALL_THRESHOLD_NS,
    private val minInputsForStall: Int = DEFAULT_MIN_INPUTS_FOR_STALL,
    private val recoveryCooldownNs: Long = DEFAULT_RECOVERY_COOLDOWN_NS,
) {
    private var firstUnrenderedInputNs = 0L
    private var inputsSinceOutput = 0
    private var lastRecoveryNs = 0L
    var totalStallRecoveries: Int = 0
        private set

    fun onInputQueued(nowNs: Long) {
        if (inputsSinceOutput == 0) {
            firstUnrenderedInputNs = nowNs
        }
        inputsSinceOutput++
    }

    fun onOutputRendered() {
        inputsSinceOutput = 0
        firstUnrenderedInputNs = 0L
    }

    fun reset() {
        inputsSinceOutput = 0
        firstUnrenderedInputNs = 0L
    }

    fun checkStalled(nowNs: Long): Boolean {
        if (inputsSinceOutput < minInputsForStall || firstUnrenderedInputNs == 0L) return false
        if (nowNs - firstUnrenderedInputNs < stallThresholdNs) return false
        if (lastRecoveryNs != 0L && nowNs - lastRecoveryNs < recoveryCooldownNs) return false
        lastRecoveryNs = nowNs
        totalStallRecoveries++
        reset()
        return true
    }

    companion object {
        const val DEFAULT_STALL_THRESHOLD_NS = 3_000_000_000L   // 3.0s with input but zero output
        const val DEFAULT_MIN_INPUTS_FOR_STALL = 20             // >= 20 frames fed
        const val DEFAULT_RECOVERY_COOLDOWN_NS = 6_000_000_000L // avoid thrashing decoder recreation
    }
}
