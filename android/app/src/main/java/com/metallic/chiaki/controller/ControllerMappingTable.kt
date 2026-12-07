// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.view.InputDevice
import android.view.MotionEvent

enum class ControllerFamily {
	DUALSENSE,
	DUALSENSE_EDGE,
	DUALSHOCK_4,
	DUALSHOCK_3,
	HANDHELD,
	XBOX,
	NINTENDO,
	THIRD_PARTY,
	GENERIC
}

enum class ControllerTransport {
	NONE,
	USB_HID,
	BLUETOOTH_OR_SYSTEM
}

data class ControllerProfile(
	val vendorId: Int,
	val productId: Int,
	val name: String,
	val family: ControllerFamily,
	val supportsAdaptiveTriggers: Boolean = false,
	val supportsDualSenseHid: Boolean = false,
	val supportsTouchpad: Boolean = false,
	val supportsMotion: Boolean = false,
	val supportsDualMotorRumble: Boolean = true,
	val swapFaceButtonsByDefault: Boolean = false
)

data class ControllerConnectionSnapshot(
	val connected: Boolean,
	val controllerName: String?,
	val family: ControllerFamily?,
	val transport: ControllerTransport,
	val hapticsMode: String,
	val triggerMode: String,
	val hasTouchpad: Boolean,
	val hasGamepadImu: Boolean,
	val connectedCount: Int
) {
	fun toDiagnosticsMap(): Map<String, Any?> = linkedMapOf(
		"connected" to connected,
		"controllerName" to controllerName,
		"family" to family?.name,
		"transport" to transport.name,
		"hapticsMode" to hapticsMode,
		"triggerMode" to triggerMode,
		"hasTouchpad" to hasTouchpad,
		"hasGamepadImu" to hasGamepadImu,
		"connectedCount" to connectedCount
	)

	fun formatShortStatus(): String? {
		if (!connected) return null
		val baseName = controllerName?.takeIf { it.isNotBlank() } ?: "Gamepad"
		val transportLabel = when (transport) {
			ControllerTransport.USB_HID -> "USB HID"
			ControllerTransport.BLUETOOTH_OR_SYSTEM -> "BT"
			ControllerTransport.NONE -> ""
		}
		val extraCount = if (connectedCount > 1) " (+${connectedCount - 1})" else ""
		return if (transportLabel.isNotEmpty()) {
			"$baseName · $transportLabel$extraCount"
		} else {
			"$baseName$extraCount"
		}
	}

	companion object {
		fun disconnected(hapticsMode: String = "phone_lra"): ControllerConnectionSnapshot =
			ControllerConnectionSnapshot(
				connected = false,
				controllerName = null,
				family = null,
				transport = ControllerTransport.NONE,
				hapticsMode = hapticsMode,
				triggerMode = "none",
				hasTouchpad = false,
				hasGamepadImu = false,
				connectedCount = 0
			)
	}
}

object ControllerMappingTable {
	const val VENDOR_SONY = 0x054c
	const val PID_DUALSENSE = 0x0ce6
	const val PID_DUALSENSE_EDGE = 0x0df2
	const val PID_DUALSHOCK4_V1 = 0x05c4
	const val PID_DUALSHOCK4_V2 = 0x09cc
	const val PID_DUALSHOCK4_DONGLE = 0x0ba0
	const val PID_DUALSHOCK3 = 0x0268

	private val profiles: Map<Long, ControllerProfile> = listOf(
		// Sony DualSense & DualSense Edge
		ControllerProfile(
			vendorId = VENDOR_SONY,
			productId = PID_DUALSENSE,
			name = "Sony DualSense",
			family = ControllerFamily.DUALSENSE,
			supportsAdaptiveTriggers = true,
			supportsDualSenseHid = true,
			supportsTouchpad = true,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = VENDOR_SONY,
			productId = PID_DUALSENSE_EDGE,
			name = "Sony DualSense Edge",
			family = ControllerFamily.DUALSENSE_EDGE,
			supportsAdaptiveTriggers = true,
			supportsDualSenseHid = true,
			supportsTouchpad = true,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		// Sony DualShock 4 & DualShock 3
		ControllerProfile(
			vendorId = VENDOR_SONY,
			productId = PID_DUALSHOCK4_V1,
			name = "Sony DualShock 4 (v1)",
			family = ControllerFamily.DUALSHOCK_4,
			supportsTouchpad = true,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = VENDOR_SONY,
			productId = PID_DUALSHOCK4_V2,
			name = "Sony DualShock 4 (v2)",
			family = ControllerFamily.DUALSHOCK_4,
			supportsTouchpad = true,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = VENDOR_SONY,
			productId = PID_DUALSHOCK4_DONGLE,
			name = "Sony DualShock 4 Wireless Adapter",
			family = ControllerFamily.DUALSHOCK_4,
			supportsTouchpad = true,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = VENDOR_SONY,
			productId = PID_DUALSHOCK3,
			name = "Sony DualShock 3",
			family = ControllerFamily.DUALSHOCK_3,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		// Handhelds (from gui/src/controllermanager.cpp)
		ControllerProfile(
			vendorId = 0x28de,
			productId = 0x1205,
			name = "Valve Steam Deck",
			family = ControllerFamily.HANDHELD,
			supportsTouchpad = true,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = 0x0b05,
			productId = 0x1abe,
			name = "ASUS ROG Ally",
			family = ControllerFamily.HANDHELD,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = 0x17ef,
			productId = 0x6182,
			name = "Lenovo Legion Go",
			family = ControllerFamily.HANDHELD,
			supportsTouchpad = true,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = 0x0db0,
			productId = 0x1901,
			name = "MSI Claw",
			family = ControllerFamily.HANDHELD,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = 0x28de,
			productId = 0x11ff,
			name = "Steam Virtual Controller",
			family = ControllerFamily.HANDHELD,
			supportsDualMotorRumble = true
		),
		// Microsoft Xbox
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x028e,
			name = "Microsoft Xbox 360 Controller",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x02d1,
			name = "Microsoft Xbox One Controller (USB)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x02dd,
			name = "Microsoft Xbox One Controller (2015)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x02e0,
			name = "Microsoft Xbox One S Controller (BT Legacy)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x02ea,
			name = "Microsoft Xbox One S Controller (USB)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x02fd,
			name = "Microsoft Xbox One S Controller (BT)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x0b00,
			name = "Microsoft Xbox Elite Series 2 (USB)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x0b05,
			name = "Microsoft Xbox Elite Series 2 (BT)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x0b12,
			name = "Microsoft Xbox Series X|S Controller (USB)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x0b13,
			name = "Microsoft Xbox Series X|S Controller (BT)",
			family = ControllerFamily.XBOX
		),
		ControllerProfile(
			vendorId = 0x045e,
			productId = 0x0b22,
			name = "Microsoft Xbox Elite Series 2 (BLE)",
			family = ControllerFamily.XBOX
		),
		// Nintendo
		ControllerProfile(
			vendorId = 0x057e,
			productId = 0x2006,
			name = "Nintendo Switch Joy-Con (L)",
			family = ControllerFamily.NINTENDO,
			supportsMotion = true,
			swapFaceButtonsByDefault = true
		),
		ControllerProfile(
			vendorId = 0x057e,
			productId = 0x2007,
			name = "Nintendo Switch Joy-Con (R)",
			family = ControllerFamily.NINTENDO,
			supportsMotion = true,
			swapFaceButtonsByDefault = true
		),
		ControllerProfile(
			vendorId = 0x057e,
			productId = 0x2009,
			name = "Nintendo Switch Pro Controller",
			family = ControllerFamily.NINTENDO,
			supportsMotion = true,
			swapFaceButtonsByDefault = true
		),
		ControllerProfile(
			vendorId = 0x057e,
			productId = 0x200e,
			name = "Nintendo Switch Joy-Con (Combined)",
			family = ControllerFamily.NINTENDO,
			supportsMotion = true,
			swapFaceButtonsByDefault = true
		),
		// Common Third-Party Android / Mobile Controllers
		ControllerProfile(
			vendorId = 0x2dc8,
			productId = 0x6001,
			name = "8BitDo SN30 Pro",
			family = ControllerFamily.THIRD_PARTY,
			supportsMotion = true
		),
		ControllerProfile(
			vendorId = 0x2dc8,
			productId = 0x6003,
			name = "8BitDo Pro 2",
			family = ControllerFamily.THIRD_PARTY,
			supportsMotion = true
		),
		ControllerProfile(
			vendorId = 0x2dc8,
			productId = 0x6106,
			name = "8BitDo Ultimate",
			family = ControllerFamily.THIRD_PARTY
		),
		ControllerProfile(
			vendorId = 0x2dc8,
			productId = 0x310a,
			name = "8BitDo Ultimate 2C",
			family = ControllerFamily.THIRD_PARTY
		),
		ControllerProfile(
			vendorId = 0x358a,
			productId = 0x0101,
			name = "Backbone One (USB-C)",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
		),
		ControllerProfile(
			vendorId = 0x358a,
			productId = 0x0102,
			name = "Backbone One PlayStation Edition",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
		),
		ControllerProfile(
			vendorId = 0x1532,
			productId = 0x0707,
			name = "Razer Kishi",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
		),
		ControllerProfile(
			vendorId = 0x1532,
			productId = 0x070a,
			name = "Razer Kishi V2",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
		),
		ControllerProfile(
			vendorId = 0x1532,
			productId = 0x0710,
			name = "Razer Kishi Ultra",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = 0x3537,
			productId = 0x1001,
			name = "GameSir X2",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
		),
		ControllerProfile(
			vendorId = 0x3537,
			productId = 0x1002,
			name = "GameSir X2 Pro",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
		),
		ControllerProfile(
			vendorId = 0x3537,
			productId = 0x1004,
			name = "GameSir G8 Galileo",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
		),
		ControllerProfile(
			vendorId = 0x3537,
			productId = 0x1005,
			name = "GameSir G8 Plus",
			family = ControllerFamily.THIRD_PARTY,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = 0x3537,
			productId = 0x1010,
			name = "GameSir G8 Plus (Switch/HID)",
			family = ControllerFamily.THIRD_PARTY,
			supportsMotion = true,
			supportsDualMotorRumble = true
		),
		ControllerProfile(
			vendorId = 0x046d,
			productId = 0xc21d,
			name = "Logitech Gamepad F310",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
		),
		ControllerProfile(
			vendorId = 0x046d,
			productId = 0xc21f,
			name = "Logitech Wireless Gamepad F710",
			family = ControllerFamily.THIRD_PARTY
		)
	).associateBy { keyOf(it.vendorId, it.productId) }

	private fun keyOf(vendorId: Int, productId: Int): Long =
		((vendorId.toLong() and 0xFFFFL) shl 16) or (productId.toLong() and 0xFFFFL)

	fun lookup(vendorId: Int, productId: Int): ControllerProfile? =
		profiles[keyOf(vendorId, productId)]

	fun resolve(vendorId: Int, productId: Int, fallbackName: String = "Generic Controller"): ControllerProfile {
		lookup(vendorId, productId)?.let { return it }
		if (vendorId == 0 && productId == 0) {
			inferFromName(vendorId, productId, fallbackName)?.let { return it }
		}
		return ControllerProfile(
			vendorId = vendorId,
			productId = productId,
			name = fallbackName,
			family = ControllerFamily.GENERIC
		)
	}

	private fun inferFromName(vendorId: Int, productId: Int, rawName: String): ControllerProfile? {
		val lower = rawName.lowercase()
		return when {
			lower.contains("dualsense edge") -> ControllerProfile(
				vendorId = vendorId,
				productId = productId,
				name = rawName,
				family = ControllerFamily.DUALSENSE_EDGE,
				supportsAdaptiveTriggers = true,
				supportsDualSenseHid = true,
				supportsTouchpad = true,
				supportsMotion = true,
				supportsDualMotorRumble = true
			)
			lower.contains("dualsense") -> ControllerProfile(
				vendorId = vendorId,
				productId = productId,
				name = rawName,
				family = ControllerFamily.DUALSENSE,
				supportsAdaptiveTriggers = true,
				supportsDualSenseHid = true,
				supportsTouchpad = true,
				supportsMotion = true,
				supportsDualMotorRumble = true
			)
			lower.contains("dualshock 4") || lower.contains("wireless controller") -> ControllerProfile(
				vendorId = vendorId,
				productId = productId,
				name = rawName,
				family = ControllerFamily.DUALSHOCK_4,
				supportsTouchpad = true,
				supportsMotion = true,
				supportsDualMotorRumble = true
			)
			lower.contains("xbox") -> ControllerProfile(
				vendorId = vendorId,
				productId = productId,
				name = rawName,
				family = ControllerFamily.XBOX,
				supportsDualMotorRumble = true
			)
			lower.contains("pro controller") || lower.contains("joy-con") -> ControllerProfile(
				vendorId = vendorId,
				productId = productId,
				name = rawName,
				family = ControllerFamily.NINTENDO,
				supportsMotion = true,
				supportsDualMotorRumble = true,
				swapFaceButtonsByDefault = true
			)
			else -> null
		}
	}

	fun resolve(device: InputDevice): ControllerProfile =
		resolve(device.vendorId, device.productId, device.name ?: "Generic Controller")

	fun isDualSense(vendorId: Int, productId: Int, deviceName: String? = null): Boolean {
		val family = resolve(vendorId, productId, deviceName ?: "").family
		return family == ControllerFamily.DUALSENSE || family == ControllerFamily.DUALSENSE_EDGE
	}

	fun allProfiles(): Collection<ControllerProfile> = profiles.values
}

object GamepadDeviceClassifier {
	fun isPhysicalGamepad(
		isVirtual: Boolean,
		sources: Int,
		hasJoystickAxes: Boolean,
		deviceName: String?
	): Boolean {
		if (isVirtual) return false
		val hasGamepad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
		if (hasGamepad) return true
		val hasJoystick = (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
		if (!hasJoystick || !hasJoystickAxes) return false
		val lower = deviceName?.lowercase().orEmpty()
		if (lower.contains("touchpad") ||
			lower.contains("trackpad") ||
			lower.contains("accelerometer") ||
			lower.contains("gyro") ||
			lower.contains("motion sensor") ||
			lower.contains("imu")
		) {
			return false
		}
		return true
	}

	fun isPhysicalGamepad(device: InputDevice?): Boolean {
		if (device == null) return false
		val hasAxes = device.getMotionRange(MotionEvent.AXIS_X) != null ||
			device.getMotionRange(MotionEvent.AXIS_Y) != null
		return isPhysicalGamepad(
			isVirtual = device.isVirtual,
			sources = device.sources,
			hasJoystickAxes = hasAxes,
			deviceName = device.name
		)
	}
}

object ControllerConnectionResolver {
	fun resolve(
		usbConnected: Boolean,
		usbProfile: ControllerProfile?,
		systemGamepads: List<ControllerProfile>,
		hasTouchpadDevice: Boolean,
		hasGamepadImu: Boolean,
		hapticsMode: String,
		triggerMode: String
	): ControllerConnectionSnapshot {
		if (usbConnected) {
			val primary = usbProfile ?: ControllerProfile(
				vendorId = ControllerMappingTable.VENDOR_SONY,
				productId = ControllerMappingTable.PID_DUALSENSE,
				name = "Sony DualSense",
				family = ControllerFamily.DUALSENSE,
				supportsAdaptiveTriggers = true,
				supportsDualSenseHid = true,
				supportsTouchpad = true,
				supportsMotion = true,
				supportsDualMotorRumble = true
			)
			return ControllerConnectionSnapshot(
				connected = true,
				controllerName = primary.name,
				family = primary.family,
				transport = ControllerTransport.USB_HID,
				hapticsMode = hapticsMode,
				triggerMode = triggerMode,
				hasTouchpad = true,
				hasGamepadImu = hasGamepadImu,
				connectedCount = maxOf(1, systemGamepads.size)
			)
		}
		if (systemGamepads.isNotEmpty()) {
			val primary = systemGamepads.firstOrNull {
				it.family == ControllerFamily.DUALSENSE || it.family == ControllerFamily.DUALSENSE_EDGE
			} ?: systemGamepads.firstOrNull {
				it.family == ControllerFamily.DUALSHOCK_4
			} ?: systemGamepads.firstOrNull {
				it.family != ControllerFamily.GENERIC
			} ?: systemGamepads.first()
			return ControllerConnectionSnapshot(
				connected = true,
				controllerName = primary.name,
				family = primary.family,
				transport = ControllerTransport.BLUETOOTH_OR_SYSTEM,
				hapticsMode = hapticsMode,
				triggerMode = triggerMode,
				hasTouchpad = hasTouchpadDevice || primary.supportsTouchpad,
				hasGamepadImu = hasGamepadImu,
				connectedCount = systemGamepads.size
			)
		}
		return ControllerConnectionSnapshot.disconnected(hapticsMode = hapticsMode)
	}
}
