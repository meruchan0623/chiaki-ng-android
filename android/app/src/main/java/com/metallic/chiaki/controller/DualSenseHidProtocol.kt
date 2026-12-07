// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.lights.Light
import android.hardware.lights.LightState
import android.hardware.lights.LightsManager
import android.hardware.lights.LightsRequest
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.CombinedVibration
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.InputDevice
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.lib.ControllerTouch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * DualSense USB HID (0x02) & Bluetooth Haptic Waveform (0x32) protocol builder,
 * ported from gui/src/controllermanager.cpp (DS5EffectsState_t) and gui/include/dualsensebtpacket.h.
 */
object DualSenseHidProtocol {
	const val USB_REPORT_ID_OUTPUT: Byte = 0x02
	const val USB_REPORT_SIZE = 48 // 1 byte report ID + 47 bytes DS5EffectsState_t
	const val TRIGGER_EFFECT_CLEAR: Byte = 0x05

	const val BT_OUTPUT_REPORT_ID: Byte = 0x31
	const val BT_OUTPUT_REPORT_SIZE = 78 // 1B report ID + 1B seq/tag + 47B DS5EffectsState_t + 25B pad + 4B CRC-32

	const val BT_WAVEFORM_REPORT_ID: Byte = 0x32
	const val BT_WAVEFORM_FRAMES = 64
	const val BT_WAVEFORM_SAMPLES = BT_WAVEFORM_FRAMES * 2 // 128 stereo int16 samples
	const val BT_WAVEFORM_REPORT_SIZE = 142
	private val ZERO_TRIGGER_DATA = ByteArray(10)

	/**
	 * Builds a 48-byte DualSense USB HID output report (report ID 0x02).
	 * Offsets match DS5EffectsState_t (+1 for leading report ID byte):
	 *   [0] = 0x02 (Report ID)
	 *   [1] = ucEnableBits1
	 *   [2] = ucEnableBits2
	 *   [3] = ucRumbleRight
	 *   [4] = ucRumbleLeft
	 *   [9] = ucMicLightMode
	 *   [10] = ucAudioMuteBits
	 *   [11..21] = rgucRightTriggerEffect[11]
	 *   [22..32] = rgucLeftTriggerEffect[11]
	 *   [37] = rgucUnknown1[4] (DualSense haptics/trigger intensity)
	 *   [39] = ucEnableBits3
	 *   [44] = ucPadLights
	 *   [45] = ucLedRed
	 *   [46] = ucLedGreen
	 *   [47] = ucLedBlue
	 */
	fun buildUsbOutputReport(
		rumbleLeft: Int = 0,
		rumbleRight: Int = 0,
		enableRumble: Boolean = false,
		isDualSenseEdge: Boolean = false,
		firmwareVersion: Int = 0,
		intensity: Int = 0x00,
		leftTriggerType: Byte? = null,
		leftTriggerData: ByteArray? = null,
		rightTriggerType: Byte? = null,
		rightTriggerData: ByteArray? = null,
		ledRgb: Triple<Int, Int, Int>? = null,
		playerLights: Int? = null,
		micMuteLed: Boolean? = null
	): ByteArray = ByteArray(USB_REPORT_SIZE).also { report ->
		buildUsbOutputReportInto(
			report = report,
			rumbleLeft = rumbleLeft,
			rumbleRight = rumbleRight,
			enableRumble = enableRumble,
			isDualSenseEdge = isDualSenseEdge,
			firmwareVersion = firmwareVersion,
			intensity = intensity,
			leftTriggerType = leftTriggerType,
			leftTriggerData = leftTriggerData,
			rightTriggerType = rightTriggerType,
			rightTriggerData = rightTriggerData,
			ledRgb = ledRgb,
			playerLights = playerLights,
			micMuteLed = micMuteLed
		)
	}

	fun buildUsbOutputReportInto(
		report: ByteArray,
		rumbleLeft: Int = 0,
		rumbleRight: Int = 0,
		enableRumble: Boolean = false,
		isDualSenseEdge: Boolean = false,
		firmwareVersion: Int = 0,
		intensity: Int = 0x00,
		leftTriggerType: Byte? = null,
		leftTriggerData: ByteArray? = null,
		rightTriggerType: Byte? = null,
		rightTriggerData: ByteArray? = null,
		ledRgb: Triple<Int, Int, Int>? = null,
		playerLights: Int? = null,
		micMuteLed: Boolean? = null
	) {
		require(report.size >= USB_REPORT_SIZE) { "USB report buffer must be >= $USB_REPORT_SIZE bytes" }
		report.fill(0, 0, USB_REPORT_SIZE)
		report[0] = USB_REPORT_ID_OUTPUT

		var enableBits1 = 0
		var enableBits2 = 0
		var enableBits3 = 0

		val left = rumbleLeft.coerceIn(0, 255)
		val right = rumbleRight.coerceIn(0, 255)

		if (enableRumble) {
			if (!isDualSenseEdge && firmwareVersion != 0 && firmwareVersion < 0x0224) {
				enableBits1 = enableBits1 or 0x01 or 0x02
				report[4] = (left ushr 1).toByte()
				report[3] = (right ushr 1).toByte()
			} else {
				enableBits1 = enableBits1 or 0x02
				enableBits3 = enableBits3 or 0x04
				report[4] = left.toByte()
				report[3] = right.toByte()
			}
			enableBits2 = enableBits2 or 0x40
			report[37] = (intensity and 0xFF).toByte()
		}

		if (leftTriggerType != null || rightTriggerType != null) {
			enableBits2 = enableBits2 or 0x40
			report[37] = (intensity and 0xFF).toByte()
			if (leftTriggerType != null) {
				enableBits1 = enableBits1 or 0x04
				report[22] = leftTriggerType
				if (leftTriggerData != null) {
					val len = min(10, leftTriggerData.size)
					leftTriggerData.copyInto(report, destinationOffset = 23, startIndex = 0, endIndex = len)
				}
			}
			if (rightTriggerType != null) {
				enableBits1 = enableBits1 or 0x08
				report[11] = rightTriggerType
				if (rightTriggerData != null) {
					val len = min(10, rightTriggerData.size)
					rightTriggerData.copyInto(report, destinationOffset = 12, startIndex = 0, endIndex = len)
				}
			}
		}

		if (ledRgb != null) {
			enableBits2 = enableBits2 or 0x04
			report[45] = ledRgb.first.coerceIn(0, 255).toByte()
			report[46] = ledRgb.second.coerceIn(0, 255).toByte()
			report[47] = ledRgb.third.coerceIn(0, 255).toByte()
		}

		if (playerLights != null) {
			enableBits2 = enableBits2 or 0x10
			report[44] = (playerLights and 0xFF).toByte()
		}

		if (micMuteLed != null) {
			enableBits2 = enableBits2 or 0x01 or 0x02
			report[9] = if (micMuteLed) 0x01 else 0x00
			report[10] = if (micMuteLed) 0x08 else 0x00
		}

		report[1] = enableBits1.toByte()
		report[2] = enableBits2.toByte()
		report[39] = enableBits3.toByte()
	}

	/**
	 * Builds the 0x02 USB report with trigger effect type 0x05 on both L2 and R2
	 * to clear adaptive trigger resistance on stream stop.
	 */
	fun buildClearTriggerEffectsReport(intensity: Int = 0x00): ByteArray {
		return buildUsbOutputReport(
			intensity = intensity,
			leftTriggerType = TRIGGER_EFFECT_CLEAR,
			leftTriggerData = ZERO_TRIGGER_DATA,
			rightTriggerType = TRIGGER_EFFECT_CLEAR,
			rightTriggerData = ZERO_TRIGGER_DATA
		)
	}

	private fun crc32UpdateByte(crcIn: Long, value: Int): Long {
		var crc = crcIn xor (value.toLong() and 0xFFL)
		for (bit in 0 until 8) {
			crc = if ((crc and 1L) != 0L) {
				(crc ushr 1) xor 0xEDB88320L
			} else {
				crc ushr 1
			}
		}
		return crc
	}

	private fun computeDualSenseBtCrc32(report: ByteArray, dataLength: Int): Long {
		var crc = crc32UpdateByte(0xFFFFFFFFL, 0xA2)
		for (i in 0 until dataLength) {
			crc = crc32UpdateByte(crc, report[i].toInt() and 0xFF)
		}
		return crc xor 0xFFFFFFFFL
	}

	/**
	 * Builds a 78-byte DualSense Bluetooth HID output report (report ID 0x31) with CRC-32 (seed 0xA2).
	 * Layout matches SDL2 HIDAPI_DriverPS5_UpdateEffects and Linux hid-playstation:
	 *   [0]      = 0x31 (Report ID)
	 *   [1]      = ((sequence & 0x0F) << 4) | 0x02 (seq tag + BT HID data flag)
	 *   [2..48]  = 47-byte DS5EffectsState_t payload (identical to USB 0x02 bytes [1..47])
	 *   [49..73] = zero padding
	 *   [74..77] = little-endian CRC-32 over 0xA2 + report[0..73]
	 */
	fun buildBtOutputReport0x31(
		sequence: Int = 0,
		rumbleLeft: Int = 0,
		rumbleRight: Int = 0,
		enableRumble: Boolean = false,
		isDualSenseEdge: Boolean = false,
		firmwareVersion: Int = 0,
		intensity: Int = 0x00,
		leftTriggerType: Byte? = null,
		leftTriggerData: ByteArray? = null,
		rightTriggerType: Byte? = null,
		rightTriggerData: ByteArray? = null,
		ledRgb: Triple<Int, Int, Int>? = null,
		playerLights: Int? = null,
		micMuteLed: Boolean? = null
	): ByteArray {
		val usbReport = buildUsbOutputReport(
			rumbleLeft = rumbleLeft,
			rumbleRight = rumbleRight,
			enableRumble = enableRumble,
			isDualSenseEdge = isDualSenseEdge,
			firmwareVersion = firmwareVersion,
			intensity = intensity,
			leftTriggerType = leftTriggerType,
			leftTriggerData = leftTriggerData,
			rightTriggerType = rightTriggerType,
			rightTriggerData = rightTriggerData,
			ledRgb = ledRgb,
			playerLights = playerLights,
			micMuteLed = micMuteLed
		)
		val report = ByteArray(BT_OUTPUT_REPORT_SIZE)
		report[0] = BT_OUTPUT_REPORT_ID
		report[1] = (((sequence and 0x0F) shl 4) or 0x02).toByte()
		usbReport.copyInto(report, destinationOffset = 2, startIndex = 1, endIndex = USB_REPORT_SIZE)

		val crc = computeDualSenseBtCrc32(report, BT_OUTPUT_REPORT_SIZE - 4)
		for (i in 0 until 4) {
			report[74 + i] = ((crc ushr (8 * i)) and 0xFFL).toByte()
		}
		return report
	}

	/**
	 * Exact port of DualSenseBT::Encode from gui/include/dualsensebtpacket.h.
	 * Encodes 64 stereo frames (128 int16 samples) at 3000 Hz into a 142-byte 0x32 BT report with CRC-32.
	 */
	fun encodeBtWaveformReport(samples: ShortArray, counter: Int, sequence: Int): ByteArray {
		require(samples.size == BT_WAVEFORM_SAMPLES) {
			"Expected $BT_WAVEFORM_SAMPLES stereo samples, got ${samples.size}"
		}
		val report = ByteArray(BT_WAVEFORM_REPORT_SIZE)
		report[0] = BT_WAVEFORM_REPORT_ID
		report[1] = ((sequence and 0x0F) shl 4).toByte()
		report[2] = 0x91.toByte()
		report[3] = 4
		report[4] = 0x66
		report[5] = 64
		report[6] = 64
		report[7] = (counter and 0xFF).toByte()
		report[8] = 0xd2.toByte()
		report[9] = 64

		for (i in samples.indices) {
			val quantized = (samples[i].toDouble() / 256.0).roundToInt().coerceIn(-128, 127)
			report[10 + i] = quantized.toByte()
		}

		val crc = computeDualSenseBtCrc32(report, BT_WAVEFORM_REPORT_SIZE - 4)
		for (i in 0 until 4) {
			report[138 + i] = ((crc ushr (8 * i)) and 0xFFL).toByte()
		}
		return report
	}
}

/**
 * Maps PS5 ChiakiDualSenseEffectIntensity values (0=Off, 1=Strong, 2=Medium, 3=Weak)
 * to gain multipliers and DualSense HID intensity nibbles matching chiaki-ng desktop.
 */
data class DualSenseIntensityState(
	val hapticLevel: Int = LEVEL_STRONG,
	val triggerLevel: Int = LEVEL_STRONG
) {
	companion object {
		const val LEVEL_OFF = 0
		const val LEVEL_STRONG = 1
		const val LEVEL_MEDIUM = 2
		const val LEVEL_WEAK = 3

		fun hapticMultiplierFor(level: Int): Float = when (level) {
			LEVEL_OFF -> 0.0f
			LEVEL_WEAK -> 0.33f
			LEVEL_MEDIUM -> 0.5f
			else -> 1.0f
		}

		fun hapticNibbleFor(level: Int): Int = when (level) {
			LEVEL_OFF -> 0x0F
			LEVEL_WEAK -> 0x03
			LEVEL_MEDIUM -> 0x02
			else -> 0x00
		}

		fun triggerNibbleFor(level: Int): Int = when (level) {
			LEVEL_OFF -> 0xF0
			LEVEL_WEAK -> 0x90
			LEVEL_MEDIUM -> 0x60
			else -> 0x00
		}

		fun triggerMultiplierFor(level: Int): Float = when (level) {
			LEVEL_OFF -> 0.0f
			LEVEL_WEAK -> 0.38f
			LEVEL_MEDIUM -> 0.68f
			else -> 1.0f
		}
	}

	val hapticMultiplier: Float get() = hapticMultiplierFor(hapticLevel)
	val triggerMultiplier: Float get() = triggerMultiplierFor(triggerLevel)
	val isTriggerSuppressed: Boolean get() = triggerLevel == LEVEL_OFF
	val combinedIntensityByte: Int get() = (triggerNibbleFor(triggerLevel) or hapticNibbleFor(hapticLevel)) and 0xFF
}

/**
 * Computes Android 12+ dual-motor vibration envelope parameters from rumble or haptic PCM frames.
 */
data class DualMotorEnvelope(
	val leftAmplitude: Int,
	val rightAmplitude: Int,
	val durationMs: Long
) {
	val isSilent: Boolean get() = leftAmplitude == 0 && rightAmplitude == 0

	companion object {
		private const val HAPTIC_NOISE_FLOOR_SCALED = 100.0
		private const val HAPTIC_NOISE_PEAK_MIN = 256
		// Aligned with desktop chiaki-ng Normal intensity (meanAbs * 2 / 65535 == meanNorm * 1.0)
		private const val DEFAULT_HAPTIC_CALIBRATION = 1.0
		private const val HAPTIC_MIN_FLOOR = 8

		fun fromRumble(left: UByte, right: UByte, durationMs: Long = 100L): DualMotorEnvelope =
			DualMotorEnvelope(
				leftAmplitude = left.toInt().coerceIn(0, 255),
				rightAmplitude = right.toInt().coerceIn(0, 255),
				durationMs = durationMs.coerceAtLeast(10L)
			)

		private fun channelAmplitudeFromStats(
			sumAbs: Double,
			sumSq: Double,
			maxAbs: Int,
			frames: Int,
			intensityScale: Float
		): Int {
			val meanAbs = sumAbs / frames
			if (meanAbs * 2.0 <= HAPTIC_NOISE_FLOOR_SCALED && maxAbs < HAPTIC_NOISE_PEAK_MIN) {
				return 0
			}
			val rmsNorm = sqrt(sumSq / frames) / 32768.0
			val meanNorm = meanAbs / 32768.0
			val peakNorm = maxAbs / 32768.0
			val energy = maxOf(meanNorm, rmsNorm, peakNorm * 0.35).coerceIn(0.0, 1.0)
			val scaled = (energy * DEFAULT_HAPTIC_CALIBRATION * intensityScale.toDouble()).coerceIn(0.0, 1.0)
			if (scaled <= 0.0) return 0
			val minFloor = if (intensityScale >= 0.3f) {
				HAPTIC_MIN_FLOOR
			} else {
				(HAPTIC_MIN_FLOOR.toDouble() * intensityScale / 0.3).roundToInt().coerceAtLeast(1)
			}
			return (scaled * 255.0).roundToInt().coerceIn(minFloor, 255)
		}

		/**
		 * Computes perceptual per-channel amplitude from interleaved stereo 16-bit PCM haptic samples.
		 */
		fun fromHapticPcm(
			stereoSamples: ShortArray,
			durationMs: Long = 40L,
			intensityScale: Float = 1.0f
		): DualMotorEnvelope {
			val safeDuration = durationMs.coerceAtLeast(10L)
			if (stereoSamples.size < 2 || intensityScale <= 0f) {
				return DualMotorEnvelope(0, 0, safeDuration)
			}
			var sumAbsL = 0.0
			var sumAbsR = 0.0
			var sumSqL = 0.0
			var sumSqR = 0.0
			var maxAbsL = 0
			var maxAbsR = 0
			val frames = stereoSamples.size / 2
			for (i in 0 until frames) {
				val l = abs(stereoSamples[i * 2].toInt())
				val r = abs(stereoSamples[i * 2 + 1].toInt())
				sumAbsL += l
				sumAbsR += r
				sumSqL += l.toDouble() * l.toDouble()
				sumSqR += r.toDouble() * r.toDouble()
				if (l > maxAbsL) maxAbsL = l
				if (r > maxAbsR) maxAbsR = r
			}
			val ampL = channelAmplitudeFromStats(sumAbsL, sumSqL, maxAbsL, frames, intensityScale)
			val ampR = channelAmplitudeFromStats(sumAbsR, sumSqR, maxAbsR, frames, intensityScale)
			return DualMotorEnvelope(ampL, ampR, safeDuration)
		}

		/**
		 * Zero-allocation variant of [fromHapticPcm] operating directly on interleaved
		 * little-endian 16-bit stereo PCM bytes.
		 */
		fun fromHapticPcmBytes(
			stereoPcmBytes: ByteArray,
			durationMs: Long = 40L,
			intensityScale: Float = 1.0f
		): DualMotorEnvelope {
			val safeDuration = durationMs.coerceAtLeast(10L)
			val frames = stereoPcmBytes.size / 4
			if (frames <= 0 || intensityScale <= 0f) {
				return DualMotorEnvelope(0, 0, safeDuration)
			}
			var sumAbsL = 0.0
			var sumAbsR = 0.0
			var sumSqL = 0.0
			var sumSqR = 0.0
			var maxAbsL = 0
			var maxAbsR = 0
			for (i in 0 until frames) {
				val base = i * 4
				val lSample = ((stereoPcmBytes[base + 1].toInt() shl 8) or (stereoPcmBytes[base].toInt() and 0xFF)).toShort().toInt()
				val rSample = ((stereoPcmBytes[base + 3].toInt() shl 8) or (stereoPcmBytes[base + 2].toInt() and 0xFF)).toShort().toInt()
				val l = abs(lSample)
				val r = abs(rSample)
				sumAbsL += l
				sumAbsR += r
				sumSqL += l.toDouble() * l.toDouble()
				sumSqR += r.toDouble() * r.toDouble()
				if (l > maxAbsL) maxAbsL = l
				if (r > maxAbsR) maxAbsR = r
			}
			val ampL = channelAmplitudeFromStats(sumAbsL, sumSqL, maxAbsL, frames, intensityScale)
			val ampR = channelAmplitudeFromStats(sumAbsR, sumSqR, maxAbsR, frames, intensityScale)
			return DualMotorEnvelope(ampL, ampR, safeDuration)
		}
	}
}

/**
 * Aggregates 10 ms PS5 haptic packets (~100 Hz) to ~30 ms updates for Bluetooth gamepad
 * VibratorManager without diluting short transients or flooding Binder/hid-playstation.
 */
class GamepadHapticsAggregator(
	private val windowFrames: Int = 3,
	private val minIntervalMs: Long = 30L,
	private val transientDeltaThreshold: Int = 40,
	val keepAliveDurationMs: Long = 120L
) {
	private var pendingMaxLeft = 0
	private var pendingMaxRight = 0
	private var pendingCount = 0
	private var isVibrating = false
	private var lastLeft = 0
	private var lastRight = 0
	private var lastEmitMs = -1L

	fun push(envelope: DualMotorEnvelope, nowMs: Long): DualMotorEnvelope? {
		pendingMaxLeft = maxOf(pendingMaxLeft, envelope.leftAmplitude.coerceIn(0, 255))
		pendingMaxRight = maxOf(pendingMaxRight, envelope.rightAmplitude.coerceIn(0, 255))
		pendingCount++

		val left = pendingMaxLeft
		val right = pendingMaxRight
		val isNonZero = left > 0 || right > 0

		if (!isVibrating) {
			if (!isNonZero) {
				clearPending()
				return null
			}
			isVibrating = true
			lastLeft = left
			lastRight = right
			lastEmitMs = nowMs
			clearPending()
			return DualMotorEnvelope(left, right, keepAliveDurationMs)
		}

		val isSharpTransient = isNonZero && (
			abs(left - lastLeft) >= transientDeltaThreshold ||
				abs(right - lastRight) >= transientDeltaThreshold
			)
		val elapsed = if (lastEmitMs < 0L) Long.MAX_VALUE else (nowMs - lastEmitMs)
		if (!isSharpTransient && pendingCount < windowFrames && elapsed < minIntervalMs) {
			return null
		}

		clearPending()
		lastEmitMs = nowMs
		if (!isNonZero) {
			isVibrating = false
			lastLeft = 0
			lastRight = 0
			return DualMotorEnvelope(0, 0, 10L)
		}
		lastLeft = left
		lastRight = right
		return DualMotorEnvelope(left, right, keepAliveDurationMs)
	}

	val isActive: Boolean get() = isVibrating

	/**
	 * Silence watchdog: if PS5 stops sending haptic frames or packets drop while vibrating,
	 * automatically resets vibrating state after [keepAliveDurationMs] and returns a stop envelope.
	 */
	fun checkWatchdog(nowMs: Long): DualMotorEnvelope? {
		if (!isVibrating || lastEmitMs < 0L) return null
		if (nowMs - lastEmitMs < keepAliveDurationMs) return null
		clearPending()
		isVibrating = false
		lastLeft = 0
		lastRight = 0
		lastEmitMs = nowMs
		return DualMotorEnvelope(0, 0, 10L)
	}

	private fun clearPending() {
		pendingMaxLeft = 0
		pendingMaxRight = 0
		pendingCount = 0
	}

	fun reset() {
		clearPending()
		isVibrating = false
		lastLeft = 0
		lastRight = 0
		lastEmitMs = -1L
	}

	companion object {
		/**
		 * Arbitration helper between classic RumbleEvent and PS5 HD Haptics PCM silence:
		 * prevents silent haptic frames from cancelling an active classic rumble effect.
		 */
		fun shouldSuppressSilentHapticsCancel(
			envelope: DualMotorEnvelope,
			nowMs: Long,
			activeLegacyRumbleUntilMs: Long
		): Boolean = envelope.isSilent && nowMs < activeLegacyRumbleUntilMs
	}
}

/**
 * Perceptual phone LRA (linear resonant actuator) haptics mapper with 45ms throttling
 * to prevent high-frequency cancel()/restart stutter when playing without a physical gamepad.
 */
class PhoneHapticsMapper(
	private val minIntervalMs: Long = 45L,
	private val transientDeltaThreshold: Int = 48,
	val keepAliveDurationMs: Long = 180L
) {
	private var lastEmitMs: Long = -1L
	private var lastAmplitude: Int = 0

	/**
	 * Combines heavy motor (left) and fine/detail motor (right) into a perceptually curved
	 * 0..255 amplitude suitable for phone linear motors.
	 */
	fun computePerceptualAmplitude(left: Int, right: Int): Int {
		val l = left.coerceIn(0, 255)
		val r = right.coerceIn(0, 255)
		if (l == 0 && r == 0) return 0
		val weighted = l * 0.72 + r * 0.28
		val peakBoost = maxOf(l, r) * 0.85
		val combined = maxOf(weighted, peakBoost) / 255.0
		val curved = combined.pow(0.72)
		return (curved * 255.0).roundToInt().coerceIn(1, 255)
	}

	/**
	 * Decides whether a new vibration update should be emitted at [nowMs].
	 * - Silent (0): emits once to cancel active vibration, suppresses repeated cancels.
	 * - Non-zero: emits immediately on idle->active or sharp transient (>= [transientDeltaThreshold]),
	 *   otherwise throttles to [minIntervalMs].
	 */
	fun shouldEmit(amplitude: Int, nowMs: Long): Boolean {
		val amp = amplitude.coerceIn(0, 255)
		if (amp == 0) {
			if (lastAmplitude == 0) return false
			lastAmplitude = 0
			lastEmitMs = nowMs
			return true
		}
		val wasIdle = lastAmplitude == 0
		val isTransient = abs(amp - lastAmplitude) >= transientDeltaThreshold
		val elapsed = if (lastEmitMs < 0L) Long.MAX_VALUE else (nowMs - lastEmitMs)
		if (wasIdle || isTransient || elapsed >= minIntervalMs) {
			lastAmplitude = amp
			lastEmitMs = nowMs
			return true
		}
		return false
	}

	fun reset() {
		lastEmitMs = -1L
		lastAmplitude = 0
	}

	companion object {
		fun shouldVibratePhone(rumbleEnabled: Boolean, externalGamepadConnected: Boolean): Boolean =
			rumbleEnabled && !externalGamepadConnected
	}
}

/**
 * Bounded zero-allocation ring buffer for incoming 10 ms 3000 Hz stereo haptic PCM frames.
 * Prevents single-slot AtomicReference overwrites from dropping short transient pulses
 * during UDP packet bursts or Binder IPC latency spikes.
 */
class HapticsPcmRingQueue(
	val capacity: Int = 12,
	val maxFrameBytes: Int = 256
) {
	private val lock = Any()
	private val slots = Array(capacity) { ByteArray(maxFrameBytes) }
	private val lengths = IntArray(capacity)
	private val scales = FloatArray(capacity)
	private var readIdx = 0
	private var writeIdx = 0
	private var count = 0

	@Volatile var overflowDroppedFrames: Long = 0L
		private set

	fun push(pcmBytes: ByteArray, intensityScale: Float): Boolean {
		val copyLen = min(pcmBytes.size, maxFrameBytes)
		if (copyLen < 4) return false
		synchronized(lock) {
			if (count >= capacity) {
				readIdx = (readIdx + 1) % capacity
				count--
				overflowDroppedFrames++
			}
			val slot = slots[writeIdx]
			pcmBytes.copyInto(slot, destinationOffset = 0, startIndex = 0, endIndex = copyLen)
			lengths[writeIdx] = copyLen
			scales[writeIdx] = intensityScale
			writeIdx = (writeIdx + 1) % capacity
			count++
			return true
		}
	}

	/**
	 * Polls the next queued PCM frame into [outBuf] without allocating heap memory.
	 * Returns frame byte length or `-1` when empty; writes the frame scale into [outScale]`[0]`.
	 */
	fun pollInto(outBuf: ByteArray, outScale: FloatArray): Int {
		synchronized(lock) {
			if (count <= 0) return -1
			val len = min(lengths[readIdx], outBuf.size)
			slots[readIdx].copyInto(outBuf, destinationOffset = 0, startIndex = 0, endIndex = len)
			outScale[0] = scales[readIdx]
			readIdx = (readIdx + 1) % capacity
			count--
			return len
		}
	}

	fun size(): Int = synchronized(lock) { count }

	fun clear() {
		synchronized(lock) {
			readIdx = 0
			writeIdx = 0
			count = 0
		}
	}
}

/**
 * Splits 3000 Hz DualSense stereo voice-coil PCM frames into low-frequency heavy rumble
 * (`leftAmplitude` -> FF_RUMBLE strong_magnitude) and high-frequency transient detail
 * (`rightAmplitude` -> FF_RUMBLE weak_magnitude) with perceptual compression and stiction lift.
 */
class DualSenseHapticBandAnalyzer {
	companion object {
		private const val NOISE_FLOOR_SCALED = 100.0
		private const val NOISE_PEAK_MIN = 256
		// 1st-order IIR crossover at ~140 Hz for Fs = 3000 Hz: alpha = 2*pi*fc / (Fs + 2*pi*fc) ~= 0.227..0.254
		private const val LOWPASS_ALPHA = 0.254f
		private const val STICTION_FLOOR = 15
		private const val PERCEPTUAL_GAMMA = 0.72f
		private const val MIN_ACTIVE_DRIVE = 0.0025f

		fun mapPerceptualMotorAmplitude(drive: Float, intensityScale: Float): Int {
			if (drive <= MIN_ACTIVE_DRIVE || intensityScale <= 0f) return 0
			val floor = if (intensityScale >= 0.5f) {
				STICTION_FLOOR
			} else {
				(STICTION_FLOOR.toFloat() * (intensityScale / 0.5f)).roundToInt().coerceAtLeast(1)
			}
			val curved = drive.coerceIn(0f, 1f).pow(PERCEPTUAL_GAMMA)
			return (floor + curved * (255 - floor)).roundToInt().coerceIn(floor, 255)
		}
	}

	private var lpL = 0f
	private var lpR = 0f
	private var prevL = 0f
	private var prevR = 0f
	private var hasPrev = false

	fun reset() {
		lpL = 0f
		lpR = 0f
		prevL = 0f
		prevR = 0f
		hasPrev = false
	}

	fun analyzePcmSamples(
		stereoSamples: ShortArray,
		intensityScale: Float = 1.0f,
		durationMs: Long = 10L
	): DualMotorEnvelope {
		val frames = stereoSamples.size / 2
		if (frames <= 0 || intensityScale <= 0f) {
			return DualMotorEnvelope(0, 0, durationMs.coerceAtLeast(10L))
		}
		val bytes = ByteArray(frames * 4)
		for (i in 0 until frames) {
			val l = stereoSamples[i * 2].toInt()
			val r = stereoSamples[i * 2 + 1].toInt()
			val base = i * 4
			bytes[base] = (l and 0xFF).toByte()
			bytes[base + 1] = ((l ushr 8) and 0xFF).toByte()
			bytes[base + 2] = (r and 0xFF).toByte()
			bytes[base + 3] = ((r ushr 8) and 0xFF).toByte()
		}
		return analyzePcmBytes(bytes, bytes.size, intensityScale, durationMs)
	}

	fun analyzePcmBytes(
		stereoPcmBytes: ByteArray,
		length: Int = stereoPcmBytes.size,
		intensityScale: Float = 1.0f,
		durationMs: Long = 10L
	): DualMotorEnvelope {
		val safeDuration = durationMs.coerceAtLeast(10L)
		val effectiveLen = min(stereoPcmBytes.size, length)
		val frames = effectiveLen / 4
		if (frames <= 0 || intensityScale <= 0f) {
			return DualMotorEnvelope(0, 0, safeDuration)
		}

		var sumAbsL = 0.0
		var sumAbsR = 0.0
		var sumSqL = 0.0
		var sumSqR = 0.0
		var maxAbsL = 0
		var maxAbsR = 0

		var lowSqL = 0.0
		var lowSqR = 0.0
		var highSqL = 0.0
		var highSqR = 0.0
		var lowPeak = 0f
		var highPeak = 0f
		var slewPeak = 0f

		for (i in 0 until frames) {
			val base = i * 4
			val lRaw = ((stereoPcmBytes[base + 1].toInt() shl 8) or (stereoPcmBytes[base].toInt() and 0xFF)).toShort().toInt()
			val rRaw = ((stereoPcmBytes[base + 3].toInt() shl 8) or (stereoPcmBytes[base + 2].toInt() and 0xFF)).toShort().toInt()
			val absL = abs(lRaw)
			val absR = abs(rRaw)
			sumAbsL += absL
			sumAbsR += absR
			if (absL > maxAbsL) maxAbsL = absL
			if (absR > maxAbsR) maxAbsR = absR

			val lNorm = lRaw / 32768f
			val rNorm = rRaw / 32768f
			sumSqL += (lNorm * lNorm).toDouble()
			sumSqR += (rNorm * rNorm).toDouble()

			lpL += LOWPASS_ALPHA * (lNorm - lpL)
			lpR += LOWPASS_ALPHA * (rNorm - lpR)
			val hpL = lNorm - lpL
			val hpR = rNorm - lpR

			lowSqL += (lpL * lpL).toDouble()
			lowSqR += (lpR * lpR).toDouble()
			highSqL += (hpL * hpL).toDouble()
			highSqR += (hpR * hpR).toDouble()

			val absLp = maxOf(abs(lpL), abs(lpR))
			if (absLp > lowPeak) lowPeak = absLp
			val absHp = maxOf(abs(hpL), abs(hpR))
			if (absHp > highPeak) highPeak = absHp

			val slew = if (hasPrev) maxOf(abs(lNorm - prevL), abs(rNorm - prevR)) else absHp
			if (slew > slewPeak) slewPeak = slew
			prevL = lNorm
			prevR = rNorm
			hasPrev = true
		}

		val leftSilent = (sumAbsL / frames) * 2.0 <= NOISE_FLOOR_SCALED && maxAbsL < NOISE_PEAK_MIN
		val rightSilent = (sumAbsR / frames) * 2.0 <= NOISE_FLOOR_SCALED && maxAbsR < NOISE_PEAK_MIN
		if (leftSilent && rightSilent) {
			lpL *= 0.5f
			lpR *= 0.5f
			prevL = 0f
			prevR = 0f
			return DualMotorEnvelope(0, 0, safeDuration)
		}

		val rmsL = sqrt(sumSqL / frames).toFloat()
		val rmsR = sqrt(sumSqR / frames).toFloat()
		val peakL = maxAbsL / 32768f
		val peakR = maxAbsR / 32768f

		val lowRmsL = sqrt(lowSqL / frames).toFloat()
		val lowRmsR = sqrt(lowSqR / frames).toFloat()
		val highRmsL = sqrt(highSqL / frames).toFloat()
		val highRmsR = sqrt(highSqR / frames).toFloat()

		val lowBand = maxOf(lowRmsL, lowRmsR * 0.90f, lowPeak * 0.42f)
		val highBand = maxOf(highRmsR, highRmsL * 0.92f, highPeak * 0.48f, slewPeak * 0.55f)
		val broadL = maxOf(rmsL, peakL * 0.35f)
		val broadR = maxOf(rmsR, peakR * 0.35f)

		val heavyDrive = (0.72f * lowBand + 0.28f * broadL) * intensityScale
		val detailDrive = (0.76f * highBand + 0.24f * broadR) * intensityScale

		return DualMotorEnvelope(
			leftAmplitude = mapPerceptualMotorAmplitude(heavyDrive, intensityScale),
			rightAmplitude = mapPerceptualMotorAmplitude(detailDrive, intensityScale),
			durationMs = safeDuration
		)
	}
}

sealed class BluetoothWaveformCommand {
	object Cancel : BluetoothWaveformCommand()

	data class Waveform(
		val timings: LongArray,
		val heavyAmplitudes: IntArray,
		val detailAmplitudes: IntArray,
		val endsWithSilence: Boolean
	) : BluetoothWaveformCommand() {
		override fun equals(other: Any?): Boolean {
			if (this === other) return true
			if (other !is Waveform) return false
			return timings.contentEquals(other.timings) &&
				heavyAmplitudes.contentEquals(other.heavyAmplitudes) &&
				detailAmplitudes.contentEquals(other.detailAmplitudes) &&
				endsWithSilence == other.endsWithSilence
		}

		override fun hashCode(): Int {
			var result = timings.contentHashCode()
			result = 31 * result + heavyAmplitudes.contentHashCode()
			result = 31 * result + detailAmplitudes.contentHashCode()
			result = 31 * result + endsWithSilence.hashCode()
			return result
		}
	}
}

/**
 * Preserves 10 ms sub-frame DualSense haptic texture by batching steps into multi-step
 * `VibrationEffect.createWaveform` commands instead of collapsing 30 ms windows to one peak.
 */
class BluetoothWaveformBatcher(
	val stepDurationMs: Long = 10L,
	val minDispatchIntervalMs: Long = 20L,
	val maxBatchSteps: Int = 4,
	val transientDeltaThreshold: Int = 32,
	val steadySkipDelta: Int = 4,
	val steadyRefreshIntervalMs: Long = 55L,
	val sustainTailMs: Long = 90L
) {
	private val maxPendingSteps = maxBatchSteps * 2
	private val pendingHeavy = IntArray(maxPendingSteps)
	private val pendingDetail = IntArray(maxPendingSteps)
	private var pendingCount = 0

	private var isVibrating = false
	private var lastHeavy = 0
	private var lastDetail = 0
	private var lastDispatchMs = -1L

	val hasPendingSteps: Boolean get() = pendingCount > 0
	val isActive: Boolean get() = isVibrating

	fun pushStep(heavy: Int, detail: Int) {
		val h = heavy.coerceIn(0, 255)
		val d = detail.coerceIn(0, 255)
		if (pendingCount >= maxPendingSteps) {
			for (i in 1 until pendingCount) {
				pendingHeavy[i - 1] = pendingHeavy[i]
				pendingDetail[i - 1] = pendingDetail[i]
			}
			pendingCount--
		}
		pendingHeavy[pendingCount] = h
		pendingDetail[pendingCount] = d
		pendingCount++
	}

	fun flushIfReady(nowMs: Long, force: Boolean = false): BluetoothWaveformCommand? {
		if (pendingCount <= 0) return null

		var anyNonZero = false
		var hasTransient = false
		for (i in 0 until pendingCount) {
			val h = pendingHeavy[i]
			val d = pendingDetail[i]
			if (h > 0 || d > 0) {
				anyNonZero = true
			}
			if (abs(h - lastHeavy) >= transientDeltaThreshold || abs(d - lastDetail) >= transientDeltaThreshold) {
				hasTransient = true
			}
		}

		if (!isVibrating && !anyNonZero) {
			pendingCount = 0
			return null
		}

		val elapsed = if (lastDispatchMs < 0L) Long.MAX_VALUE else (nowMs - lastDispatchMs)
		val ready = force ||
			(!isVibrating && anyNonZero) ||
			hasTransient ||
			pendingCount >= maxBatchSteps ||
			(pendingCount >= 2 && elapsed >= minDispatchIntervalMs) ||
			elapsed >= minDispatchIntervalMs

		if (!ready) return null

		val count = pendingCount
		pendingCount = 0
		lastDispatchMs = nowMs

		if (!anyNonZero) {
			isVibrating = false
			lastHeavy = 0
			lastDetail = 0
			return BluetoothWaveformCommand.Cancel
		}

		if (isVibrating && !force && elapsed < steadyRefreshIntervalMs) {
			var allSteady = true
			for (i in 0 until count) {
				if (abs(pendingHeavy[i] - lastHeavy) > steadySkipDelta ||
					abs(pendingDetail[i] - lastDetail) > steadySkipDelta
				) {
					allSteady = false
					break
				}
			}
			if (allSteady) {
				return null
			}
		}

		// Coalesce adjacent identical steps while preserving sub-frame texture transitions.
		val mergedTimings = LongArray(count)
		val mergedHeavy = IntArray(count)
		val mergedDetail = IntArray(count)
		var outIdx = 0
		for (i in 0 until count) {
			val h = pendingHeavy[i]
			val d = pendingDetail[i]
			if (outIdx > 0 && mergedHeavy[outIdx - 1] == h && mergedDetail[outIdx - 1] == d) {
				mergedTimings[outIdx - 1] += stepDurationMs
			} else {
				mergedTimings[outIdx] = stepDurationMs
				mergedHeavy[outIdx] = h
				mergedDetail[outIdx] = d
				outIdx++
			}
		}

		val lastStepSilent = mergedHeavy[outIdx - 1] == 0 && mergedDetail[outIdx - 1] == 0
		var effectiveLen = outIdx
		while (effectiveLen > 0 && mergedHeavy[effectiveLen - 1] == 0 && mergedDetail[effectiveLen - 1] == 0) {
			effectiveLen--
		}
		if (effectiveLen == 0) {
			isVibrating = false
			lastHeavy = 0
			lastDetail = 0
			return BluetoothWaveformCommand.Cancel
		}

		// Ensure a single short non-zero pulse has >= 12 ms stroke so physical motors actually spin up.
		if (effectiveLen == 1 && mergedTimings[0] < 12L) {
			mergedTimings[0] = 12L
		}

		val timings = mergedTimings.copyOf(effectiveLen)
		val heavyArr = mergedHeavy.copyOf(effectiveLen)
		val detailArr = mergedDetail.copyOf(effectiveLen)

		if (lastStepSilent) {
			// Ends cleanly on a silent frame: let the waveform naturally finish without tail overhang.
			isVibrating = false
			lastHeavy = 0
			lastDetail = 0
		} else {
			timings[effectiveLen - 1] += sustainTailMs
			isVibrating = true
			lastHeavy = heavyArr[effectiveLen - 1]
			lastDetail = detailArr[effectiveLen - 1]
		}

		return BluetoothWaveformCommand.Waveform(
			timings = timings,
			heavyAmplitudes = heavyArr,
			detailAmplitudes = detailArr,
			endsWithSilence = lastStepSilent
		)
	}

	fun checkWatchdog(nowMs: Long): BluetoothWaveformCommand? {
		if (!isVibrating || lastDispatchMs < 0L) return null
		if (nowMs - lastDispatchMs < sustainTailMs + 30L) return null
		pendingCount = 0
		isVibrating = false
		lastHeavy = 0
		lastDetail = 0
		lastDispatchMs = nowMs
		return BluetoothWaveformCommand.Cancel
	}

	fun reset() {
		pendingCount = 0
		isVibrating = false
		lastHeavy = 0
		lastDetail = 0
		lastDispatchMs = -1L
	}
}

/**
 * Translates PS5 DualSense adaptive trigger effect payloads (0x01, 0x02, 0x06, 0x21..0x27)
 * plus live L2/R2 travel state into tactile trigger pulses over Bluetooth FF_RUMBLE.
 */
class BluetoothTriggerHapticsSynthesizer {
	companion object {
		const val EFFECT_OFF = 0x00
		const val EFFECT_SIMPLE_FEEDBACK = 0x01
		const val EFFECT_SIMPLE_WEAPON = 0x02
		const val EFFECT_CLEAR = 0x05
		const val EFFECT_SIMPLE_VIBRATION = 0x06
		const val EFFECT_FEEDBACK = 0x21
		const val EFFECT_SLOPE_FEEDBACK = 0x22
		const val EFFECT_MULTI_FEEDBACK = 0x23
		const val EFFECT_WEAPON = 0x25
		const val EFFECT_VIBRATION = 0x26
		const val EFFECT_MULTI_VIBRATION = 0x27

		private const val STATIC_FEEDBACK_DECAY_MS = 120L
		private const val DETENT_PULSE_MS = 18L
		private const val DETENT_HYSTERESIS = 8
	}

	private class TriggerChannelState {
		var effectType: Int = EFFECT_CLEAR
		val data = ByteArray(10)
		var lastPos: Int = 0
		var lastMotionMs: Long = 0L
		var detentBroken: Boolean = false
		var detentPulseUntilMs: Long = 0L
		var detentPulseHeavy: Int = 0
		var detentPulseDetail: Int = 0

		fun clearEffect() {
			effectType = EFFECT_CLEAR
			data.fill(0)
			detentBroken = false
			detentPulseUntilMs = 0L
			detentPulseHeavy = 0
			detentPulseDetail = 0
		}

		fun resetAll() {
			clearEffect()
			lastPos = 0
			lastMotionMs = 0L
		}
	}

	private val left = TriggerChannelState()
	private val right = TriggerChannelState()

	fun updateEffects(
		leftType: Byte,
		leftData: ByteArray,
		rightType: Byte,
		rightData: ByteArray
	) {
		updateSingleChannel(left, leftType.toInt() and 0xFF, leftData)
		updateSingleChannel(right, rightType.toInt() and 0xFF, rightData)
	}

	private fun updateSingleChannel(ch: TriggerChannelState, type: Int, src: ByteArray) {
		if (type == EFFECT_OFF || type == EFFECT_CLEAR) {
			ch.clearEffect()
			return
		}
		val copyLen = min(10, src.size)
		val typeChanged = ch.effectType != type
		var dataChanged = typeChanged
		for (i in 0 until 10) {
			val nextByte = if (i < copyLen) src[i] else 0
			if (ch.data[i] != nextByte) {
				ch.data[i] = nextByte
				dataChanged = true
			}
		}
		ch.effectType = type
		if (dataChanged) {
			// Allow a newly armed trigger wall/detent to fire cleanly on the next pull.
			ch.detentBroken = false
		}
	}

	fun hasActiveEffect(): Boolean =
		isEffectActive(left.effectType) || isEffectActive(right.effectType)

	fun isVibrationLoopActive(l2Pos: UByte, r2Pos: UByte): Boolean =
		isChannelInActiveVibrationZone(left, l2Pos.toInt() and 0xFF) ||
			isChannelInActiveVibrationZone(right, r2Pos.toInt() and 0xFF)

	private fun isEffectActive(type: Int): Boolean =
		type != EFFECT_OFF && type != EFFECT_CLEAR

	private fun isChannelInActiveVibrationZone(ch: TriggerChannelState, pos: Int): Boolean {
		if (pos <= 4) return false
		return when (ch.effectType) {
			EFFECT_SIMPLE_VIBRATION -> pos >= (ch.data[0].toInt() and 0xFF) && (ch.data[1].toInt() and 0xFF) > 0
			EFFECT_VIBRATION -> {
				val activeZones = (ch.data[0].toInt() and 0xFF) or ((ch.data[1].toInt() and 0x03) shl 8)
				val zone = ((pos * 10) ushr 8).coerceIn(0, 9)
				(activeZones and (1 shl zone)) != 0
			}
			EFFECT_MULTI_VIBRATION -> {
				val zone = ((pos * 10) ushr 8).coerceIn(0, 9)
				(ch.data[min(9, maxOf(1, zone))].toInt() and 0xFF) > 0
			}
			else -> false
		}
	}

	fun synthesize(
		l2Pos: UByte,
		r2Pos: UByte,
		nowMs: Long,
		triggerScale: Float
	): DualMotorEnvelope {
		if (triggerScale <= 0f || !hasActiveEffect()) {
			return DualMotorEnvelope(0, 0, 10L)
		}
		val (lHeavy, lDetail) = evalChannel(left, l2Pos.toInt() and 0xFF, nowMs)
		val (rHeavy, rDetail) = evalChannel(right, r2Pos.toInt() and 0xFF, nowMs)

		val rawHeavy = maxOf(lHeavy, rHeavy)
		val rawDetail = maxOf(lDetail, rDetail)
		val heavy = (rawHeavy * triggerScale).roundToInt().coerceIn(0, 255)
		val detail = (rawDetail * triggerScale).roundToInt().coerceIn(0, 255)
		return DualMotorEnvelope(heavy, detail, 10L)
	}

	private fun evalChannel(ch: TriggerChannelState, pos: Int, nowMs: Long): Pair<Int, Int> {
		val type = ch.effectType
		if (!isEffectActive(type)) {
			ch.lastPos = pos
			return 0 to 0
		}

		val delta = abs(pos - ch.lastPos)
		if (delta >= 2) {
			ch.lastMotionMs = nowMs
		}
		ch.lastPos = pos

		if (nowMs < ch.detentPulseUntilMs) {
			return ch.detentPulseHeavy to ch.detentPulseDetail
		}

		fun ub(idx: Int): Int = ch.data[idx].toInt() and 0xFF
		val zone = ((pos * 10) ushr 8).coerceIn(0, 9)
		val idleMs = if (ch.lastMotionMs <= 0L) Long.MAX_VALUE else (nowMs - ch.lastMotionMs)
		val motionGain = when {
			delta >= 4 -> 1.0f
			idleMs <= 35L -> 0.85f
			idleMs < STATIC_FEEDBACK_DECAY_MS ->
				1.0f - (idleMs.toFloat() / STATIC_FEEDBACK_DECAY_MS.toFloat())
			else -> 0.0f
		}.coerceIn(0f, 1f)

		return when (type) {
			EFFECT_SIMPLE_FEEDBACK -> {
				val startPos = ub(0)
				val strength = ub(1) / 255f
				if (pos < startPos || strength <= 0f || motionGain <= 0f) {
					0 to 0
				} else {
					val level = (0.35f + 0.65f * strength) * motionGain
					(level * 48f).roundToInt() to (level * 96f).roundToInt()
				}
			}
			EFFECT_FEEDBACK -> {
				val activeZones = ub(0) or ((ub(1) and 0x03) shl 8)
				if ((activeZones and (1 shl zone)) == 0 || motionGain <= 0f) {
					0 to 0
				} else {
					val force3 = extract3BitZoneValue(ch.data, zone)
					val strength = (force3 + 1) / 8f
					val level = strength * motionGain
					(level * 52f).roundToInt() to (level * 104f).roundToInt()
				}
			}
			EFFECT_SLOPE_FEEDBACK -> {
				val startZone = (ub(0) and 0x0F).coerceIn(0, 9)
				val endZone = ((ub(0) ushr 4) and 0x0F).coerceIn(startZone, 9)
				if (zone < startZone || zone > endZone || motionGain <= 0f) {
					0 to 0
				} else {
					val startForce = ((ub(1) and 0x07) + 1) / 8f
					val endForce = (((ub(1) ushr 3) and 0x07) + 1) / 8f
					val span = maxOf(1, endZone - startZone)
					val t = (zone - startZone).toFloat() / span.toFloat()
					val strength = startForce + (endForce - startForce) * t
					val level = strength * motionGain
					(level * 52f).roundToInt() to (level * 104f).roundToInt()
				}
			}
			EFFECT_MULTI_FEEDBACK -> {
				var maxByte = 0
				for (i in 0 until 10) maxByte = maxOf(maxByte, ub(i))
				val denom = if (maxByte <= 8) 8f else 255f
				val raw = ub(zone)
				if (raw <= 0 || motionGain <= 0f) {
					0 to 0
				} else {
					val level = (raw / denom).coerceIn(0f, 1f) * motionGain
					(level * 52f).roundToInt() to (level * 104f).roundToInt()
				}
			}
			EFFECT_SIMPLE_WEAPON -> {
				val startPos = ub(0)
				val endPos = maxOf(startPos + 4, ub(1))
				val strength = (ub(2).coerceAtLeast(64)) / 255f
				if (pos <= (startPos - DETENT_HYSTERESIS).coerceAtLeast(0)) {
					ch.detentBroken = false
					return 0 to 0
				}
				if (!ch.detentBroken && pos >= endPos) {
					ch.detentBroken = true
					ch.detentPulseUntilMs = nowMs + DETENT_PULSE_MS
					ch.detentPulseHeavy = (140f + 95f * strength).roundToInt().coerceIn(0, 255)
					ch.detentPulseDetail = (195f + 60f * strength).roundToInt().coerceIn(0, 255)
					return ch.detentPulseHeavy to ch.detentPulseDetail
				}
				if (ch.detentBroken || pos < startPos || motionGain <= 0f) {
					0 to 0
				} else {
					val level = (0.4f + 0.6f * strength) * motionGain
					(level * 40f).roundToInt() to (level * 84f).roundToInt()
				}
			}
			EFFECT_WEAPON -> {
				val activeZones = ub(0) or ((ub(1) and 0x03) shl 8)
				val (startZone, endZone) = findStartEndZones(activeZones)
				val startPos = ((startZone * 255) / 10).coerceIn(0, 240)
				val breakPos = (((endZone + 1) * 255) / 10).coerceIn(startPos + 12, 248)
				val strength = ((ub(2) and 0x07) + 1) / 8f

				if (pos <= (startPos - DETENT_HYSTERESIS).coerceAtLeast(0)) {
					ch.detentBroken = false
					return 0 to 0
				}
				if (!ch.detentBroken && pos >= breakPos) {
					ch.detentBroken = true
					ch.detentPulseUntilMs = nowMs + DETENT_PULSE_MS
					ch.detentPulseHeavy = (135f + 100f * strength).roundToInt().coerceIn(0, 255)
					ch.detentPulseDetail = (190f + 65f * strength).roundToInt().coerceIn(0, 255)
					return ch.detentPulseHeavy to ch.detentPulseDetail
				}
				if (ch.detentBroken || pos < startPos || motionGain <= 0f) {
					0 to 0
				} else {
					val level = strength * motionGain
					(level * 44f).roundToInt() to (level * 90f).roundToInt()
				}
			}
			EFFECT_SIMPLE_VIBRATION -> {
				val startPos = ub(0)
				val amp = ub(1) / 255f
				val freqHz = ub(2).coerceIn(8, 90)
				if (pos < startPos || amp <= 0f) {
					0 to 0
				} else {
					sampleTriggerOscillation(amp, freqHz, nowMs)
				}
			}
			EFFECT_VIBRATION -> {
				val activeZones = ub(0) or ((ub(1) and 0x03) shl 8)
				if (pos <= 4 || (activeZones and (1 shl zone)) == 0) {
					0 to 0
				} else {
					val amp = (extract3BitZoneValue(ch.data, zone) + 1) / 8f
					val rawFreq = ub(8).takeIf { it > 0 } ?: ub(6).takeIf { it > 0 } ?: 30
					val freqHz = rawFreq.coerceIn(8, 90)
					sampleTriggerOscillation(amp, freqHz, nowMs)
				}
			}
			EFFECT_MULTI_VIBRATION -> {
				if (pos <= 4) {
					0 to 0
				} else {
					val rawFreq = ub(0).takeIf { it > 0 } ?: 28
					val ampByte = ub(min(9, maxOf(1, zone)))
					if (ampByte <= 0) {
						0 to 0
					} else {
						val amp = (if (ampByte <= 8) ampByte / 8f else ampByte / 255f).coerceIn(0f, 1f)
						sampleTriggerOscillation(amp, rawFreq.coerceIn(8, 90), nowMs)
					}
				}
			}
			else -> 0 to 0
		}
	}

	private fun sampleTriggerOscillation(amplitude: Float, freqHz: Int, nowMs: Long): Pair<Int, Int> {
		val phase = 2.0 * PI * freqHz.toDouble() * (nowMs.toDouble() / 1000.0)
		// Half-wave rectified pulse creates crisp tactile beats at 10-20ms BT cadence.
		val wave = ((sin(phase) + 1.0) * 0.5).toFloat()
		val envelope = if (wave < 0.25f) 0f else ((wave - 0.25f) / 0.75f)
		if (envelope <= 0.05f) return 0 to 0
		val level = amplitude.coerceIn(0f, 1f) * envelope
		val heavy = (level * 115f).roundToInt().coerceIn(0, 255)
		val detail = (level * 210f).roundToInt().coerceIn(0, 255)
		return heavy to detail
	}

	private fun extract3BitZoneValue(data: ByteArray, zone: Int): Int {
		// Bytes P2..P5 hold 30 bits: 3 bits per zone (0..9)
		val packed = (data[2].toInt() and 0xFF) or
			((data[3].toInt() and 0xFF) shl 8) or
			((data[4].toInt() and 0xFF) shl 16) or
			((data[5].toInt() and 0xFF) shl 24)
		return (packed ushr (zone * 3)) and 0x07
	}

	private fun findStartEndZones(activeZones: Int): Pair<Int, Int> {
		var start = 3
		var end = 6
		var foundStart = false
		for (z in 0 until 10) {
			if ((activeZones and (1 shl z)) != 0) {
				if (!foundStart) {
					start = z
					foundStart = true
				}
				end = z
			}
		}
		return start to end
	}

	fun reset() {
		left.resetAll()
		right.resetAll()
	}
}

/**
 * Parses DualSense 64-byte USB HID input report (report ID 0x01) into [ControllerState].
 */
object DualSenseUsbInputParser {
	fun parseUsbInputReport(report: ByteArray, ps5Touchpad: Boolean = true): ControllerState? {
		val out = ControllerState()
		return if (parseUsbInputReportInto(report, out, ps5Touchpad)) out else null
	}

	/**
	 * Parses DualSense 64-byte USB HID input report (report ID 0x01) in-place into [out]
	 * to avoid per-packet heap allocations on the USB reader thread.
	 */
	fun parseUsbInputReportInto(
		report: ByteArray,
		out: ControllerState,
		ps5Touchpad: Boolean = true,
		reportLength: Int = report.size
	): Boolean {
		val effectiveLength = min(report.size, reportLength)
		if (effectiveLength < 44 || report[0] != 0x01.toByte()) return false

		fun ubyte(idx: Int): Int = report[idx].toInt() and 0xFF
		fun axis(v: Int): Short = (((v - 128) / 127.0f).coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()

		val lx = axis(ubyte(1))
		val ly = axis(ubyte(2))
		val rx = axis(ubyte(3))
		val ry = axis(ubyte(4))
		val l2 = ubyte(5).toUByte()
		val r2 = ubyte(6).toUByte()

		val b8 = ubyte(8)
		val b9 = ubyte(9)
		val b10 = ubyte(10)

		var buttons = 0U
		when (b8 and 0x0F) {
			0 -> buttons = buttons or ControllerState.BUTTON_DPAD_UP
			1 -> buttons = buttons or ControllerState.BUTTON_DPAD_UP or ControllerState.BUTTON_DPAD_RIGHT
			2 -> buttons = buttons or ControllerState.BUTTON_DPAD_RIGHT
			3 -> buttons = buttons or ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_DOWN
			4 -> buttons = buttons or ControllerState.BUTTON_DPAD_DOWN
			5 -> buttons = buttons or ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_DOWN
			6 -> buttons = buttons or ControllerState.BUTTON_DPAD_LEFT
			7 -> buttons = buttons or ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_UP
		}
		if ((b8 and 0x10) != 0) buttons = buttons or ControllerState.BUTTON_BOX
		if ((b8 and 0x20) != 0) buttons = buttons or ControllerState.BUTTON_CROSS
		if ((b8 and 0x40) != 0) buttons = buttons or ControllerState.BUTTON_MOON
		if ((b8 and 0x80) != 0) buttons = buttons or ControllerState.BUTTON_PYRAMID

		if ((b9 and 0x01) != 0) buttons = buttons or ControllerState.BUTTON_L1
		if ((b9 and 0x02) != 0) buttons = buttons or ControllerState.BUTTON_R1
		if ((b9 and 0x10) != 0) buttons = buttons or ControllerState.BUTTON_SHARE
		if ((b9 and 0x20) != 0) buttons = buttons or ControllerState.BUTTON_OPTIONS
		if ((b9 and 0x40) != 0) buttons = buttons or ControllerState.BUTTON_L3
		if ((b9 and 0x80) != 0) buttons = buttons or ControllerState.BUTTON_R3

		if ((b10 and 0x01) != 0) buttons = buttons or ControllerState.BUTTON_PS
		if ((b10 and 0x02) != 0) buttons = buttons or ControllerState.BUTTON_TOUCHPAD

		out.buttons = buttons
		out.l2State = l2
		out.r2State = r2
		out.leftX = lx
		out.leftY = ly
		out.rightX = rx
		out.rightY = ry

		val maxTouchX = if (ps5Touchpad) 1919 else 1920
		val maxTouchY = if (ps5Touchpad) 1079 else 942
		val p0Raw = ubyte(33)
		val t0 = out.touches[0]
		if ((p0Raw and 0x80) == 0) {
			t0.x = ((ubyte(34)) or ((ubyte(35) and 0x0F) shl 8)).coerceIn(0, maxTouchX).toUShort()
			t0.y = (((ubyte(35) and 0xF0) ushr 4) or (ubyte(36) shl 4)).coerceIn(0, maxTouchY).toUShort()
			t0.id = (p0Raw and 0x7F).toByte()
		} else {
			t0.x = 0U
			t0.y = 0U
			t0.id = -1
		}
		val p1Raw = ubyte(37)
		val t1 = out.touches[1]
		if ((p1Raw and 0x80) == 0) {
			t1.x = ((ubyte(38)) or ((ubyte(39) and 0x0F) shl 8)).coerceIn(0, maxTouchX).toUShort()
			t1.y = (((ubyte(39) and 0xF0) ushr 4) or (ubyte(40) shl 4)).coerceIn(0, maxTouchY).toUShort()
			t1.id = (p1Raw and 0x7F).toByte()
		} else {
			t1.x = 0U
			t1.y = 0U
			t1.id = -1
		}
		return true
	}
}

/**
 * Cached metadata for a connected external/Bluetooth gamepad so the 100Hz haptics pipeline
 * never performs per-frame InputDevice Binder IPCs.
 */
data class CachedGamepadDevice(
	val deviceId: Int,
	val name: String,
	val vendorId: Int,
	val productId: Int,
	val isDualSense: Boolean,
	val vibratorIds: IntArray,
	val hasAmplitudeControl: BooleanArray,
	val vibratorManager: Any?,
	val legacyVibrator: Vibrator?,
	val legacyHasVibrator: Boolean,
	val legacyHasAmplitudeControl: Boolean,
	val lightsManager: Any?,
	val hasRgbLight: Boolean,
	val hasPlayerIdLight: Boolean
)

@RequiresApi(Build.VERSION_CODES.S)
private object GamepadLightsApi31 {
	fun inspectLights(device: InputDevice): Triple<LightsManager?, Boolean, Boolean> {
		return try {
			val lm = device.lightsManager
			val lights = lm.lights
			val hasRgb = lights.any { it.hasRgbControl() }
			val hasPlayer = lights.any { it.type == Light.LIGHT_TYPE_PLAYER_ID }
			Triple(lm, hasRgb, hasPlayer)
		} catch (_: Exception) {
			Triple(null, false, false)
		}
	}

	fun applyLights(
		lm: LightsManager,
		existingSession: LightsManager.LightsSession?,
		rgb: Triple<Int, Int, Int>?,
		playerIndex: Int?
	): LightsManager.LightsSession? {
		val lights = lm.lights
		if (lights.isEmpty()) return existingSession
		val requestBuilder = LightsRequest.Builder()
		var added = false
		if (rgb != null) {
			val argb = Color.rgb(
				rgb.first.coerceIn(0, 255),
				rgb.second.coerceIn(0, 255),
				rgb.third.coerceIn(0, 255)
			)
			for (light in lights) {
				if (light.hasRgbControl()) {
					requestBuilder.addLight(light, LightState.Builder().setColor(argb).build())
					added = true
				}
			}
		}
		if (playerIndex != null) {
			val playerId = (playerIndex + 1).coerceIn(1, 8)
			for (light in lights) {
				if (light.type == Light.LIGHT_TYPE_PLAYER_ID) {
					requestBuilder.addLight(light, LightState.Builder().setPlayerId(playerId).build())
					added = true
				}
			}
		}
		if (!added) return existingSession
		val session = existingSession ?: lm.openSession()
		session.requestLights(requestBuilder.build())
		return session
	}

	fun closeSession(session: Any?) {
		runCatching { (session as? LightsManager.LightsSession)?.close() }
	}
}

/**
 * DualSense UsbManager HID passthrough with automatic Android 12+ dual-motor vibration fallback
 * and USB_DIR_IN input report reader so adaptive triggers never disable DualSense buttons/sticks.
 */
class DualSenseUsbTransport(private val context: Context) {
	companion object {
		const val ACTION_USB_PERMISSION = "com.metallic.chiaki.USB_PERMISSION"
		const val MIN_HAPTICS_GAIN = 0.0f
		const val MAX_HAPTICS_GAIN = 2.0f
		const val DEFAULT_HAPTICS_GAIN = 1.0f
		private const val LEGACY_RUMBLE_DURATION_MS = 2000L
		private const val BT_BATCH_FLUSH_DELAY_MS = 20L
		private const val BT_TRIGGER_LOOP_MS = 20L
	}

	private val usbManager: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager
	private val phoneHapticsMapper = PhoneHapticsMapper()
	private val hapticsRingQueue = HapticsPcmRingQueue()
	private val bandAnalyzer = DualSenseHapticBandAnalyzer()
	private val btWaveformBatcher = BluetoothWaveformBatcher()
	private val triggerSynthesizer = BluetoothTriggerHapticsSynthesizer()
	private val usbHapticsAggregator = GamepadHapticsAggregator(
		windowFrames = 2,
		minIntervalMs = 15L,
		transientDeltaThreshold = 32,
		keepAliveDurationMs = 120L
	)
	private val pipelineLock = Any()
	private val hapticsLock = Any()
	private val usbWriteLock = Any()
	private val lightsLock = Any()
	private var hapticsThread: HandlerThread? = null
	private var hapticsHandler: Handler? = null
	private val pcmScratch = ByteArray(256)
	private val scaleScratch = FloatArray(1)
	@Volatile private var pendingHapticsIntensityScale: Float = 1f
	@Volatile private var latestL2Pos: UByte = 0U
	@Volatile private var latestR2Pos: UByte = 0U
	@Volatile private var activeLegacyLeft: Int = 0
	@Volatile private var activeLegacyRight: Int = 0
	@Volatile private var activeLegacyRumbleUntilMs: Long = 0L
	@Volatile private var triggerSynthLoopScheduled: Boolean = false
	@Volatile private var btBatchFlushScheduled: Boolean = false
	@Volatile private var drainQueued: Boolean = false
	private val usbReportScratch = ByteArray(DualSenseHidProtocol.USB_REPORT_SIZE)

	private fun effectiveLegacyRumbleLocked(nowMs: Long): Pair<Int, Int> {
		if (activeLegacyRumbleUntilMs <= 0L || nowMs >= activeLegacyRumbleUntilMs) {
			activeLegacyLeft = 0
			activeLegacyRight = 0
			activeLegacyRumbleUntilMs = 0L
			return 0 to 0
		}
		return activeLegacyLeft to activeLegacyRight
	}

	private fun currentTriggerScale(): Float =
		if (rumbleEnabled && bluetoothTriggerHapticsEnabled) {
			intensityState.triggerMultiplier * userHapticsGain
		} else {
			0f
		}

	private fun synthesizeTriggerEnvelopeLocked(nowMs: Long): DualMotorEnvelope {
		if (isConnected) return DualMotorEnvelope(0, 0, 10L)
		return triggerSynthesizer.synthesize(latestL2Pos, latestR2Pos, nowMs, currentTriggerScale())
	}

	private fun dispatchBluetoothStepAndFlushLocked(
		heavy: Int,
		detail: Int,
		nowMs: Long,
		forceFlush: Boolean = false
	) {
		val (legacyL, legacyR) = effectiveLegacyRumbleLocked(nowMs)
		val mergedHeavy = maxOf(heavy, legacyL)
		val mergedDetail = maxOf(detail, legacyR)
		btWaveformBatcher.pushStep(mergedHeavy, mergedDetail)
		val cmd = btWaveformBatcher.flushIfReady(nowMs, force = forceFlush)
		if (cmd != null) {
			cancelBtBatchFlushLocked()
			if (cmd is BluetoothWaveformCommand.Cancel) {
				cancelHapticsWatchdog()
			} else {
				scheduleHapticsWatchdog()
			}
			applyGamepadWaveform(cmd)
		} else if (btWaveformBatcher.hasPendingSteps && !btBatchFlushScheduled) {
			scheduleBtBatchFlushLocked()
		}
	}

	private val btBatchFlushRunnable = Runnable {
		if (closed) return@Runnable
		synchronized(pipelineLock) {
			btBatchFlushScheduled = false
			if (isConnected || !hasGamepadVibrator()) {
				btWaveformBatcher.reset()
				return@Runnable
			}
			val nowMs = SystemClock.elapsedRealtime()
			val cmd = btWaveformBatcher.flushIfReady(nowMs, force = true) ?: return@Runnable
			if (cmd is BluetoothWaveformCommand.Cancel) {
				cancelHapticsWatchdog()
			} else {
				scheduleHapticsWatchdog()
			}
			applyGamepadWaveform(cmd)
		}
	}

	private val triggerSynthLoopRunnable = Runnable {
		if (closed) return@Runnable
		var keepLooping = false
		synchronized(pipelineLock) {
			triggerSynthLoopScheduled = false
			if (isConnected || !bluetoothTriggerHapticsEnabled || intensityState.isTriggerSuppressed) {
				return@Runnable
			}
			val nowMs = SystemClock.elapsedRealtime()
			val trigEnv = synthesizeTriggerEnvelopeLocked(nowMs)
			val hasGamepadVib = hasGamepadVibrator()
			if (hasGamepadVib) {
				phoneHapticsMapper.reset()
				if (phoneVibratorActive) cancelPhoneVibrator()
				if (!trigEnv.isSilent || btWaveformBatcher.isActive || btWaveformBatcher.hasPendingSteps) {
					dispatchBluetoothStepAndFlushLocked(trigEnv.leftAmplitude, trigEnv.rightAmplitude, nowMs, forceFlush = !trigEnv.isSilent)
				}
			} else if (PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled && currentTriggerScale() > 0f, externalGamepadConnected = false)) {
				val (legacyL, legacyR) = effectiveLegacyRumbleLocked(nowMs)
				val merged = DualMotorEnvelope(maxOf(trigEnv.leftAmplitude, legacyL), maxOf(trigEnv.rightAmplitude, legacyR), phoneHapticsMapper.keepAliveDurationMs)
				if (!merged.isSilent || phoneVibratorActive) {
					applyFallbackVibration(merged)
				}
			}
			keepLooping = triggerSynthesizer.isVibrationLoopActive(latestL2Pos, latestR2Pos)
		}
		if (keepLooping) {
			scheduleTriggerSynthLoop()
		}
	}

	private val drainHapticsRunnable = Runnable {
		drainQueued = false
		while (!closed) {
			val len = hapticsRingQueue.pollInto(pcmScratch, scaleScratch)
			if (len < 4) break
			val frameScale = scaleScratch[0]
			val isEdge = activeProfile?.family == ControllerFamily.DUALSENSE_EDGE
			val combinedIntensity = intensityState.combinedIntensityByte
			val nowMs = SystemClock.elapsedRealtime()
			synchronized(pipelineLock) {
				val envelope = bandAnalyzer.analyzePcmBytes(
					stereoPcmBytes = pcmScratch,
					length = len,
					intensityScale = frameScale,
					durationMs = 10L
				)
				if (isConnected) {
					phoneHapticsMapper.reset()
					if (phoneVibratorActive) cancelPhoneVibrator()
					val (legacyL, legacyR) = effectiveLegacyRumbleLocked(nowMs)
					val mergedEnvelope = DualMotorEnvelope(
						leftAmplitude = maxOf(envelope.leftAmplitude, legacyL),
						rightAmplitude = maxOf(envelope.rightAmplitude, legacyR),
						durationMs = usbHapticsAggregator.keepAliveDurationMs
					)
					val aggregated = usbHapticsAggregator.push(mergedEnvelope, nowMs)
					if (aggregated != null) {
						if (aggregated.isSilent) {
							cancelHapticsWatchdog()
						} else {
							scheduleHapticsWatchdog()
						}
						synchronized(usbWriteLock) {
							if (isConnected) {
								DualSenseHidProtocol.buildUsbOutputReportInto(
									report = usbReportScratch,
									rumbleLeft = aggregated.leftAmplitude,
									rumbleRight = aggregated.rightAmplitude,
									enableRumble = true,
									isDualSenseEdge = isEdge,
									intensity = combinedIntensity
								)
								sendOutputReport(usbReportScratch)
							}
						}
					}
				} else if (hasGamepadVibrator()) {
					phoneHapticsMapper.reset()
					if (phoneVibratorActive) cancelPhoneVibrator()
					val trigEnv = synthesizeTriggerEnvelopeLocked(nowMs)
					val stepHeavy = maxOf(envelope.leftAmplitude, trigEnv.leftAmplitude)
					val stepDetail = maxOf(envelope.rightAmplitude, trigEnv.rightAmplitude)
					dispatchBluetoothStepAndFlushLocked(stepHeavy, stepDetail, nowMs)
				} else {
					val trigEnv = synthesizeTriggerEnvelopeLocked(nowMs)
					val (legacyL, legacyR) = effectiveLegacyRumbleLocked(nowMs)
					val mergedEnvelope = DualMotorEnvelope(
						leftAmplitude = maxOf(envelope.leftAmplitude, trigEnv.leftAmplitude, legacyL),
						rightAmplitude = maxOf(envelope.rightAmplitude, trigEnv.rightAmplitude, legacyR),
						durationMs = phoneHapticsMapper.keepAliveDurationMs
					)
					if (PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled && (frameScale > 0f || currentTriggerScale() > 0f), externalGamepadConnected = false)) {
						applyFallbackVibration(mergedEnvelope)
					} else if (phoneVibratorActive) {
						phoneHapticsMapper.reset()
						cancelPhoneVibrator()
					}
				}
			}
		}
	}
	@Volatile private var cachedGamepads: List<CachedGamepadDevice> = emptyList()
	@Volatile private var gamepadCacheInitialized: Boolean = false
	private val activeLightsSessions = mutableMapOf<Int, Any>()
	@Volatile private var lastLedRgb: Triple<Int, Int, Int>? = null
	@Volatile private var lastPlayerIndex: Int? = null
	private val hapticsWatchdogRunnable = Runnable {
		val nowMs = SystemClock.elapsedRealtime()
		synchronized(pipelineLock) {
			val (legacyL, legacyR) = effectiveLegacyRumbleLocked(nowMs)
			if (legacyL > 0 || legacyR > 0) {
				scheduleHapticsWatchdog()
				return@Runnable
			}
			if (isConnected) {
				val stopEnvelope = usbHapticsAggregator.checkWatchdog(nowMs) ?: return@Runnable
				val isEdge = activeProfile?.family == ControllerFamily.DUALSENSE_EDGE
				synchronized(usbWriteLock) {
					if (isConnected) {
						DualSenseHidProtocol.buildUsbOutputReportInto(
							report = usbReportScratch,
							rumbleLeft = stopEnvelope.leftAmplitude,
							rumbleRight = stopEnvelope.rightAmplitude,
							enableRumble = true,
							isDualSenseEdge = isEdge,
							intensity = intensityState.combinedIntensityByte
						)
						sendOutputReport(usbReportScratch)
					}
				}
			} else if (hasGamepadVibrator()) {
				val stopCmd = btWaveformBatcher.checkWatchdog(nowMs) ?: return@Runnable
				applyGamepadWaveform(stopCmd)
			}
		}
	}
	@Volatile var rumbleEnabled: Boolean = true
		set(value) {
			val prev = field
			field = value
			if (prev && !value && !closed) {
				postHapticsTask {
					stopUsbRumbleIfConnected()
					cancelAllGamepadVibrations()
				}
			}
		}
	@Volatile var directUsbEnabled: Boolean = true
		private set
	@Volatile var bluetoothTriggerHapticsEnabled: Boolean = true
		private set
	@Volatile var userHapticsGain: Float = DEFAULT_HAPTICS_GAIN
		private set
	@Volatile private var intensityState = DualSenseIntensityState()
	@Volatile private var phoneVibratorActive = false
	@Volatile private var closed = false
	@Volatile private var rumbleEventsReceived: Long = 0L
	@Volatile private var hapticsFramesReceived: Long = 0L
	@Volatile private var gamepadVibrationsEmitted: Long = 0L
	@Volatile private var waveformBatchesEmitted: Long = 0L
	@Volatile private var triggerEffectsReceived: Long = 0L
	@Volatile private var triggerEffectsSent: Long = 0L
	@Volatile private var triggerEffectsDroppedNoUsb: Long = 0L
	@Volatile private var usbWriteFailures: Long = 0L
	@Volatile private var lastLeftTriggerType: Int = -1
	@Volatile private var lastRightTriggerType: Int = -1
	@Volatile private var loggedFirstHapticsFrame = false
	@Volatile private var loggedFirstGamepadVibration = false
	@Volatile private var loggedFirstTriggerEffect = false
	@Volatile private var loggedBtTriggerNotice = false
	@Volatile private var lastUsbWriteErrorLogMs = 0L
	@Volatile private var lastGamepadName: String = ""
	@Volatile private var lastVibratorCount: Int = 0
	@Volatile private var lastLeftAmplitude: Int = 0
	@Volatile private var lastRightAmplitude: Int = 0
	@Volatile private var lastError: String? = null
	@Volatile private var cachedTriggerEffects: CachedTriggerEffects? = null
	@Volatile var ps5TouchpadMode: Boolean = true
	var onUsbInputState: ((ControllerState) -> Unit)? = null
	var onUsbConnectionChanged: ((Boolean) -> Unit)? = null

	private data class CachedTriggerEffects(
		val leftType: Byte,
		val leftData: ByteArray,
		val rightType: Byte,
		val rightData: ByteArray
	)

	val isTriggerSuppressed: Boolean get() = intensityState.isTriggerSuppressed
	val combinedIntensityByte: Int get() = intensityState.combinedIntensityByte
	val isClosed: Boolean get() = closed

	fun reopenForSession() {
		synchronized(hapticsLock) {
			closed = false
		}
	}

	fun resetPs5Intensities() {
		reopenForSession()
		intensityState = DualSenseIntensityState()
		cachedTriggerEffects = null
		latestL2Pos = 0U
		latestR2Pos = 0U
		loggedFirstHapticsFrame = false
		loggedFirstGamepadVibration = false
		loggedFirstTriggerEffect = false
		loggedBtTriggerNotice = false
		lastLeftTriggerType = -1
		lastRightTriggerType = -1
		hapticsRingQueue.clear()
		synchronized(pipelineLock) {
			activeLegacyLeft = 0
			activeLegacyRight = 0
			activeLegacyRumbleUntilMs = 0L
			bandAnalyzer.reset()
			btWaveformBatcher.reset()
			usbHapticsAggregator.reset()
			triggerSynthesizer.reset()
		}
	}

	fun setDirectUsbEnabled(enabled: Boolean) {
		val previous = directUsbEnabled
		directUsbEnabled = enabled
		if (!enabled) {
			if (isConnected) {
				stopRumbleAndClearTriggers()
				closeUsbConnectionLocked()
			}
		} else if (!previous && !closed && !isConnected) {
			openIfAvailable()
		}
	}

	fun setBluetoothTriggerHapticsEnabled(enabled: Boolean) {
		bluetoothTriggerHapticsEnabled = enabled
		if (!enabled && !closed) {
			postHapticsTask {
				synchronized(pipelineLock) {
					triggerSynthesizer.reset()
				}
			}
		}
	}

	fun onTriggerInputUpdated(l2: UByte, r2: UByte) {
		val prevL2 = latestL2Pos
		val prevR2 = latestR2Pos
		latestL2Pos = l2
		latestR2Pos = r2
		if (closed || isConnected || !bluetoothTriggerHapticsEnabled || intensityState.isTriggerSuppressed) return
		if (!triggerSynthesizer.hasActiveEffect()) return
		if (prevL2 == l2 && prevR2 == r2 && !triggerSynthesizer.isVibrationLoopActive(l2, r2)) return
		if (!triggerSynthLoopScheduled) {
			triggerSynthLoopScheduled = true
			postHapticsRunnable(triggerSynthLoopRunnable)
		}
	}

	fun setPs5HapticIntensity(level: Int) {
		val updated = intensityState.copy(hapticLevel = level)
		intensityState = updated
		if (updated.hapticMultiplier <= 0f) {
			hapticsRingQueue.clear()
			postHapticsTask {
				stopUsbRumbleIfConnected()
				synchronized(pipelineLock) {
					activeLegacyLeft = 0
					activeLegacyRight = 0
					activeLegacyRumbleUntilMs = 0L
					bandAnalyzer.reset()
					btWaveformBatcher.reset()
					usbHapticsAggregator.reset()
				}
				applyGamepadVibration(DualMotorEnvelope(0, 0, 10L))
				phoneHapticsMapper.reset()
				cancelPhoneVibrator()
			}
		}
	}

	fun setPs5TriggerIntensity(level: Int) {
		val updated = intensityState.copy(triggerLevel = level)
		intensityState = updated
		if (updated.isTriggerSuppressed) {
			synchronized(pipelineLock) {
				triggerSynthesizer.reset()
			}
			clearAdaptiveTriggers()
			return
		}
		val cached = cachedTriggerEffects ?: return
		if (isConnected) {
			sendTriggerEffectsInternal(
				leftType = cached.leftType,
				leftData = cached.leftData,
				rightType = cached.rightType,
				rightData = cached.rightData,
				intensity = updated.combinedIntensityByte
			)
		} else if (bluetoothTriggerHapticsEnabled) {
			synchronized(pipelineLock) {
				triggerSynthesizer.updateEffects(cached.leftType, cached.leftData, cached.rightType, cached.rightData)
			}
		}
	}

	fun setHapticsGain(gain: Float) {
		val clamped = if (gain.isFinite()) gain.coerceIn(MIN_HAPTICS_GAIN, MAX_HAPTICS_GAIN) else DEFAULT_HAPTICS_GAIN
		userHapticsGain = clamped
		if (clamped <= 0f) {
			hapticsRingQueue.clear()
			postHapticsTask {
				stopUsbRumbleIfConnected()
				cancelAllGamepadVibrations()
			}
		}
	}

	private fun getOrCreateHapticsHandlerLocked(): Handler? {
		if (closed) return null
		return hapticsHandler ?: HandlerThread("chiaki-haptics").let { thread ->
			thread.start()
			hapticsThread = thread
			Handler(thread.looper).also { hapticsHandler = it }
		}
	}

	private fun postHapticsRunnable(runnable: Runnable) {
		val handler = synchronized(hapticsLock) { getOrCreateHapticsHandlerLocked() } ?: return
		handler.post(runnable)
	}

	private fun postHapticsTask(block: () -> Unit) {
		val handler = synchronized(hapticsLock) { getOrCreateHapticsHandlerLocked() } ?: return
		handler.post(block)
	}

	private fun scheduleBtBatchFlushLocked() {
		val handler = synchronized(hapticsLock) {
			if (closed) return
			getOrCreateHapticsHandlerLocked()
		} ?: return
		btBatchFlushScheduled = true
		handler.removeCallbacks(btBatchFlushRunnable)
		handler.postDelayed(btBatchFlushRunnable, BT_BATCH_FLUSH_DELAY_MS)
	}

	private fun cancelBtBatchFlushLocked() {
		btBatchFlushScheduled = false
		synchronized(hapticsLock) {
			hapticsHandler?.removeCallbacks(btBatchFlushRunnable)
		}
	}

	private fun scheduleTriggerSynthLoop() {
		val handler = synchronized(hapticsLock) {
			if (closed) return
			getOrCreateHapticsHandlerLocked()
		} ?: return
		if (!triggerSynthLoopScheduled) {
			triggerSynthLoopScheduled = true
			handler.removeCallbacks(triggerSynthLoopRunnable)
			handler.postDelayed(triggerSynthLoopRunnable, BT_TRIGGER_LOOP_MS)
		}
	}

	private fun scheduleHapticsWatchdog() {
		val handler = synchronized(hapticsLock) {
			if (closed) return
			hapticsHandler
		} ?: return
		handler.removeCallbacks(hapticsWatchdogRunnable)
		val timeoutMs = if (isConnected) {
			usbHapticsAggregator.keepAliveDurationMs + 20L
		} else {
			btWaveformBatcher.sustainTailMs + 30L
		}
		handler.postDelayed(hapticsWatchdogRunnable, timeoutMs)
	}

	private fun cancelHapticsWatchdog() {
		synchronized(hapticsLock) {
			hapticsHandler?.removeCallbacks(hapticsWatchdogRunnable)
		}
	}

	private fun ensureGamepadCacheInitialized(): List<CachedGamepadDevice> {
		if (!gamepadCacheInitialized) {
			refreshConnectedGamepads()
		}
		return cachedGamepads
	}

	/**
	 * Refreshes cached external/Bluetooth gamepad metadata (vibrators, amplitude control, LightsManager).
	 * Called on session start and InputDeviceListener hotplug callbacks to avoid per-frame Binder IPCs.
	 */
	fun refreshConnectedGamepads() {
		val discovered = mutableListOf<CachedGamepadDevice>()
		try {
			for (deviceId in InputDevice.getDeviceIds()) {
				val device = InputDevice.getDevice(deviceId) ?: continue
				if (!GamepadDeviceClassifier.isPhysicalGamepad(device)) continue

				val isDs = ControllerMappingTable.isDualSense(device.vendorId, device.productId, device.name)
				var vmObj: Any? = null
				var vibIds = IntArray(0)
				var ampControls = BooleanArray(0)
				var legacyVib: Vibrator? = null
				var legacyHasVib = false
				var legacyHasAmp = false
				var lmObj: Any? = null
				var hasRgb = false
				var hasPlayer = false

				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
					runCatching {
						val vm = device.vibratorManager
						val ids = vm.vibratorIds
						vmObj = vm
						vibIds = ids
						ampControls = BooleanArray(ids.size) { idx ->
							runCatching { vm.getVibrator(ids[idx]).hasAmplitudeControl() }.getOrDefault(false)
						}
					}
					val (lm, rgb, player) = GamepadLightsApi31.inspectLights(device)
					lmObj = lm
					hasRgb = rgb
					hasPlayer = player
				} else {
					@Suppress("DEPRECATION")
					val v = device.vibrator
					legacyVib = v
					legacyHasVib = runCatching { v.hasVibrator() }.getOrDefault(false)
					legacyHasAmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && legacyHasVib) {
						runCatching { v.hasAmplitudeControl() }.getOrDefault(false)
					} else {
						false
					}
				}

				discovered.add(
					CachedGamepadDevice(
						deviceId = deviceId,
						name = device.name ?: "Gamepad",
						vendorId = device.vendorId,
						productId = device.productId,
						isDualSense = isDs,
						vibratorIds = vibIds,
						hasAmplitudeControl = ampControls,
						vibratorManager = vmObj,
						legacyVibrator = legacyVib,
						legacyHasVibrator = legacyHasVib,
						legacyHasAmplitudeControl = legacyHasAmp,
						lightsManager = lmObj,
						hasRgbLight = hasRgb,
						hasPlayerIdLight = hasPlayer
					)
				)
			}
		} catch (e: Exception) {
			lastError = e.message ?: e.javaClass.simpleName
		}

		cachedGamepads = discovered
		gamepadCacheInitialized = true

		// Close LightsSessions for any disconnected devices
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			val activeIds = discovered.map { it.deviceId }.toSet()
			synchronized(lightsLock) {
				val iter = activeLightsSessions.entries.iterator()
				while (iter.hasNext()) {
					val entry = iter.next()
					if (entry.key !in activeIds) {
						GamepadLightsApi31.closeSession(entry.value)
						iter.remove()
					}
				}
			}
		}

		// Re-apply cached LED / player index to newly attached Bluetooth gamepads
		val rgb = lastLedRgb
		val player = lastPlayerIndex
		if (!isConnected && !closed && (rgb != null || player != null) && discovered.any { it.hasRgbLight || it.hasPlayerIdLight }) {
			postHapticsTask {
				applyBluetoothLights(rgb = rgb, playerIndex = player)
			}
		}
	}

	fun hasBluetoothDualSenseConnected(): Boolean {
		if (isConnected) return false
		return ensureGamepadCacheInitialized().any { it.isDualSense }
	}

	fun hasGamepadVibrator(): Boolean {
		if (isConnected) return true
		return ensureGamepadCacheInitialized().any {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) it.vibratorIds.isNotEmpty() else it.legacyHasVibrator
		}
	}

	fun triggerTransportMode(): String = when {
		isConnected -> "usb_hid"
		hasBluetoothDualSenseConnected() && bluetoothTriggerHapticsEnabled -> "bluetooth_haptic_synth"
		hasBluetoothDualSenseConnected() -> "bluetooth_unsupported"
		else -> "none"
	}

	fun hapticsTransportMode(): String {
		if (isConnected) return "usb_hid"
		val pads = ensureGamepadCacheInitialized()
		if (pads.isNotEmpty()) {
			val maxVib = pads.maxOfOrNull {
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) it.vibratorIds.size else if (it.legacyHasVibrator) 1 else 0
			} ?: 0
			return when {
				maxVib >= 2 -> "bt_dual_motor_waveform"
				maxVib == 1 -> "bt_single_motor"
				rumbleEnabled && userHapticsGain > 0f && intensityState.hapticMultiplier > 0f -> "bt_phone_fallback"
				else -> "bt_no_vibrator"
			}
		}
		return if (rumbleEnabled && userHapticsGain > 0f && intensityState.hapticMultiplier > 0f) "phone_lra" else "none"
	}

	fun getHapticsDiagnostics(): Map<String, Any?> {
		val pads = ensureGamepadCacheInitialized()
		val btVibCount = pads.maxOfOrNull {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) it.vibratorIds.size else if (it.legacyHasVibrator) 1 else 0
		} ?: 0
		val btHasAmp = pads.any {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) it.hasAmplitudeControl.any { c -> c } else it.legacyHasAmplitudeControl
		}
		val btLightsSupported = pads.any { it.hasRgbLight || it.hasPlayerIdLight }
		val btLightsActive = synchronized(lightsLock) { activeLightsSessions.isNotEmpty() }
		return mapOf(
			"closed" to closed,
			"directUsbEnabled" to directUsbEnabled,
			"bluetoothTriggerHapticsEnabled" to bluetoothTriggerHapticsEnabled,
			"btTriggerSimActive" to (!isConnected && bluetoothTriggerHapticsEnabled && triggerSynthesizer.hasActiveEffect()),
			"usbConnected" to isConnected,
			"btDualSenseConnected" to hasBluetoothDualSenseConnected(),
			"triggerTransportMode" to triggerTransportMode(),
			"hapticsMode" to hapticsTransportMode(),
			"cachedGamepadCount" to pads.size,
			"btVibratorCount" to btVibCount,
			"btHasAmplitudeControl" to btHasAmp,
			"btLightsSupported" to btLightsSupported,
			"btLightsActive" to btLightsActive,
			"externalGamepadConnected" to hasExternalGamepadConnected(),
			"rumbleEnabled" to rumbleEnabled,
			"userHapticsGain" to userHapticsGain,
			"hapticMultiplier" to intensityState.hapticMultiplier,
			"combinedIntensityByte" to intensityState.combinedIntensityByte,
			"rumbleEventsReceived" to rumbleEventsReceived,
			"hapticsFramesReceived" to hapticsFramesReceived,
			"ringDroppedFrames" to hapticsRingQueue.overflowDroppedFrames,
			"gamepadVibrationsEmitted" to gamepadVibrationsEmitted,
			"waveformBatchesEmitted" to waveformBatchesEmitted,
			"triggerEffectsReceived" to triggerEffectsReceived,
			"triggerEffectsSent" to triggerEffectsSent,
			"triggerEffectsDroppedNoUsb" to triggerEffectsDroppedNoUsb,
			"usbWriteFailures" to usbWriteFailures,
			"lastLeftTriggerType" to lastLeftTriggerType,
			"lastRightTriggerType" to lastRightTriggerType,
			"lastGamepadName" to lastGamepadName,
			"lastVibratorCount" to lastVibratorCount,
			"lastLeftAmplitude" to lastLeftAmplitude,
			"lastRightAmplitude" to lastRightAmplitude,
			"lastError" to lastError
		)
	}

	private var connection: UsbDeviceConnection? = null
	private var activeDevice: UsbDevice? = null
	private var hidInterface: UsbInterface? = null
	private var outEndpoint: UsbEndpoint? = null
	private var inEndpoint: UsbEndpoint? = null
	private var inputThread: Thread? = null
	@Volatile private var readingInput = false
	private var activeProfile: ControllerProfile? = null
	private var permissionReceiver: BroadcastReceiver? = null
	private var usbHotplugReceiver: BroadcastReceiver? = null
	private var permissionRequestedFor: String? = null

	val isConnected: Boolean get() = connection != null && hidInterface != null
	val activeUsbProfile: ControllerProfile? get() = activeProfile

	fun buildConnectionSnapshot(hasTouchpadDevice: Boolean, hasGamepadImu: Boolean): ControllerConnectionSnapshot {
		val systemProfiles = ensureGamepadCacheInitialized().map {
			ControllerMappingTable.resolve(it.vendorId, it.productId, it.name)
		}
		return ControllerConnectionResolver.resolve(
			usbConnected = isConnected,
			usbProfile = activeProfile,
			systemGamepads = systemProfiles,
			hasTouchpadDevice = hasTouchpadDevice,
			hasGamepadImu = hasGamepadImu,
			hapticsMode = hapticsTransportMode(),
			triggerMode = triggerTransportMode()
		)
	}

	private fun ensureUsbHotplugReceiverRegistered() {
		if (usbHotplugReceiver != null) return
		runCatching {
			val receiver = object : BroadcastReceiver() {
				override fun onReceive(ctx: Context?, intent: Intent?) {
					val action = intent?.action ?: return
					val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
						intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
					} else {
						@Suppress("DEPRECATION")
						intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
					} ?: return
					if (action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
						if (!closed && directUsbEnabled && ControllerMappingTable.isDualSense(dev.vendorId, dev.productId)) {
							Log.i("DualSenseUsbTransport", "USB DualSense attached: vid=0x${dev.vendorId.toString(16)} pid=0x${dev.productId.toString(16)}")
							openIfAvailable()
						}
					} else if (action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
						val detachedKey = "${dev.deviceName}:${dev.vendorId}:${dev.productId}"
						if (permissionRequestedFor == detachedKey) {
							permissionRequestedFor = null
						}
						val current = activeDevice
						if (current != null && (current.deviceId == dev.deviceId || current.deviceName == dev.deviceName)) {
							Log.i("DualSenseUsbTransport", "USB DualSense detached: ${dev.deviceName}")
							closeUsbConnectionLocked()
						}
					}
				}
			}
			val filter = IntentFilter().apply {
				addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
				addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
			}
			ContextCompat.registerReceiver(
				context.applicationContext,
				receiver,
				filter,
				ContextCompat.RECEIVER_EXPORTED
			)
			usbHotplugReceiver = receiver
		}
	}

	fun openIfAvailable(): Boolean {
		reopenForSession()
		ensureUsbHotplugReceiverRegistered()
		if (!directUsbEnabled) {
			Log.i("DualSenseUsbTransport", "DualSense direct USB disabled in settings")
			return false
		}
		if (isConnected) return true
		val manager = usbManager ?: return false
		val device = manager.deviceList.values.firstOrNull {
			ControllerMappingTable.isDualSense(it.vendorId, it.productId)
		}
		if (device == null) {
			if (hasBluetoothDualSenseConnected() && !loggedBtTriggerNotice) {
				loggedBtTriggerNotice = true
				Log.i(
					"DualSenseUsbTransport",
					"DualSense connected via Bluetooth; Android restricts raw BT HID output reports (0x31), so Adaptive Triggers require a USB-C OTG cable"
				)
			}
			return false
		}
		if (!manager.hasPermission(device)) {
			Log.i("DualSenseUsbTransport", "Requesting USB permission for DualSense ${device.deviceName}")
			requestPermission(manager, device)
			return false
		}
		return openDevice(device)
	}

	private fun requestPermission(manager: UsbManager, device: UsbDevice) {
		val key = "${device.deviceName}:${device.vendorId}:${device.productId}"
		if (permissionRequestedFor == key) return
		permissionRequestedFor = key
		runCatching {
			if (permissionReceiver == null) {
				val receiver = object : BroadcastReceiver() {
					override fun onReceive(ctx: Context?, intent: Intent?) {
						if (intent?.action != ACTION_USB_PERMISSION) return
						val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
						val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
							intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
						} else {
							@Suppress("DEPRECATION")
							intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
						}
						if (dev != null) {
							val key = "${dev.deviceName}:${dev.vendorId}:${dev.productId}"
							if (permissionRequestedFor == key) {
								permissionRequestedFor = null
							}
						}
						if (granted && dev != null && !closed && directUsbEnabled) {
							openDevice(dev)
						}
					}
				}
				permissionReceiver = receiver
				ContextCompat.registerReceiver(
					context.applicationContext,
					receiver,
					IntentFilter(ACTION_USB_PERMISSION),
					ContextCompat.RECEIVER_NOT_EXPORTED
				)
			}
			val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
				PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
			} else {
				PendingIntent.FLAG_UPDATE_CURRENT
			}
			val appContext = context.applicationContext
			val pi = PendingIntent.getBroadcast(
				appContext,
				0,
				Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName),
				flags
			)
			manager.requestPermission(device, pi)
		}.onFailure { err ->
			if (permissionRequestedFor == key) {
				permissionRequestedFor = null
			}
			lastError = err.message ?: err.javaClass.simpleName
		}
	}

	fun openDevice(device: UsbDevice): Boolean {
		val manager = usbManager ?: return false
		if (closed || !directUsbEnabled) return false
		if (!ControllerMappingTable.isDualSense(device.vendorId, device.productId)) return false
		val iface = (0 until device.interfaceCount)
			.map { device.getInterface(it) }
			.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID }
			?: return false
		val opened = synchronized(usbWriteLock) {
			if (closed || !directUsbEnabled) return@synchronized false
			if (isConnected) return@synchronized true
			val conn = manager.openDevice(device) ?: return@synchronized false
			if (!conn.claimInterface(iface, true)) {
				conn.close()
				return@synchronized false
			}
			var outEp: UsbEndpoint? = null
			var inEp: UsbEndpoint? = null
			for (i in 0 until iface.endpointCount) {
				val ep = iface.getEndpoint(i)
				if (ep.direction == UsbConstants.USB_DIR_OUT &&
					(ep.type == UsbConstants.USB_ENDPOINT_XFER_INT || ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK)
				) {
					outEp = ep
				} else if (ep.direction == UsbConstants.USB_DIR_IN &&
					(ep.type == UsbConstants.USB_ENDPOINT_XFER_INT || ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK)
				) {
					inEp = ep
				}
			}
			connection = conn
			activeDevice = device
			hidInterface = iface
			outEndpoint = outEp
			inEndpoint = inEp
			activeProfile = ControllerMappingTable.resolve(device.vendorId, device.productId, device.productName ?: "DualSense")
			startInputReaderLocked(conn, inEp)
			Log.i(
				"DualSenseUsbTransport",
				"Opened DualSense USB HID: name=${device.productName}, vid=0x${device.vendorId.toString(16)}, pid=0x${device.productId.toString(16)}, iface=${iface.id}, outEp=${outEp != null}, inEp=${inEp != null}"
			)
			true
		}
		if (!opened) return false
		val cached = cachedTriggerEffects
		if (cached != null && !intensityState.isTriggerSuppressed) {
			sendTriggerEffectsInternal(
				leftType = cached.leftType,
				leftData = cached.leftData,
				rightType = cached.rightType,
				rightData = cached.rightData,
				intensity = intensityState.combinedIntensityByte
			)
		} else {
			clearAdaptiveTriggers()
		}
		val cachedRgb = lastLedRgb
		val cachedPlayer = lastPlayerIndex
		if (cachedRgb != null || cachedPlayer != null) {
			postHapticsTask {
				if (isConnected) {
					sendOutputReport(
						DualSenseHidProtocol.buildUsbOutputReport(
							ledRgb = cachedRgb,
							playerLights = cachedPlayer
						)
					)
				}
			}
		}
		onUsbConnectionChanged?.invoke(true)
		return true
	}

	private fun startInputReaderLocked(conn: UsbDeviceConnection, inEp: UsbEndpoint?) {
		if (inEp == null || readingInput) return
		readingInput = true
		val maxSize = inEp.maxPacketSize.coerceIn(64, 128)
		inputThread = Thread({
			runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
			val buf = ByteArray(maxSize)
			// Double-buffered ControllerState avoids per-packet GC allocation while staying race-free
			val stateBuffers = arrayOf(ControllerState(), ControllerState())
			var bufIdx = 0
			while (readingInput && connection === conn) {
				val n = conn.bulkTransfer(inEp, buf, buf.size, 250)
				if (n > 0) {
					val target = stateBuffers[bufIdx]
					val parsed = DualSenseUsbInputParser.parseUsbInputReportInto(
						report = buf,
						out = target,
						ps5Touchpad = ps5TouchpadMode,
						reportLength = n
					)
					if (parsed) {
						bufIdx = bufIdx xor 1
						onUsbInputState?.invoke(target)
					}
				}
			}
		}, "chiaki-dualsense-in").apply {
			isDaemon = true
			start()
		}
	}

	fun sendOutputReport(report: ByteArray): Boolean = synchronized(usbWriteLock) {
		val conn = connection ?: return@synchronized false
		val ep = outEndpoint
		if (ep != null) {
			val written = conn.bulkTransfer(ep, report, report.size, 50)
			if (written >= 0) return@synchronized true
		}
		// Fallback to HID SET_REPORT (Output, report ID = report[0])
		val reportId = report[0].toInt() and 0xFF
		val value = (0x02 shl 8) or reportId
		val index = hidInterface?.id ?: 0
		val ctrlWritten = conn.controlTransfer(0x21, 0x09, value, index, report, report.size, 50)
		if (ctrlWritten >= 0) return@synchronized true
		usbWriteFailures++
		lastError = "USB HID output write failed (bulk/controlTransfer=$ctrlWritten)"
		val nowMs = SystemClock.elapsedRealtime()
		if (nowMs - lastUsbWriteErrorLogMs >= 2000L) {
			lastUsbWriteErrorLogMs = nowMs
			Log.w("DualSenseUsbTransport", lastError ?: "USB write failed")
		}
		false
	}

	private fun closeUsbConnectionLocked() {
		var wasConnected = false
		synchronized(usbWriteLock) {
			wasConnected = isConnected
			readingInput = false
			runCatching { inputThread?.interrupt() }
			inputThread = null
			try {
				hidInterface?.let { connection?.releaseInterface(it) }
				connection?.close()
			} catch (_: Exception) {
			} finally {
				connection = null
				activeDevice = null
				hidInterface = null
				outEndpoint = null
				inEndpoint = null
				activeProfile = null
			}
		}
		if (wasConnected) {
			onUsbInputState?.invoke(ControllerState())
			onUsbConnectionChanged?.invoke(false)
		}
	}

	fun hasExternalGamepadConnected(): Boolean {
		if (isConnected) return true
		return ensureGamepadCacheInitialized().isNotEmpty()
	}

	fun onExternalGamepadStateChanged(connected: Boolean) {
		refreshConnectedGamepads()
		if (connected && hasGamepadVibrator()) {
			phoneHapticsMapper.reset()
			cancelPhoneVibrator()
		}
	}

	fun sendRumble(left: UByte, right: UByte) {
		rumbleEventsReceived++
		val scale = if (rumbleEnabled) intensityState.hapticMultiplier * userHapticsGain else 0f
		val scaledLeft = (left.toInt() * scale).roundToInt().coerceIn(0, 255).toUByte()
		val scaledRight = (right.toInt() * scale).roundToInt().coerceIn(0, 255).toUByte()
		val isEdge = activeProfile?.family == ControllerFamily.DUALSENSE_EDGE
		val combinedIntensity = intensityState.combinedIntensityByte

		postHapticsTask {
			val nowMs = SystemClock.elapsedRealtime()
			synchronized(pipelineLock) {
				if (scaledLeft.toInt() > 0 || scaledRight.toInt() > 0) {
					activeLegacyLeft = scaledLeft.toInt()
					activeLegacyRight = scaledRight.toInt()
					activeLegacyRumbleUntilMs = nowMs + LEGACY_RUMBLE_DURATION_MS
				} else {
					activeLegacyLeft = 0
					activeLegacyRight = 0
					activeLegacyRumbleUntilMs = 0L
				}

				if (isConnected) {
					phoneHapticsMapper.reset()
					if (phoneVibratorActive) cancelPhoneVibrator()
					val sent = synchronized(usbWriteLock) {
						if (!isConnected) {
							false
						} else {
							DualSenseHidProtocol.buildUsbOutputReportInto(
								report = usbReportScratch,
								rumbleLeft = scaledLeft.toInt(),
								rumbleRight = scaledRight.toInt(),
								enableRumble = true,
								isDualSenseEdge = isEdge,
								intensity = combinedIntensity
							)
							sendOutputReport(usbReportScratch)
						}
					}
					if (sent) return@postHapticsTask
				}

				if (hasGamepadVibrator()) {
					phoneHapticsMapper.reset()
					if (phoneVibratorActive) cancelPhoneVibrator()
					val trigEnv = synthesizeTriggerEnvelopeLocked(nowMs)
					if (scaledLeft.toInt() > 0 || scaledRight.toInt() > 0 || !trigEnv.isSilent) {
						dispatchBluetoothStepAndFlushLocked(
							heavy = trigEnv.leftAmplitude,
							detail = trigEnv.rightAmplitude,
							nowMs = nowMs,
							forceFlush = true
						)
					} else {
						btWaveformBatcher.reset()
						cancelBtBatchFlushLocked()
						cancelHapticsWatchdog()
						applyGamepadWaveform(BluetoothWaveformCommand.Cancel)
					}
					return@postHapticsTask
				}

				val trigEnv = synthesizeTriggerEnvelopeLocked(nowMs)
				val effLeft = maxOf(scaledLeft.toInt(), trigEnv.leftAmplitude)
				val effRight = maxOf(scaledRight.toInt(), trigEnv.rightAmplitude)
				if (PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled && (scale > 0f || currentTriggerScale() > 0f), externalGamepadConnected = false)) {
					applyFallbackVibration(
						DualMotorEnvelope(
							leftAmplitude = effLeft,
							rightAmplitude = effRight,
							durationMs = phoneHapticsMapper.keepAliveDurationMs
						)
					)
				} else if (phoneVibratorActive) {
					phoneHapticsMapper.reset()
					cancelPhoneVibrator()
				}
			}
		}
	}

	private fun createSafeOneShot(durationMs: Long, amplitude: Int, hasAmplitudeControl: Boolean): VibrationEffect {
		val amp = if (hasAmplitudeControl) amplitude.coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
		return VibrationEffect.createOneShot(durationMs, amp)
	}

	@RequiresApi(Build.VERSION_CODES.O)
	private fun buildSafeWaveformEffect(
		timings: LongArray,
		amplitudes: IntArray,
		hasAmplitudeControl: Boolean
	): VibrationEffect {
		val safeAmps = IntArray(amplitudes.size) { idx ->
			val raw = amplitudes[idx]
			if (raw <= 0) 0 else if (hasAmplitudeControl) raw.coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
		}
		return try {
			VibrationEffect.createWaveform(timings, safeAmps, -1)
		} catch (_: Exception) {
			val totalMs = timings.sum().coerceAtLeast(10L)
			val peak = amplitudes.maxOrNull()?.coerceIn(1, 255) ?: 1
			createSafeOneShot(totalMs, peak, hasAmplitudeControl)
		}
	}

	fun applyGamepadWaveform(command: BluetoothWaveformCommand): Boolean {
		if (command is BluetoothWaveformCommand.Cancel) {
			return applyGamepadVibration(DualMotorEnvelope(0, 0, 10L))
		}
		val wf = command as BluetoothWaveformCommand.Waveform
		val anyHeavy = wf.heavyAmplitudes.any { it > 0 }
		val anyDetail = wf.detailAmplitudes.any { it > 0 }
		if (!anyHeavy && !anyDetail) {
			return applyGamepadVibration(DualMotorEnvelope(0, 0, 10L))
		}
		var handled = false
		try {
			val pads = ensureGamepadCacheInitialized()
			val lastIdx = wf.timings.lastIndex.coerceAtLeast(0)
			val reportHeavy = wf.heavyAmplitudes.getOrElse(lastIdx) { 0 }
			val reportDetail = wf.detailAmplitudes.getOrElse(lastIdx) { 0 }
			for (pad in pads) {
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
					val vm = pad.vibratorManager as? VibratorManager ?: continue
					val ids = pad.vibratorIds
					if (ids.isEmpty()) continue
					handled = true
					lastGamepadName = pad.name
					lastVibratorCount = ids.size
					lastLeftAmplitude = reportHeavy
					lastRightAmplitude = reportDetail
					if (ids.size >= 2) {
						val builder = CombinedVibration.startParallel()
						val hasAmp0 = pad.hasAmplitudeControl.getOrElse(0) { true }
						val hasAmp1 = pad.hasAmplitudeControl.getOrElse(1) { true }
						if (anyHeavy) {
							builder.addVibrator(ids[0], buildSafeWaveformEffect(wf.timings, wf.heavyAmplitudes, hasAmp0))
						}
						if (anyDetail) {
							builder.addVibrator(ids[1], buildSafeWaveformEffect(wf.timings, wf.detailAmplitudes, hasAmp1))
						}
						vm.vibrate(builder.combine())
					} else {
						val merged = IntArray(wf.timings.size) { i ->
							maxOf(wf.heavyAmplitudes[i], wf.detailAmplitudes[i])
						}
						val hasAmp0 = pad.hasAmplitudeControl.getOrElse(0) { true }
						vm.vibrate(
							CombinedVibration.createParallel(
								buildSafeWaveformEffect(wf.timings, merged, hasAmp0)
							)
						)
					}
					gamepadVibrationsEmitted++
					waveformBatchesEmitted++
					if (!loggedFirstGamepadVibration) {
						loggedFirstGamepadVibration = true
						Log.i(
							"DualSenseUsbTransport",
							"Gamepad waveform vibration active: name=${pad.name}, vibrators=${ids.size}, ampCtrl=${pad.hasAmplitudeControl.contentToString()}, steps=${wf.timings.size}, tailSilence=${wf.endsWithSilence}"
						)
					}
				} else {
					val vibrator = pad.legacyVibrator ?: continue
					if (!pad.legacyHasVibrator) continue
					handled = true
					lastGamepadName = pad.name
					lastVibratorCount = 1
					lastLeftAmplitude = reportHeavy
					lastRightAmplitude = reportDetail
					if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
						val merged = IntArray(wf.timings.size) { i ->
							maxOf(wf.heavyAmplitudes[i], wf.detailAmplitudes[i])
						}
						vibrator.vibrate(buildSafeWaveformEffect(wf.timings, merged, pad.legacyHasAmplitudeControl))
					} else {
						@Suppress("DEPRECATION")
						vibrator.vibrate(wf.timings.sum().coerceAtLeast(10L))
					}
					gamepadVibrationsEmitted++
					waveformBatchesEmitted++
				}
			}
		} catch (e: Exception) {
			lastError = e.message ?: e.javaClass.simpleName
			Log.w("DualSenseUsbTransport", "Gamepad waveform vibration failed: ${e.message}")
		}
		return handled
	}

	/**
	 * Drives vibration on cached Bluetooth/external gamepads via InputDevice.vibratorManager (API 31+)
	 * or InputDevice.vibrator (API < 31) with zero per-frame Binder device enumeration.
	 * Returns true if at least one gamepad vibrator was handled.
	 */
	fun applyGamepadVibration(envelope: DualMotorEnvelope): Boolean {
		var handled = false
		try {
			val pads = ensureGamepadCacheInitialized()
			for (pad in pads) {
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
					val vm = pad.vibratorManager as? VibratorManager ?: continue
					val ids = pad.vibratorIds
					if (ids.isEmpty()) continue
					handled = true
					lastGamepadName = pad.name
					lastVibratorCount = ids.size
					lastLeftAmplitude = envelope.leftAmplitude
					lastRightAmplitude = envelope.rightAmplitude
					if (envelope.isSilent) {
						vm.cancel()
					} else if (ids.size >= 2) {
						val builder = CombinedVibration.startParallel()
						val hasAmp0 = pad.hasAmplitudeControl.getOrElse(0) { true }
						val hasAmp1 = pad.hasAmplitudeControl.getOrElse(1) { true }
						if (envelope.leftAmplitude > 0) {
							builder.addVibrator(
								ids[0],
								createSafeOneShot(envelope.durationMs, envelope.leftAmplitude, hasAmp0)
							)
						}
						if (envelope.rightAmplitude > 0) {
							builder.addVibrator(
								ids[1],
								createSafeOneShot(envelope.durationMs, envelope.rightAmplitude, hasAmp1)
							)
						}
						vm.vibrate(builder.combine())
					} else {
						val mergedAmp = maxOf(envelope.leftAmplitude, envelope.rightAmplitude).coerceIn(1, 255)
						val hasAmp0 = pad.hasAmplitudeControl.getOrElse(0) { true }
						vm.vibrate(
							CombinedVibration.createParallel(
								createSafeOneShot(envelope.durationMs, mergedAmp, hasAmp0)
							)
						)
					}
					gamepadVibrationsEmitted++
					if (!loggedFirstGamepadVibration && !envelope.isSilent) {
						loggedFirstGamepadVibration = true
						Log.i(
							"DualSenseUsbTransport",
							"Gamepad vibration active: name=${pad.name}, vibrators=${ids.size}, ampCtrl=${pad.hasAmplitudeControl.contentToString()}, amp=(${envelope.leftAmplitude},${envelope.rightAmplitude}), dur=${envelope.durationMs}ms"
						)
					}
				} else {
					val vibrator = pad.legacyVibrator ?: continue
					if (!pad.legacyHasVibrator) continue
					handled = true
					lastGamepadName = pad.name
					lastVibratorCount = 1
					lastLeftAmplitude = envelope.leftAmplitude
					lastRightAmplitude = envelope.rightAmplitude
					if (envelope.isSilent) {
						vibrator.cancel()
					} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
						val amp = maxOf(envelope.leftAmplitude, envelope.rightAmplitude).coerceIn(1, 255)
						vibrator.vibrate(createSafeOneShot(envelope.durationMs, amp, pad.legacyHasAmplitudeControl))
					} else {
						@Suppress("DEPRECATION")
						vibrator.vibrate(envelope.durationMs)
					}
					gamepadVibrationsEmitted++
					if (!loggedFirstGamepadVibration && !envelope.isSilent) {
						loggedFirstGamepadVibration = true
						Log.i(
							"DualSenseUsbTransport",
							"Gamepad legacy vibration active: name=${pad.name}, amp=(${envelope.leftAmplitude},${envelope.rightAmplitude})"
						)
					}
				}
			}
		} catch (e: Exception) {
			lastError = e.message ?: e.javaClass.simpleName
			Log.w("DualSenseUsbTransport", "Gamepad vibration failed: ${e.message}")
		}
		return handled
	}

	fun sendHapticsPcm(stereoPcmBytes: ByteArray) {
		if (stereoPcmBytes.size < 4 || closed) return
		hapticsFramesReceived++
		if (!loggedFirstHapticsFrame) {
			loggedFirstHapticsFrame = true
			Log.i(
				"DualSenseUsbTransport",
				"First HD haptics PCM frame received: bytes=${stereoPcmBytes.size}, mode=${hapticsTransportMode()}, usb=$isConnected, closed=$closed"
			)
		}
		val scale = if (rumbleEnabled) intensityState.hapticMultiplier * userHapticsGain else 0f
		pendingHapticsIntensityScale = scale
		if (hapticsRingQueue.push(stereoPcmBytes, scale) && !drainQueued) {
			drainQueued = true
			postHapticsRunnable(drainHapticsRunnable)
		}
	}

	/**
	 * Sets controller RGB lightbar color over USB HID (0x02) or Android 12+ Bluetooth LightsManager.
	 */
	fun sendLedColor(r: Int, g: Int, b: Int) {
		val rgb = Triple(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
		lastLedRgb = rgb
		if (isConnected) {
			postHapticsTask {
				if (isConnected) {
					sendOutputReport(DualSenseHidProtocol.buildUsbOutputReport(ledRgb = rgb))
				}
			}
			return
		}
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			postHapticsTask {
				applyBluetoothLights(rgb = rgb, playerIndex = lastPlayerIndex)
			}
		}
	}

	/**
	 * Sets controller player indicator LEDs over USB HID (0x02) or Android 12+ Bluetooth LightsManager.
	 */
	fun sendPlayerIndex(index: Int) {
		lastPlayerIndex = index
		if (isConnected) {
			postHapticsTask {
				if (isConnected) {
					sendOutputReport(DualSenseHidProtocol.buildUsbOutputReport(playerLights = index))
				}
			}
			return
		}
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			postHapticsTask {
				applyBluetoothLights(rgb = lastLedRgb, playerIndex = index)
			}
		}
	}

	private fun applyBluetoothLights(rgb: Triple<Int, Int, Int>?, playerIndex: Int?) {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
		val pads = ensureGamepadCacheInitialized()
		for (pad in pads) {
			if (!pad.hasRgbLight && !pad.hasPlayerIdLight) continue
			val lm = pad.lightsManager as? LightsManager ?: continue
			synchronized(lightsLock) {
				try {
					val existing = activeLightsSessions[pad.deviceId] as? LightsManager.LightsSession
					val updated = GamepadLightsApi31.applyLights(
						lm = lm,
						existingSession = existing,
						rgb = if (pad.hasRgbLight) rgb else null,
						playerIndex = if (pad.hasPlayerIdLight) playerIndex else null
					)
					if (updated != null) {
						activeLightsSessions[pad.deviceId] = updated
					}
				} catch (e: Exception) {
					lastError = e.message ?: e.javaClass.simpleName
					Log.w("DualSenseUsbTransport", "Bluetooth LightsManager update failed for ${pad.name}: ${e.message}")
				}
			}
		}
	}

	private fun closeAllLightsSessions() {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
		synchronized(lightsLock) {
			for (session in activeLightsSessions.values) {
				GamepadLightsApi31.closeSession(session)
			}
			activeLightsSessions.clear()
		}
	}

	fun cancelAllGamepadVibrations() {
		hapticsRingQueue.clear()
		cancelBtBatchFlushLocked()
		cancelHapticsWatchdog()
		synchronized(pipelineLock) {
			activeLegacyLeft = 0
			activeLegacyRight = 0
			activeLegacyRumbleUntilMs = 0L
			bandAnalyzer.reset()
			btWaveformBatcher.reset()
			usbHapticsAggregator.reset()
			triggerSynthesizer.reset()
		}
		applyGamepadVibration(DualMotorEnvelope(0, 0, 10L))
		phoneHapticsMapper.reset()
		cancelPhoneVibrator()
	}

	private fun cancelPhoneVibrator() {
		phoneVibratorActive = false
		try {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
				val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
				vm?.cancel()
			} else {
				@Suppress("DEPRECATION")
				val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
				vibrator?.cancel()
			}
		} catch (_: Exception) {
		}
	}

	private fun sendTriggerEffectsInternal(
		leftType: Byte,
		leftData: ByteArray,
		rightType: Byte,
		rightData: ByteArray,
		intensity: Int
	): Boolean {
		val report = DualSenseHidProtocol.buildUsbOutputReport(
			intensity = intensity,
			leftTriggerType = leftType,
			leftTriggerData = leftData,
			rightTriggerType = rightType,
			rightTriggerData = rightData
		)
		val ok = sendOutputReport(report)
		if (ok) {
			triggerEffectsSent++
		}
		return ok
	}

	fun sendTriggerEffects(
		leftType: Byte,
		leftData: ByteArray,
		rightType: Byte,
		rightData: ByteArray,
		intensity: Int = 0x00
	): Boolean {
		triggerEffectsReceived++
		val leftCopy = ByteArray(10).also { dst ->
			leftData.copyInto(dst, destinationOffset = 0, startIndex = 0, endIndex = min(10, leftData.size))
		}
		val rightCopy = ByteArray(10).also { dst ->
			rightData.copyInto(dst, destinationOffset = 0, startIndex = 0, endIndex = min(10, rightData.size))
		}
		val prevLeft = lastLeftTriggerType
		val prevRight = lastRightTriggerType
		val nextLeft = leftType.toInt() and 0xFF
		val nextRight = rightType.toInt() and 0xFF
		lastLeftTriggerType = nextLeft
		lastRightTriggerType = nextRight
		cachedTriggerEffects = CachedTriggerEffects(leftType, leftCopy, rightType, rightCopy)

		if (!loggedFirstTriggerEffect || prevLeft != nextLeft || prevRight != nextRight) {
			loggedFirstTriggerEffect = true
			Log.i(
				"DualSenseUsbTransport",
				"TriggerEffects L=0x${nextLeft.toString(16)} R=0x${nextRight.toString(16)} intensity=0x${(intensity and 0xFF).toString(16)} transport=${triggerTransportMode()} suppressed=${intensityState.isTriggerSuppressed}"
			)
		}

		if (intensityState.isTriggerSuppressed) {
			synchronized(pipelineLock) {
				triggerSynthesizer.reset()
			}
			return false
		}
		if (!isConnected) {
			triggerEffectsDroppedNoUsb++
			if (bluetoothTriggerHapticsEnabled) {
				synchronized(pipelineLock) {
					triggerSynthesizer.updateEffects(leftType, leftCopy, rightType, rightCopy)
				}
				if (triggerSynthesizer.isVibrationLoopActive(latestL2Pos, latestR2Pos)) {
					scheduleTriggerSynthLoop()
				}
				return true
			}
			return false
		}
		return sendTriggerEffectsInternal(
			leftType = leftType,
			leftData = leftCopy,
			rightType = rightType,
			rightData = rightCopy,
			intensity = intensity
		)
	}

	private fun stopUsbRumbleIfConnected() {
		if (!isConnected) return
		val isEdge = activeProfile?.family == ControllerFamily.DUALSENSE_EDGE
		val intensity = intensityState.combinedIntensityByte
		synchronized(usbWriteLock) {
			if (!isConnected) return
			DualSenseHidProtocol.buildUsbOutputReportInto(
				report = usbReportScratch,
				rumbleLeft = 0,
				rumbleRight = 0,
				enableRumble = true,
				isDualSenseEdge = isEdge,
				firmwareVersion = 0,
				intensity = intensity
			)
			sendOutputReport(usbReportScratch)
			if (!isEdge) {
				DualSenseHidProtocol.buildUsbOutputReportInto(
					report = usbReportScratch,
					rumbleLeft = 0,
					rumbleRight = 0,
					enableRumble = true,
					isDualSenseEdge = false,
					firmwareVersion = 0x0200,
					intensity = intensity
				)
				sendOutputReport(usbReportScratch)
			}
		}
	}

	fun stopRumbleAndClearTriggers(): Boolean {
		if (!isConnected) return false
		val isEdge = activeProfile?.family == ControllerFamily.DUALSENSE_EDGE
		val intensity = intensityState.combinedIntensityByte
		return synchronized(usbWriteLock) {
			if (!isConnected) return@synchronized false
			DualSenseHidProtocol.buildUsbOutputReportInto(
				report = usbReportScratch,
				rumbleLeft = 0,
				rumbleRight = 0,
				enableRumble = true,
				isDualSenseEdge = isEdge,
				firmwareVersion = 0,
				intensity = intensity
			)
			val okModern = sendOutputReport(usbReportScratch)
			val okLegacy = if (!isEdge) {
				DualSenseHidProtocol.buildUsbOutputReportInto(
					report = usbReportScratch,
					rumbleLeft = 0,
					rumbleRight = 0,
					enableRumble = true,
					isDualSenseEdge = false,
					firmwareVersion = 0x0200,
					intensity = intensity
				)
				sendOutputReport(usbReportScratch)
			} else {
				true
			}
			val okClear = clearAdaptiveTriggers()
			okModern && okLegacy && okClear
		}
	}

	fun clearAdaptiveTriggers(): Boolean {
		if (!isConnected) return false
		return sendOutputReport(DualSenseHidProtocol.buildClearTriggerEffectsReport(intensityState.combinedIntensityByte))
	}

	fun applyFallbackVibration(envelope: DualMotorEnvelope) {
		val amp = phoneHapticsMapper.computePerceptualAmplitude(envelope.leftAmplitude, envelope.rightAmplitude)
		val nowMs = SystemClock.elapsedRealtime()
		if (!phoneHapticsMapper.shouldEmit(amp, nowMs)) return
		val durationMs = phoneHapticsMapper.keepAliveDurationMs
		try {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
				val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager ?: return
				if (amp == 0) {
					phoneVibratorActive = false
					vm.cancel()
					return
				}
				val ids = vm.vibratorIds
				if (ids.isEmpty()) {
					phoneVibratorActive = false
					return
				}
				phoneVibratorActive = true
				if (ids.size >= 2) {
					val builder = CombinedVibration.startParallel()
					val leftAmp = phoneHapticsMapper.computePerceptualAmplitude(envelope.leftAmplitude, 0)
					val rightAmp = phoneHapticsMapper.computePerceptualAmplitude(0, envelope.rightAmplitude)
					if (leftAmp > 0) {
						builder.addVibrator(ids[0], VibrationEffect.createOneShot(durationMs, leftAmp))
					}
					if (rightAmp > 0) {
						builder.addVibrator(ids[1], VibrationEffect.createOneShot(durationMs, rightAmp))
					}
					vm.vibrate(builder.combine())
				} else {
					vm.vibrate(
						CombinedVibration.createParallel(
							VibrationEffect.createOneShot(durationMs, amp)
						)
					)
				}
			} else {
				@Suppress("DEPRECATION")
				val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
				if (amp == 0) {
					phoneVibratorActive = false
					vibrator.cancel()
				} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
					phoneVibratorActive = true
					vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amp))
				}
			}
		} catch (e: Exception) {
			Log.w("DualSenseUsbTransport", "Fallback vibration failed: ${e.message}")
		}
	}

	fun close() {
		hapticsRingQueue.clear()
		latestL2Pos = 0U
		latestR2Pos = 0U
		triggerSynthLoopScheduled = false
		btBatchFlushScheduled = false
		drainQueued = false
		synchronized(pipelineLock) {
			activeLegacyLeft = 0
			activeLegacyRight = 0
			activeLegacyRumbleUntilMs = 0L
			bandAnalyzer.reset()
			btWaveformBatcher.reset()
			usbHapticsAggregator.reset()
			triggerSynthesizer.reset()
		}
		val oldThread: HandlerThread?
		synchronized(hapticsLock) {
			closed = true
			hapticsHandler?.removeCallbacksAndMessages(null)
			hapticsHandler = null
			oldThread = hapticsThread
			hapticsThread = null
			oldThread?.quitSafely()
		}
		if (oldThread != null && Thread.currentThread() !== oldThread) {
			runCatching { oldThread.join(250L) }
		}
		permissionReceiver?.let { r ->
			runCatching { context.applicationContext.unregisterReceiver(r) }
		}
		permissionReceiver = null
		usbHotplugReceiver?.let { r ->
			runCatching { context.applicationContext.unregisterReceiver(r) }
		}
		usbHotplugReceiver = null
		permissionRequestedFor = null
		cachedTriggerEffects = null
		lastLedRgb = null
		lastPlayerIndex = null
		try {
			stopRumbleAndClearTriggers()
		} catch (_: Exception) {
		}
		try {
			cancelAllGamepadVibrations()
		} catch (_: Exception) {
		}
		try {
			closeAllLightsSessions()
		} catch (_: Exception) {
		}
		closeUsbConnectionLocked()
	}
}
