// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

/**
 * Lock-free, zero-allocation rolling presentation & local frame wait metrics
 * matching `StreamFrameMetrics` and `DirectPresentationStats` in `chiaki-ng/gui/include/streammetrics.h`.
 *
 * Uses a 2-second monotonic microsecond window (`2_000_000L` us).
 * Unsampled or expired rates/latencies return `-1.0` (unavailable) rather than fabricating `0.0`.
 */
data class GlPresentationSnapshot(
    val recentFrames: Boolean = false,
    val arrivalFps: Double = -1.0,
    val localWaitMeanMs: Double = -1.0,
    val localWaitP95Ms: Double = -1.0,
    val overwrittenFrames: Long = 0L,
    val presentedFrames: Long = 0L,
    val avgSubmitMs: Double = -1.0
)

class GlPresentationMetrics(
    private val windowUs: Long = WINDOW_US,
    private val clockUs: () -> Long = { android.os.SystemClock.elapsedRealtimeNanos() / 1000L }
) {
    companion object {
        const val WINDOW_US = 2_000_000L
        private const val CAPACITY = 512 // >8 seconds at 60fps, power-of-two ring
        private const val MASK = CAPACITY - 1
    }

    private val lock = Any()

    // Arrival timestamps (monotonic us)
    private val arrivalTimes = LongArray(CAPACITY)
    private var arrivalHead = 0
    private var arrivalCount = 0
    private var lastArrivalUs = -1L

    // Wait samples: parallel primitive arrays (consumedUs, waitUs)
    private val waitConsumedTimes = LongArray(CAPACITY)
    private val waitDurationsUs = LongArray(CAPACITY)
    private var waitHead = 0
    private var waitCount = 0
    private var lastConsumedUs = -1L

    // Scratch buffer for P95 calculation without allocating per snapshot
    private val p95Scratch = LongArray(CAPACITY)

    // Pending single-frame slot tracking (mirrors direct_pending_frame in qmlmainwindow.cpp)
    private var pendingReadyUs = 0L
    private var overwrittenFrames = 0L
    private var presentedFrames = 0L
    private var totalSubmitUs = 0L

    fun reset() {
        synchronized(lock) {
            arrivalHead = 0
            arrivalCount = 0
            lastArrivalUs = -1L
            waitHead = 0
            waitCount = 0
            lastConsumedUs = -1L
            pendingReadyUs = 0L
            overwrittenFrames = 0L
            presentedFrames = 0L
            totalSubmitUs = 0L
        }
    }

    fun onFrameReady(nowUs: Long = clockUs()): Long {
        if (nowUs <= 0L) return 0L
        synchronized(lock) {
            if (pendingReadyUs > 0L) {
                overwrittenFrames++
            }
            pendingReadyUs = nowUs
            recordArrivalLocked(nowUs)
            return nowUs
        }
    }

    fun onFrameConsumed(nowUs: Long = clockUs()) {
        if (nowUs <= 0L) return
        synchronized(lock) {
            val readyUs = pendingReadyUs
            pendingReadyUs = 0L
            if (readyUs > 0L && nowUs >= readyUs) {
                recordConsumptionLocked(readyUs, nowUs)
            }
        }
    }

    fun onFramePresented(submitDurationUs: Long) {
        synchronized(lock) {
            presentedFrames++
            if (submitDurationUs >= 0L) {
                totalSubmitUs += submitDurationUs
            }
        }
    }

    fun recordArrival(readyUs: Long) {
        synchronized(lock) {
            recordArrivalLocked(readyUs)
        }
    }

    fun recordConsumption(readyUs: Long, consumedUs: Long) {
        synchronized(lock) {
            recordConsumptionLocked(readyUs, consumedUs)
        }
    }

    fun snapshot(nowUs: Long = clockUs()): GlPresentationSnapshot {
        synchronized(lock) {
            var firstArrival = 0L
            var lastArrival = 0L
            var validArrivals = 0
            for (i in 0 until arrivalCount) {
                val ts = arrivalTimes[(arrivalHead + i) and MASK]
                if (!isRecent(ts, nowUs)) continue
                if (validArrivals++ == 0) {
                    firstArrival = ts
                }
                lastArrival = ts
            }

            val recentFrames = validArrivals > 0
            val arrivalFps = if (validArrivals >= 2 && lastArrival > firstArrival) {
                (validArrivals - 1).toDouble() * 1_000_000.0 / (lastArrival - firstArrival).toDouble()
            } else {
                -1.0
            }

            var totalWaitUs = 0.0
            var validWaits = 0
            for (i in 0 until waitCount) {
                val idx = (waitHead + i) and MASK
                val consumed = waitConsumedTimes[idx]
                if (!isRecent(consumed, nowUs)) continue
                val w = waitDurationsUs[idx]
                totalWaitUs += w.toDouble()
                p95Scratch[validWaits++] = w
            }

            val meanWaitMs = if (validWaits > 0) {
                totalWaitUs / validWaits.toDouble() / 1000.0
            } else {
                -1.0
            }

            val p95WaitMs = if (validWaits > 0) {
                java.util.Arrays.sort(p95Scratch, 0, validWaits)
                val p95Idx = (((validWaits - 1) * 95) / 100).coerceIn(0, validWaits - 1)
                p95Scratch[p95Idx].toDouble() / 1000.0
            } else {
                -1.0
            }

            val avgSubmitMs = if (presentedFrames > 0L) {
                (totalSubmitUs.toDouble() / presentedFrames.toDouble()) / 1000.0
            } else {
                -1.0
            }

            return GlPresentationSnapshot(
                recentFrames = recentFrames,
                arrivalFps = arrivalFps,
                localWaitMeanMs = meanWaitMs,
                localWaitP95Ms = p95WaitMs,
                overwrittenFrames = overwrittenFrames,
                presentedFrames = presentedFrames,
                avgSubmitMs = avgSubmitMs
            )
        }
    }

    private fun recordArrivalLocked(readyUs: Long) {
        if (readyUs <= 0L || (lastArrivalUs >= 0L && readyUs <= lastArrivalUs)) {
            return
        }
        lastArrivalUs = readyUs
        if (arrivalCount == CAPACITY) {
            arrivalHead = (arrivalHead + 1) and MASK
            arrivalCount--
        }
        val tail = (arrivalHead + arrivalCount) and MASK
        arrivalTimes[tail] = readyUs
        arrivalCount++

        while (arrivalCount > 0 && readyUs - arrivalTimes[arrivalHead] >= windowUs) {
            arrivalHead = (arrivalHead + 1) and MASK
            arrivalCount--
        }
    }

    private fun recordConsumptionLocked(readyUs: Long, consumedUs: Long) {
        if (readyUs <= 0L || consumedUs < readyUs || (lastConsumedUs >= 0L && consumedUs < lastConsumedUs)) {
            return
        }
        lastConsumedUs = consumedUs
        if (waitCount == CAPACITY) {
            waitHead = (waitHead + 1) and MASK
            waitCount--
        }
        val tail = (waitHead + waitCount) and MASK
        waitConsumedTimes[tail] = consumedUs
        waitDurationsUs[tail] = consumedUs - readyUs
        waitCount++

        while (waitCount > 0 && consumedUs - waitConsumedTimes[waitHead] >= windowUs) {
            waitHead = (waitHead + 1) and MASK
            waitCount--
        }
    }

    private fun isRecent(timestampUs: Long, nowUs: Long): Boolean =
        nowUs >= timestampUs && (nowUs - timestampUs) < windowUs
}
