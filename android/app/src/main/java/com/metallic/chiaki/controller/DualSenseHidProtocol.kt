// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.CombinedVibration
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.InputDevice
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * DualSense USB HID (0x02) & Bluetooth Haptic Waveform (0x32) protocol builder,
 * ported from gui/src/controllermanager.cpp (DS5EffectsState_t) and gui/include/dualsensebtpacket.h.
 */
object DualSenseHidProtocol {
	const val USB_REPORT_ID_OUTPUT: Byte = 0x02
	const val USB_REPORT_SIZE = 48 // 1 byte report ID + 47 bytes DS5EffectsState_t
	const val TRIGGER_EFFECT_CLEAR: Byte = 0x05

	const val BT_WAVEFORM_REPORT_ID: Byte = 0x32
	const val BT_WAVEFORM_FRAMES = 64
	const val BT_WAVEFORM_SAMPLES = BT_WAVEFORM_FRAMES * 2 // 128 stereo int16 samples
	const val BT_WAVEFORM_REPORT_SIZE = 142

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
	): ByteArray {
		val report = ByteArray(USB_REPORT_SIZE)
		report[0] = USB_REPORT_ID_OUTPUT

		var enableBits1 = 0
		var enableBits2 = 0
		var enableBits3 = 0

		val left = rumbleLeft.coerceIn(0, 255)
		val right = rumbleRight.coerceIn(0, 255)

		if (enableRumble) {
			if ((left != 0 || right != 0) && !isDualSenseEdge && firmwareVersion != 0 && firmwareVersion < 0x0224) {
				enableBits1 = enableBits1 or 0x01
				report[4] = (left ushr 1).toByte()
				report[3] = (right ushr 1).toByte()
			} else if (left != 0 || right != 0) {
				enableBits3 = enableBits3 or 0x04
				report[4] = left.toByte()
				report[3] = right.toByte()
			}
			enableBits2 = enableBits2 or 0x40
			report[37] = (intensity and 0xFF).toByte()
			if (left != 0 || right != 0) {
				enableBits1 = enableBits1 or 0x02
			}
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
		return report
	}

	/**
	 * Builds the 0x02 USB report with trigger effect type 0x05 on both L2 and R2
	 * to clear adaptive trigger resistance on stream stop.
	 */
	fun buildClearTriggerEffectsReport(intensity: Int = 0x00): ByteArray {
		val zeros = ByteArray(10)
		return buildUsbOutputReport(
			intensity = intensity,
			leftTriggerType = TRIGGER_EFFECT_CLEAR,
			leftTriggerData = zeros,
			rightTriggerType = TRIGGER_EFFECT_CLEAR,
			rightTriggerData = zeros
		)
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

		var crc = 0xFFFFFFFFL
		fun feed(value: Int) {
			crc = crc xor (value.toLong() and 0xFFL)
			repeat(8) {
				crc = if ((crc and 1L) != 0L) {
					(crc ushr 1) xor 0xEDB88320L
				} else {
					crc ushr 1
				}
			}
		}

		feed(0xA2)
		for (i in 0 until BT_WAVEFORM_REPORT_SIZE - 4) {
			feed(report[i].toInt() and 0xFF)
		}
		crc = crc xor 0xFFFFFFFFL
		for (i in 0 until 4) {
			report[138 + i] = ((crc ushr (8 * i)) and 0xFFL).toByte()
		}
		return report
	}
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
		fun fromRumble(left: UByte, right: UByte, durationMs: Long = 100L): DualMotorEnvelope =
			DualMotorEnvelope(
				leftAmplitude = left.toInt().coerceIn(0, 255),
				rightAmplitude = right.toInt().coerceIn(0, 255),
				durationMs = durationMs.coerceAtLeast(10L)
			)

		/**
		 * Computes RMS envelope per channel from interleaved stereo 16-bit PCM haptic samples.
		 */
		fun fromHapticPcm(stereoSamples: ShortArray, durationMs: Long = 40L): DualMotorEnvelope {
			if (stereoSamples.size < 2) return DualMotorEnvelope(0, 0, durationMs)
			var sumSqL = 0.0
			var sumSqR = 0.0
			val frames = stereoSamples.size / 2
			for (i in 0 until frames) {
				val l = stereoSamples[i * 2].toDouble() / 32768.0
				val r = stereoSamples[i * 2 + 1].toDouble() / 32768.0
				sumSqL += l * l
				sumSqR += r * r
			}
			val rmsL = sqrt(sumSqL / frames)
			val rmsR = sqrt(sumSqR / frames)
			val ampL = (rmsL * 255.0 * 1.414).roundToInt().coerceIn(0, 255)
			val ampR = (rmsR * 255.0 * 1.414).roundToInt().coerceIn(0, 255)
			return DualMotorEnvelope(ampL, ampR, durationMs.coerceAtLeast(10L))
		}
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
 * DualSense UsbManager HID passthrough with automatic Android 12+ dual-motor vibration fallback.
 */
class DualSenseUsbTransport(private val context: Context) {
	private val usbManager: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager
	private val phoneHapticsMapper = PhoneHapticsMapper()
	var rumbleEnabled: Boolean = true
	private var connection: UsbDeviceConnection? = null
	private var hidInterface: UsbInterface? = null
	private var outEndpoint: UsbEndpoint? = null
	private var activeProfile: ControllerProfile? = null

	val isConnected: Boolean get() = connection != null && hidInterface != null

	fun openIfAvailable(): Boolean {
		if (isConnected) return true
		val manager = usbManager ?: return false
		val device = manager.deviceList.values.firstOrNull {
			ControllerMappingTable.isDualSense(it.vendorId, it.productId) && manager.hasPermission(it)
		} ?: return false
		return openDevice(device)
	}

	fun openDevice(device: UsbDevice): Boolean {
		val manager = usbManager ?: return false
		if (!ControllerMappingTable.isDualSense(device.vendorId, device.productId)) return false
		val iface = (0 until device.interfaceCount)
			.map { device.getInterface(it) }
			.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID }
			?: return false
		val conn = manager.openDevice(device) ?: return false
		if (!conn.claimInterface(iface, true)) {
			conn.close()
			return false
		}
		var outEp: UsbEndpoint? = null
		for (i in 0 until iface.endpointCount) {
			val ep = iface.getEndpoint(i)
			if (ep.direction == UsbConstants.USB_DIR_OUT &&
				(ep.type == UsbConstants.USB_ENDPOINT_XFER_INT || ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK)
			) {
				outEp = ep
				break
			}
		}
		connection = conn
		hidInterface = iface
		outEndpoint = outEp
		activeProfile = ControllerMappingTable.resolve(device.vendorId, device.productId, device.productName ?: "DualSense")
		return true
	}

	fun sendOutputReport(report: ByteArray): Boolean {
		val conn = connection ?: return false
		val ep = outEndpoint
		return if (ep != null) {
			conn.bulkTransfer(ep, report, report.size, 50) >= 0
		} else {
			// HID SET_REPORT (Output, report ID = report[0])
			val reportId = report[0].toInt() and 0xFF
			val value = (0x02 shl 8) or reportId
			val index = hidInterface?.id ?: 0
			conn.controlTransfer(0x21, 0x09, value, index, report, report.size, 50) >= 0
		}
	}

	fun hasExternalGamepadConnected(): Boolean {
		if (isConnected) return true
		return try {
			InputDevice.getDeviceIds().any { deviceId ->
				val device = InputDevice.getDevice(deviceId) ?: return@any false
				if (device.isVirtual) return@any false
				(device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
					(device.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
			}
		} catch (_: Exception) {
			false
		}
	}

	fun onExternalGamepadStateChanged(connected: Boolean) {
		if (connected) {
			phoneHapticsMapper.reset()
			cancelPhoneVibrator()
		}
	}

	fun sendRumble(left: UByte, right: UByte) {
		val isEdge = activeProfile?.family == ControllerFamily.DUALSENSE_EDGE
		if (hasExternalGamepadConnected()) {
			phoneHapticsMapper.reset()
			cancelPhoneVibrator()
			if (isConnected) {
				val report = DualSenseHidProtocol.buildUsbOutputReport(
					rumbleLeft = left.toInt(),
					rumbleRight = right.toInt(),
					enableRumble = true,
					isDualSenseEdge = isEdge
				)
				if (sendOutputReport(report)) return
			}
			applyGamepadVibration(DualMotorEnvelope.fromRumble(left, right, durationMs = 5000L))
			return
		}
		if (PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled, externalGamepadConnected = false)) {
			applyFallbackVibration(DualMotorEnvelope.fromRumble(left, right, durationMs = phoneHapticsMapper.keepAliveDurationMs))
		}
	}

	/**
	 * Drives vibration on connected Bluetooth/external gamepads via InputDevice.vibratorManager (API 31+)
	 * or InputDevice.vibrator (API < 31). Returns true if at least one gamepad vibrator was handled.
	 */
	fun applyGamepadVibration(envelope: DualMotorEnvelope): Boolean {
		var handled = false
		try {
			for (deviceId in InputDevice.getDeviceIds()) {
				val device = InputDevice.getDevice(deviceId) ?: continue
				val isGamepad = (device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
					(device.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
				if (!isGamepad) continue

				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
					val vm = device.vibratorManager
					val ids = vm.vibratorIds
					if (ids.isEmpty()) continue
					handled = true
					if (envelope.isSilent) {
						vm.cancel()
					} else if (ids.size >= 2) {
						val builder = CombinedVibration.startParallel()
						if (envelope.leftAmplitude > 0) {
							builder.addVibrator(
								ids[0],
								VibrationEffect.createOneShot(envelope.durationMs, envelope.leftAmplitude)
							)
						}
						if (envelope.rightAmplitude > 0) {
							builder.addVibrator(
								ids[1],
								VibrationEffect.createOneShot(envelope.durationMs, envelope.rightAmplitude)
							)
						}
						vm.vibrate(builder.combine())
					} else {
						val mergedAmp = maxOf(envelope.leftAmplitude, envelope.rightAmplitude).coerceIn(1, 255)
						vm.vibrate(
							CombinedVibration.createParallel(
								VibrationEffect.createOneShot(envelope.durationMs, mergedAmp)
							)
						)
					}
				} else {
					@Suppress("DEPRECATION")
					val vibrator = device.vibrator
					if (!vibrator.hasVibrator()) continue
					handled = true
					if (envelope.isSilent) {
						vibrator.cancel()
					} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
						val amp = maxOf(envelope.leftAmplitude, envelope.rightAmplitude).coerceIn(1, 255)
						vibrator.vibrate(VibrationEffect.createOneShot(envelope.durationMs, amp))
					} else {
						@Suppress("DEPRECATION")
						vibrator.vibrate(envelope.durationMs)
					}
				}
			}
		} catch (e: Exception) {
			Log.w("DualSenseUsbTransport", "Gamepad vibration failed: ${e.message}")
		}
		return handled
	}

	fun sendHapticsPcm(stereoPcmBytes: ByteArray) {
		if (isConnected || stereoPcmBytes.size < 4) return
		val sampleCount = stereoPcmBytes.size / 2
		val samples = ShortArray(sampleCount)
		for (i in 0 until sampleCount) {
			val lo = stereoPcmBytes[i * 2].toInt() and 0xFF
			val hi = stereoPcmBytes[i * 2 + 1].toInt()
			samples[i] = ((hi shl 8) or lo).toShort()
		}
		val envelope = DualMotorEnvelope.fromHapticPcm(samples, durationMs = phoneHapticsMapper.keepAliveDurationMs)
		if (hasExternalGamepadConnected()) {
			phoneHapticsMapper.reset()
			cancelPhoneVibrator()
			applyGamepadVibration(envelope)
			return
		}
		if (PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled, externalGamepadConnected = false)) {
			applyFallbackVibration(envelope)
		}
	}

	fun cancelAllGamepadVibrations() {
		applyGamepadVibration(DualMotorEnvelope(0, 0, 10L))
		phoneHapticsMapper.reset()
		cancelPhoneVibrator()
	}

	private fun cancelPhoneVibrator() {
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

	fun sendTriggerEffects(
		leftType: Byte,
		leftData: ByteArray,
		rightType: Byte,
		rightData: ByteArray,
		intensity: Int = 0x00
	): Boolean {
		if (!isConnected) return false
		val report = DualSenseHidProtocol.buildUsbOutputReport(
			intensity = intensity,
			leftTriggerType = leftType,
			leftTriggerData = leftData,
			rightTriggerType = rightType,
			rightTriggerData = rightData
		)
		return sendOutputReport(report)
	}

	fun clearAdaptiveTriggers(): Boolean {
		if (!isConnected) return false
		return sendOutputReport(DualSenseHidProtocol.buildClearTriggerEffectsReport())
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
					vm.cancel()
					return
				}
				val ids = vm.vibratorIds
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
					vibrator.cancel()
				} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
					vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amp))
				}
			}
		} catch (e: Exception) {
			Log.w("DualSenseUsbTransport", "Fallback vibration failed: ${e.message}")
		}
	}

	fun close() {
		try {
			clearAdaptiveTriggers()
		} catch (_: Exception) {
		}
		try {
			cancelAllGamepadVibrations()
		} catch (_: Exception) {
		}
		try {
			hidInterface?.let { connection?.releaseInterface(it) }
			connection?.close()
		} catch (_: Exception) {
		} finally {
			connection = null
			hidInterface = null
			outEndpoint = null
			activeProfile = null
		}
	}
}
