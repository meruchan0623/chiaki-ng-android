// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import java.util.ArrayDeque

/**
 * 60-second rolling window average (ported from packet_loss_60s in gui/src/streamsession.cpp).
 */
class RollingAverage60s(
	private val windowUs: Long = WINDOW_60S_US
) {
	companion object {
		const val WINDOW_60S_US = 60_000_000L
	}

	private data class Sample(val timestampUs: Long, val value: Double)

	private val samples = ArrayDeque<Sample>()
	private var sum = 0.0

	fun record(nowUs: Long, value: Double) {
		prune(nowUs)
		samples.addLast(Sample(nowUs, value))
		sum += value
	}

	fun average(nowUs: Long): Double {
		prune(nowUs)
		return if (samples.isEmpty()) 0.0 else sum / samples.size
	}

	fun count(nowUs: Long): Int {
		prune(nowUs)
		return samples.size
	}

	fun reset() {
		samples.clear()
		sum = 0.0
	}

	private fun prune(nowUs: Long) {
		while (samples.isNotEmpty() && nowUs - samples.peekFirst()!!.timestampUs > windowUs) {
			sum -= samples.removeFirst().value
		}
	}
}

/**
 * 60-second rolling window monotonic counter delta (ported from frames_lost_60s in gui/src/streamsession.cpp).
 */
class RollingCounter60s(
	private val windowUs: Long = RollingAverage60s.WINDOW_60S_US
) {
	private data class DeltaSample(val timestampUs: Long, val delta: Long)

	private val samples = ArrayDeque<DeltaSample>()
	private var lastTotal: Long? = null
	private var runningSum = 0L

	fun recordTotal(nowUs: Long, total: Long) {
		prune(nowUs)
		val prev = lastTotal
		lastTotal = total
		if (prev != null && total >= prev) {
			val delta = total - prev
			if (delta > 0L) {
				samples.addLast(DeltaSample(nowUs, delta))
				runningSum += delta
			}
		}
	}

	fun sum(nowUs: Long): Long {
		prune(nowUs)
		return runningSum
	}

	fun reset() {
		samples.clear()
		lastTotal = null
		runningSum = 0L
	}

	private fun prune(nowUs: Long) {
		while (samples.isNotEmpty() && nowUs - samples.peekFirst()!!.timestampUs > windowUs) {
			runningSum -= samples.removeFirst().delta
		}
	}
}

data class StreamDiagnosticsSnapshot(
	val receivedVideoMbps: Double = -1.0,
	val receivedVideoFps: Double = -1.0,
	val targetVideoMbps: Double = -1.0,
	val recentPacketLossPercent: Double = 0.0,
	val recentFramesLost: Long = 0L,
	val rttMs: Double = 0.0,
	val sampleTimestampUs: Long = 0L
)

/**
 * Aggregates 60-second rolling stream diagnostics.
 */
class StreamDiagnosticsTracker {
	private val packetLoss60s = RollingAverage60s()
	private val rtt60s = RollingAverage60s()
	private val framesLost60s = RollingCounter60s()

	var latestSnapshot: StreamDiagnosticsSnapshot = StreamDiagnosticsSnapshot()
		private set

	fun recordSample(
		nowUs: Long,
		receivedVideoMbps: Double,
		receivedVideoFps: Double,
		targetVideoMbps: Double,
		packetLossPercent: Double,
		totalFramesLost: Long,
		rttMs: Double = 0.0
	): StreamDiagnosticsSnapshot {
		packetLoss60s.record(nowUs, packetLossPercent)
		framesLost60s.recordTotal(nowUs, totalFramesLost)
		if (rttMs >= 0.0) {
			rtt60s.record(nowUs, rttMs)
		}
		latestSnapshot = StreamDiagnosticsSnapshot(
			receivedVideoMbps = receivedVideoMbps,
			receivedVideoFps = receivedVideoFps,
			targetVideoMbps = targetVideoMbps,
			recentPacketLossPercent = packetLoss60s.average(nowUs),
			recentFramesLost = framesLost60s.sum(nowUs),
			rttMs = rtt60s.average(nowUs),
			sampleTimestampUs = nowUs
		)
		return latestSnapshot
	}

	fun reset() {
		packetLoss60s.reset()
		rtt60s.reset()
		framesLost60s.reset()
		latestSnapshot = StreamDiagnosticsSnapshot()
	}
}

/**
 * Enforces strict shutdown ordering:
 * 1. Clear DualSense adaptive triggers (0x05) & stop microphone capture.
 * 2. Stop ChiakiSession and wait for its thread to exit (sessionJoin / dispose).
 * 3. Only AFTER ChiakiSession has exited, call chiaki_holepunch_session_fini.
 */
class SessionShutdownCoordinator(
	private val clearAdaptiveTriggers: () -> Unit,
	private val stopMicrophone: () -> Unit,
	private val stopAndJoinSession: () -> Unit,
	private val finiHolepunchSession: () -> Unit
) {
	fun shutdown() {
		clearAdaptiveTriggers()
		stopMicrophone()
		stopAndJoinSession()
		finiHolepunchSession()
	}
}
