// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.view.InputDevice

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
		// Nintendo
		ControllerProfile(
			vendorId = 0x057e,
			productId = 0x2009,
			name = "Nintendo Switch Pro Controller",
			family = ControllerFamily.NINTENDO,
			supportsMotion = true,
			swapFaceButtonsByDefault = true
		),
		// Common Third-Party Android / Mobile Controllers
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
			vendorId = 0x3537,
			productId = 0x1004,
			name = "GameSir G8 Galileo",
			family = ControllerFamily.THIRD_PARTY,
			supportsDualMotorRumble = false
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

	fun resolve(vendorId: Int, productId: Int, fallbackName: String = "Generic Controller"): ControllerProfile =
		lookup(vendorId, productId) ?: ControllerProfile(
			vendorId = vendorId,
			productId = productId,
			name = fallbackName,
			family = ControllerFamily.GENERIC
		)

	fun resolve(device: InputDevice): ControllerProfile =
		resolve(device.vendorId, device.productId, device.name ?: "Generic Controller")

	fun isDualSense(vendorId: Int, productId: Int): Boolean {
		val family = lookup(vendorId, productId)?.family
		return family == ControllerFamily.DUALSENSE || family == ControllerFamily.DUALSENSE_EDGE
	}

	fun allProfiles(): Collection<ControllerProfile> = profiles.values
}
