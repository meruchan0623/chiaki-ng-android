// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

import kotlin.math.abs
import kotlin.math.roundToInt

enum class RefreshRatePolicy(val id: String, val label: String) {
    ADAPTIVE_THROTTLE("adaptive_throttle", "动态帧率节流（60→60Hz / 30→30Hz）"),
    BALANCED("balanced", "智能平衡（60→120Hz / 30→30Hz）"),
    LOW_LATENCY_120HZ("low_latency_120hz", "极致低延迟（锁定 120Hz）");

    companion object {
        fun fromId(id: String?): RefreshRatePolicy {
            val normalized = id?.trim()?.lowercase()
            return values().firstOrNull { it.id == normalized } ?: LOW_LATENCY_120HZ
        }
    }
}

data class RefreshDecision(
    val targetHz: Float,
    val shouldApply: Boolean,
    val seamlessOnly: Boolean,
    val switchCount: Int
)

class DynamicRefreshRateController(
    supportedRefreshRates: List<Float>,
    private val upgradeStableMs: Long = 300L,
    private val downgradeStableMs: Long = 3500L,
    private val cooldownMs: Long = 3000L
) {
    private val normalizedRates: List<Float> = supportedRefreshRates
        .filter { it > 0f && it.isFinite() }
        .sorted()
        .fold(mutableListOf<Float>()) { acc, rate ->
            if (acc.isEmpty() || abs(acc.last() - rate) > 0.1f) {
                acc.add(rate)
            }
            acc
        }
        .ifEmpty { listOf(60f) }

    var currentTargetHz: Float = 0f
        private set

    var switchCount: Int = 0
        private set

    var onTargetRefreshRateChanged: ((Float) -> Unit)? = null

    private var lastPolicy: RefreshRatePolicy? = null
    private var lastSwitchMs: Long = Long.MIN_VALUE / 4
    private var pendingTargetHz: Float? = null
    private var pendingSinceMs: Long = 0L

    fun reset() {
        val hadTarget = currentTargetHz > 0f
        currentTargetHz = 0f
        switchCount = 0
        lastPolicy = null
        lastSwitchMs = Long.MIN_VALUE / 4
        pendingTargetHz = null
        pendingSinceMs = 0L
        if (hadTarget) {
            onTargetRefreshRateChanged?.invoke(0f)
        }
    }

    fun computeInitialTargetHz(profileMaxFps: Int, policy: RefreshRatePolicy): Float {
        val baseFps = profileMaxFps.coerceAtLeast(30)
        return when (policy) {
            RefreshRatePolicy.LOW_LATENCY_120HZ -> highestIntegerMultiple(baseFps)
            RefreshRatePolicy.BALANCED -> if (baseFps <= 35) 30f else highestIntegerMultiple(baseFps)
            RefreshRatePolicy.ADAPTIVE_THROTTLE -> if (baseFps <= 35) 30f else selectClosestOrExact(60f)
        }
    }

    fun evaluate(
        nowMs: Long,
        profileMaxFps: Int,
        completedFps: Double,
        effectiveContentFps: Double,
        hasDecodedFrames: Boolean,
        policy: RefreshRatePolicy
    ): RefreshDecision {
        val desired = computeDesiredTargetHz(
            profileMaxFps = profileMaxFps,
            completedFps = completedFps,
            effectiveContentFps = effectiveContentFps,
            hasDecodedFrames = hasDecodedFrames,
            policy = policy
        )

        val previousPolicy = lastPolicy
        if (currentTargetHz <= 0f) {
            currentTargetHz = desired
            lastPolicy = policy
            lastSwitchMs = nowMs
            pendingTargetHz = null
            pendingSinceMs = 0L
            onTargetRefreshRateChanged?.invoke(currentTargetHz)
            return RefreshDecision(
                targetHz = currentTargetHz,
                shouldApply = true,
                seamlessOnly = true,
                switchCount = switchCount
            )
        }

        if (previousPolicy != null && policy != previousPolicy) {
            lastPolicy = policy
            pendingTargetHz = null
            pendingSinceMs = 0L
            val changed = abs(desired - currentTargetHz) > 0.5f
            if (changed) {
                currentTargetHz = desired
                lastSwitchMs = nowMs
                switchCount++
                onTargetRefreshRateChanged?.invoke(currentTargetHz)
            }
            return RefreshDecision(
                targetHz = currentTargetHz,
                shouldApply = changed,
                seamlessOnly = true,
                switchCount = switchCount
            )
        }
        lastPolicy = policy

        if (abs(desired - currentTargetHz) <= 0.5f) {
            pendingTargetHz = null
            pendingSinceMs = 0L
            return RefreshDecision(
                targetHz = currentTargetHz,
                shouldApply = false,
                seamlessOnly = true,
                switchCount = switchCount
            )
        }

        val currentPending = pendingTargetHz
        if (currentPending == null || abs(desired - currentPending) > 0.5f) {
            pendingTargetHz = desired
            pendingSinceMs = nowMs
        }

        if (nowMs - lastSwitchMs < cooldownMs) {
            return RefreshDecision(
                targetHz = currentTargetHz,
                shouldApply = false,
                seamlessOnly = true,
                switchCount = switchCount
            )
        }

        val requiredDwell = if (desired > currentTargetHz) upgradeStableMs else downgradeStableMs
        if (nowMs - pendingSinceMs >= requiredDwell) {
            currentTargetHz = desired
            lastSwitchMs = nowMs
            switchCount++
            pendingTargetHz = null
            pendingSinceMs = 0L
            onTargetRefreshRateChanged?.invoke(currentTargetHz)
            return RefreshDecision(
                targetHz = currentTargetHz,
                shouldApply = true,
                seamlessOnly = true,
                switchCount = switchCount
            )
        }

        return RefreshDecision(
            targetHz = currentTargetHz,
            shouldApply = false,
            seamlessOnly = true,
            switchCount = switchCount
        )
    }

    private fun computeDesiredTargetHz(
        profileMaxFps: Int,
        completedFps: Double,
        effectiveContentFps: Double,
        hasDecodedFrames: Boolean,
        policy: RefreshRatePolicy
    ): Float {
        if (policy == RefreshRatePolicy.LOW_LATENCY_120HZ) {
            return highestIntegerMultiple(profileMaxFps.coerceAtLeast(30))
        }
        if (!hasDecodedFrames) {
            return computeInitialTargetHz(profileMaxFps, policy)
        }
        // When content FPS is unavailable during <1s warmup (< 0.0), never downshift.
        if (effectiveContentFps < 0.0) {
            return if (currentTargetHz > 0f && lastPolicy == policy) {
                currentTargetHz
            } else {
                computeInitialTargetHz(profileMaxFps, policy)
            }
        }
        val observedFps = if (completedFps > 0.5) {
            minOf(completedFps, effectiveContentFps)
        } else {
            effectiveContentFps
        }
        val highTier = if (policy == RefreshRatePolicy.ADAPTIVE_THROTTLE) {
            selectClosestOrExact(60f)
        } else {
            highestIntegerMultiple(60)
        }
        if (currentTargetHz > 0f && currentTargetHz <= 35f) {
            return when {
                observedFps < 38.0 -> 30f
                observedFps < 48.0 -> {
                    if (policy == RefreshRatePolicy.BALANCED && supportsRate(120f)) {
                        120f
                    } else {
                        60f
                    }
                }
                else -> highTier
            }
        }
        return when {
            observedFps <= 35.0 -> 30f
            observedFps < 48.0 -> {
                if (policy == RefreshRatePolicy.BALANCED && supportsRate(120f)) {
                    120f
                } else {
                    60f
                }
            }
            else -> highTier
        }
    }

    private fun supportsRate(target: Float): Boolean =
        normalizedRates.any { abs(it - target) <= 0.5f }

    private fun selectClosestOrExact(target: Float): Float {
        val exact = normalizedRates.firstOrNull { abs(it - target) <= 0.5f }
        if (exact != null) return exact
        return normalizedRates.minByOrNull { abs(it - target) } ?: target
    }

    private fun highestIntegerMultiple(baseFps: Int): Float {
        val base = baseFps.coerceAtLeast(1).toFloat()
        val multiples = normalizedRates.filter { rate ->
            if (rate < base - 0.5f) return@filter false
            val k = (rate / base).roundToInt()
            k >= 1 && abs(rate - k * base) <= 0.5f
        }
        return multiples.maxOrNull() ?: base
    }
}
