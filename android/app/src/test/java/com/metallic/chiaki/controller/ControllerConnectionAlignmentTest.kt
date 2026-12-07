// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.view.InputDevice
import android.view.KeyEvent
import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerConnectionAlignmentTest {

	@Test
	fun dualSenseStopRumble_setsEnableBitsSoFirmwareHaltsVibration() {
		// Modern DualSense / Edge firmware: (0, 0) with enableRumble=true must still set enableBits1 & enableBits3
		val modernStop = DualSenseHidProtocol.buildUsbOutputReport(
			rumbleLeft = 0,
			rumbleRight = 0,
			enableRumble = true,
			isDualSenseEdge = false,
			firmwareVersion = 0x0300,
			intensity = 0x00
		)
		assertTrue((modernStop[1].toInt() and 0x02) != 0)
		assertTrue((modernStop[2].toInt() and 0x40) != 0)
		assertTrue((modernStop[39].toInt() and 0x04) != 0)
		assertEquals(0.toByte(), modernStop[3])
		assertEquals(0.toByte(), modernStop[4])

		// Legacy DualSense firmware (< 0x0224): (0, 0) sets legacy rumble enable bits (0x01 | 0x02)
		val legacyStop = DualSenseHidProtocol.buildUsbOutputReport(
			rumbleLeft = 0,
			rumbleRight = 0,
			enableRumble = true,
			isDualSenseEdge = false,
			firmwareVersion = 0x0200
		)
		assertEquals(0x03, legacyStop[1].toInt() and 0x03)
		assertTrue((legacyStop[2].toInt() and 0x40) != 0)
		assertEquals(0.toByte(), legacyStop[3])
		assertEquals(0.toByte(), legacyStop[4])

		// Bluetooth 0x31 stop-rumble mirrors payload + non-zero CRC-32
		val btStop = DualSenseHidProtocol.buildBtOutputReport0x31(
			sequence = 2,
			rumbleLeft = 0,
			rumbleRight = 0,
			enableRumble = true
		)
		assertEquals(0x31.toByte(), btStop[0])
		assertTrue((btStop[2].toInt() and 0x02) != 0)
		assertTrue((btStop[40].toInt() and 0x04) != 0)
		assertTrue(btStop.copyOfRange(74, 78).any { it != 0.toByte() })
	}

	@Test
	fun dualSenseUsbInputParser_respectsPs5VsPs4TouchpadBounds() {
		val report = ByteArray(64)
		report[0] = 0x01
		report[1] = 0x80.toByte()
		report[2] = 0x80.toByte()
		report[3] = 0x80.toByte()
		report[4] = 0x80.toByte()
		// Touch 0 active: raw x=1919 (0x77F), raw y=1079 (0x437)
		// [34] = x[7:0] = 0x7F
		// [35] = (y[3:0] << 4) | x[11:8] = (0x7 << 4) | 0x7 = 0x77
		// [36] = y[11:4] = 0x43
		report[33] = 0x01
		report[34] = 0x7F.toByte()
		report[35] = 0x77.toByte()
		report[36] = 0x43.toByte()
		report[37] = 0x80.toByte()

		val ps5 = DualSenseUsbInputParser.parseUsbInputReport(report, ps5Touchpad = true)
		assertNotNull(ps5)
		assertEquals(1919.toUShort(), ps5!!.touches[0].x)
		assertEquals(1079.toUShort(), ps5.touches[0].y)

		val ps4 = DualSenseUsbInputParser.parseUsbInputReport(report, ps5Touchpad = false)
		assertNotNull(ps4)
		assertEquals(1919.toUShort(), ps4!!.touches[0].x)
		assertEquals(942.toUShort(), ps4.touches[0].y)
	}

	@Test
	fun controllerMappingTable_supportsExpandedDevicesAndZeroVidPidInference() {
		val elite2 = ControllerMappingTable.lookup(0x045e, 0x0b05)
		assertNotNull(elite2)
		assertEquals(ControllerFamily.XBOX, elite2!!.family)

		val joyCon = ControllerMappingTable.lookup(0x057e, 0x200e)
		assertNotNull(joyCon)
		assertEquals(ControllerFamily.NINTENDO, joyCon!!.family)
		assertTrue(joyCon.swapFaceButtonsByDefault)
		assertTrue(joyCon.supportsMotion)

		val gamesirG8Plus = ControllerMappingTable.lookup(0x3537, 0x1005)
		assertNotNull(gamesirG8Plus)
		assertEquals(ControllerFamily.THIRD_PARTY, gamesirG8Plus!!.family)
		assertTrue(gamesirG8Plus.supportsMotion)

		val kishiUltra = ControllerMappingTable.lookup(0x1532, 0x0710)
		assertNotNull(kishiUltra)
		assertTrue(kishiUltra!!.supportsDualMotorRumble)

		// Android sometimes exposes (0, 0) VID/PID over Bluetooth HID; infer by name
		val inferredDs = ControllerMappingTable.resolve(0, 0, "DualSense Wireless Controller")
		assertEquals(ControllerFamily.DUALSENSE, inferredDs.family)
		assertTrue(inferredDs.supportsTouchpad)

		val inferredSwitch = ControllerMappingTable.resolve(0, 0, "Pro Controller")
		assertEquals(ControllerFamily.NINTENDO, inferredSwitch.family)
		assertTrue(inferredSwitch.swapFaceButtonsByDefault)

		// Non-zero unknown VID/PID remains GENERIC
		val generic = ControllerMappingTable.resolve(0x1234, 0x5678, "DualSense Clone")
		assertEquals(ControllerFamily.GENERIC, generic.family)
	}

	@Test
	fun gamepadDeviceClassifier_distinguishesRealGamepadsFromVirtualTouchpadsAndSensors() {
		assertFalse(
			GamepadDeviceClassifier.isPhysicalGamepad(
				isVirtual = true,
				sources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK,
				hasJoystickAxes = true,
				deviceName = "Virtual Gamepad"
			)
		)
		assertFalse(
			GamepadDeviceClassifier.isPhysicalGamepad(
				isVirtual = false,
				sources = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE,
				hasJoystickAxes = false,
				deviceName = "DualSense Wireless Controller Touchpad"
			)
		)
		assertFalse(
			GamepadDeviceClassifier.isPhysicalGamepad(
				isVirtual = false,
				sources = InputDevice.SOURCE_JOYSTICK,
				hasJoystickAxes = true,
				deviceName = "DualSense Wireless Controller Motion Sensors"
			)
		)
		assertFalse(
			GamepadDeviceClassifier.isPhysicalGamepad(
				isVirtual = false,
				sources = InputDevice.SOURCE_JOYSTICK,
				hasJoystickAxes = false,
				deviceName = "Some Auxiliary Joystick"
			)
		)
		assertTrue(
			GamepadDeviceClassifier.isPhysicalGamepad(
				isVirtual = false,
				sources = InputDevice.SOURCE_GAMEPAD,
				hasJoystickAxes = false,
				deviceName = "Nintendo Switch Pro Controller"
			)
		)
		assertTrue(
			GamepadDeviceClassifier.isPhysicalGamepad(
				isVirtual = false,
				sources = InputDevice.SOURCE_JOYSTICK,
				hasJoystickAxes = true,
				deviceName = "8BitDo Pro 2"
			)
		)
	}

	@Test
	fun controllerConnectionResolver_prioritizesUsbHidAndDetectsBluetoothOrDisconnect() {
		val dsProfile = ControllerMappingTable.lookup(0x054c, 0x0ce6)!!

		// USB HID claimed even when InputDevice list is empty (kernel driver detached on OTG claimInterface)
		val usbSnap = ControllerConnectionResolver.resolve(
			usbConnected = true,
			usbProfile = dsProfile,
			systemGamepads = emptyList(),
			hasTouchpadDevice = false,
			hasGamepadImu = false,
			hapticsMode = "usb_hid",
			triggerMode = "usb_hid"
		)
		assertTrue(usbSnap.connected)
		assertEquals(ControllerTransport.USB_HID, usbSnap.transport)
		assertEquals("Sony DualSense", usbSnap.controllerName)
		assertTrue(usbSnap.hasTouchpad)
		assertEquals(1, usbSnap.connectedCount)
		assertEquals("Sony DualSense · USB HID", usbSnap.formatShortStatus())

		// Bluetooth DualSense + generic pad prefers DualSense as primary
		val genericPad = ControllerMappingTable.resolve(0x1234, 0x0001, "Generic Pad")
		val btSnap = ControllerConnectionResolver.resolve(
			usbConnected = false,
			usbProfile = null,
			systemGamepads = listOf(genericPad, dsProfile),
			hasTouchpadDevice = true,
			hasGamepadImu = true,
			hapticsMode = "bt_dual_motor",
			triggerMode = "bluetooth_unsupported"
		)
		assertTrue(btSnap.connected)
		assertEquals(ControllerTransport.BLUETOOTH_OR_SYSTEM, btSnap.transport)
		assertEquals("Sony DualSense", btSnap.controllerName)
		assertEquals(2, btSnap.connectedCount)
		assertTrue(btSnap.hasGamepadImu)
		assertEquals("Sony DualSense · BT (+1)", btSnap.formatShortStatus())

		// Disconnected snapshot
		val noneSnap = ControllerConnectionResolver.resolve(
			usbConnected = false,
			usbProfile = null,
			systemGamepads = emptyList(),
			hasTouchpadDevice = false,
			hasGamepadImu = false,
			hapticsMode = "phone_lra",
			triggerMode = "none"
		)
		assertFalse(noneSnap.connected)
		assertEquals(ControllerTransport.NONE, noneSnap.transport)
		assertNull(noneSnap.formatShortStatus())
	}

	@Test
	fun gamepadAxisMapper_clampsWithoutOverflowAndArbitratesTriggers() {
		// Overshoot beyond [-1, 1] must never wrap around Short
		assertEquals(Short.MAX_VALUE, GamepadAxisMapper.normalizeSignedAxis(1.5f))
		assertEquals((-Short.MAX_VALUE.toInt()).toShort(), GamepadAxisMapper.normalizeSignedAxis(-1.5f))
		assertEquals(0.toShort(), GamepadAxisMapper.normalizeSignedAxis(0.05f, flatDeadzone = 0.08f))
		assertEquals(0.toShort(), GamepadAxisMapper.normalizeSignedAxis(Float.NaN))

		// Trigger normalization & AXIS_BRAKE/AXIS_GAS fallback
		assertEquals(0.toUByte(), GamepadAxisMapper.resolveTriggerValue(-0.1f, 0.0f))
		assertEquals(255.toUByte(), GamepadAxisMapper.resolveTriggerValue(0.0f, 1.3f))
		assertEquals(128.toUByte(), GamepadAxisMapper.resolveTriggerValue(0.0f, 0.5f))

		// Analog trigger device must NOT spike to 255 on release when analog drops to 0 before KEYCODE_BUTTON_L2 UP
		assertEquals(
			0.toUByte(),
			GamepadAxisMapper.resolveMergedTrigger(analogValue = 0U, keyValue = 255U, deviceHasAnalogTrigger = true)
		)
		// Digital-only trigger device (e.g. Switch Pro) uses keyValue
		assertEquals(
			255.toUByte(),
			GamepadAxisMapper.resolveMergedTrigger(analogValue = 0U, keyValue = 255U, deviceHasAnalogTrigger = false)
		)
	}

	@Test
	fun sixAxisEffectiveRotation_onlyCompensatesPhoneSensorNotExternalGamepad() {
		assertEquals(Surface.ROTATION_90, SixAxisMapper.effectiveRotation(Surface.ROTATION_90, usingExternalGamepadSensor = false))
		assertEquals(Surface.ROTATION_0, SixAxisMapper.effectiveRotation(Surface.ROTATION_90, usingExternalGamepadSensor = true))
	}

	@Test
	fun streamInputRoutingPolicy_releasesUiKeysWhenOverlayOrDialogsAreOpen() {
		assertEquals(
			StreamInputRoutingPolicy.KeyRoute.SEND_TO_GAMEPLAY,
			StreamInputRoutingPolicy.resolveKeyRoute(
				isGameplayActive = true,
				overlayVisible = false,
				hasModalDialog = false,
				keyCode = KeyEvent.KEYCODE_BUTTON_A
			)
		)
		assertEquals(
			StreamInputRoutingPolicy.KeyRoute.DISMISS_OVERLAY,
			StreamInputRoutingPolicy.resolveKeyRoute(
				isGameplayActive = false,
				overlayVisible = true,
				hasModalDialog = false,
				keyCode = KeyEvent.KEYCODE_BUTTON_B
			)
		)
		assertEquals(
			StreamInputRoutingPolicy.KeyRoute.PASS_TO_UI,
			StreamInputRoutingPolicy.resolveKeyRoute(
				isGameplayActive = false,
				overlayVisible = true,
				hasModalDialog = false,
				keyCode = KeyEvent.KEYCODE_DPAD_DOWN
			)
		)
		assertEquals(
			StreamInputRoutingPolicy.KeyRoute.PASS_TO_UI,
			StreamInputRoutingPolicy.resolveKeyRoute(
				isGameplayActive = false,
				overlayVisible = false,
				hasModalDialog = true,
				keyCode = KeyEvent.KEYCODE_ENTER
			)
		)
	}

	@Test
	fun controllerMappingTable_isDualSenseRecognizesZeroVidPidBluetoothNames() {
		assertTrue(ControllerMappingTable.isDualSense(0, 0, "DualSense Wireless Controller"))
		assertTrue(ControllerMappingTable.isDualSense(0, 0, "DualSense Edge Wireless Controller"))
		assertFalse(ControllerMappingTable.isDualSense(0x1234, 0x5678, "DualSense Clone"))
		assertFalse(ControllerMappingTable.isDualSense(0, 0, "Xbox Wireless Controller"))
	}

	@Test
	fun gamepadFaceButtonMapper_coheresSwapCrossMoonWithDeviceDefaultWithoutDoubleNegation() {
		val psProfile = ControllerMappingTable.lookup(0x054c, 0x0ce6)
		val xboxProfile = ControllerMappingTable.lookup(0x045e, 0x0b13)
		val nintendoProfile = ControllerMappingTable.lookup(0x057e, 0x2009)

		// Standard PS/Xbox controller with preference off -> unswapped
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_CROSS, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_A, false, psProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_MOON, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_B, false, xboxProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_BOX, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_X, false, psProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_PYRAMID, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_Y, false, xboxProfile))

		// Standard PS/Xbox controller with preference on -> swapped
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_MOON, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_A, true, psProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_CROSS, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_B, true, xboxProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_PYRAMID, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_X, true, psProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_BOX, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_Y, true, xboxProfile))

		// Nintendo Switch Pro with preference off -> auto-swapped via swapFaceButtonsByDefault
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_MOON, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_A, false, nintendoProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_CROSS, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_B, false, nintendoProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_PYRAMID, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_X, false, nintendoProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_BOX, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_Y, false, nintendoProfile))

		// Nintendo Switch Pro with preference also enabled -> stays swapped (no double-negation!)
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_MOON, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_A, true, nintendoProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_CROSS, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_B, true, nintendoProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_PYRAMID, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_X, true, nintendoProfile))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_BOX, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_Y, true, nintendoProfile))

		// Null profile follows preference directly
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_CROSS, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_A, false, null))
		assertEquals(com.metallic.chiaki.lib.ControllerState.BUTTON_MOON, GamepadFaceButtonMapper.resolveFaceButtonMask(KeyEvent.KEYCODE_BUTTON_A, true, null))
	}

	@Test
	fun dualSenseUsbInputParser_partialBufferLengthMatchesExactLengthWithoutCopy() {
		val largeBuf = ByteArray(128) { 0x5A }
		largeBuf[0] = 0x01
		largeBuf[1] = 0xFF.toByte()
		largeBuf[2] = 0x00
		largeBuf[3] = 0x80.toByte()
		largeBuf[4] = 0x80.toByte()
		largeBuf[5] = 0xCC.toByte()
		largeBuf[6] = 0x33.toByte()
		largeBuf[8] = 0x20
		largeBuf[9] = 0x01
		largeBuf[10] = 0x02
		largeBuf[33] = 0x03
		largeBuf[34] = 0x7F.toByte()
		largeBuf[35] = 0x77.toByte()
		largeBuf[36] = 0x43.toByte()
		largeBuf[37] = 0x80.toByte()

		val reused = com.metallic.chiaki.lib.ControllerState()
		assertTrue(DualSenseUsbInputParser.parseUsbInputReportInto(largeBuf, reused, ps5Touchpad = true, reportLength = 64))
		assertEquals(Short.MAX_VALUE, reused.leftX)
		assertEquals(1919.toUShort(), reused.touches[0].x)
		assertEquals(1079.toUShort(), reused.touches[0].y)

		// Truncated packet (< 44 bytes) must be rejected even if backing array is 128 bytes
		assertFalse(DualSenseUsbInputParser.parseUsbInputReportInto(largeBuf, reused, ps5Touchpad = true, reportLength = 43))
	}

	@Test
	fun ergonomicGeometry_touchpadClampingSupportsPs5AndPs4Bounds() {
		assertEquals(1919.toUShort() to 1079.toUShort(), ErgonomicTouchGeometry.mapTouchpadPoint(1.5f, 1.5f, ps5Touchpad = true))
		assertEquals(960.toUShort() to 540.toUShort(), ErgonomicTouchGeometry.mapTouchpadPoint(0.5f, 0.5f, ps5Touchpad = true))
		assertEquals(1920.toUShort() to 942.toUShort(), ErgonomicTouchGeometry.mapTouchpadPoint(1.5f, 1.5f, ps5Touchpad = false))
	}
}
