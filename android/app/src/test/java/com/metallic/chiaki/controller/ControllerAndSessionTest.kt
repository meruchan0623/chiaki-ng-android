// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.view.KeyEvent
import android.view.Surface
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.session.MicPcmFrameBuffer
import com.metallic.chiaki.session.RollingAverage60s
import com.metallic.chiaki.session.RollingCounter60s
import com.metallic.chiaki.session.SessionShutdownCoordinator
import com.metallic.chiaki.session.StreamDiagnosticsTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerAndSessionTest {

	@Test
	fun vidPidTable_identifiesDualSenseAndEdge() {
		val ds = ControllerMappingTable.lookup(0x054c, 0x0ce6)
		assertNotNull(ds)
		assertEquals(ControllerFamily.DUALSENSE, ds!!.family)
		assertTrue(ds.supportsAdaptiveTriggers)
		assertTrue(ds.supportsDualSenseHid)
		assertTrue(ControllerMappingTable.isDualSense(0x054c, 0x0ce6))

		val edge = ControllerMappingTable.lookup(0x054c, 0x0df2)
		assertNotNull(edge)
		assertEquals(ControllerFamily.DUALSENSE_EDGE, edge!!.family)
		assertTrue(ControllerMappingTable.isDualSense(0x054c, 0x0df2))
	}

	@Test
	fun vidPidTable_identifiesDualShockHandheldAndThirdParty() {
		val ds4 = ControllerMappingTable.lookup(0x054c, 0x09cc)
		assertNotNull(ds4)
		assertEquals(ControllerFamily.DUALSHOCK_4, ds4!!.family)
		assertFalse(ds4.supportsAdaptiveTriggers)
		assertTrue(ds4.supportsTouchpad)

		val steamDeck = ControllerMappingTable.lookup(0x28de, 0x1205)
		assertNotNull(steamDeck)
		assertEquals(ControllerFamily.HANDHELD, steamDeck!!.family)

		val switchPro = ControllerMappingTable.lookup(0x057e, 0x2009)
		assertNotNull(switchPro)
		assertTrue(switchPro!!.swapFaceButtonsByDefault)

		val unknown = ControllerMappingTable.resolve(0x1234, 0x5678, "Custom Pad")
		assertEquals(ControllerFamily.GENERIC, unknown.family)
		assertEquals("Custom Pad", unknown.name)
	}

	@Test
	fun dualSenseUsb0x02_encodesRumbleTriggersAndLed() {
		val leftTriggerData = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A)
		val rightTriggerData = byteArrayOf(0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A)
		val report = DualSenseHidProtocol.buildUsbOutputReport(
			rumbleLeft = 200,
			rumbleRight = 100,
			enableRumble = true,
			intensity = 0x60,
			leftTriggerType = 0x02,
			leftTriggerData = leftTriggerData,
			rightTriggerType = 0x06,
			rightTriggerData = rightTriggerData,
			ledRgb = Triple(0x10, 0x20, 0xFF)
		)

		assertEquals(DualSenseHidProtocol.USB_REPORT_SIZE, report.size)
		assertEquals(0x02.toByte(), report[0])
		assertEquals(100.toByte(), report[3])
		assertEquals(200.toByte(), report[4])
		assertEquals(0x06.toByte(), report[11])
		assertEquals(0x11.toByte(), report[12])
		assertEquals(0x02.toByte(), report[22])
		assertEquals(0x01.toByte(), report[23])
		assertEquals(0x60.toByte(), report[37])
		assertEquals(0x10.toByte(), report[45])
		assertEquals(0x20.toByte(), report[46])
		assertEquals(0xFF.toByte(), report[47])
		assertTrue((report[39].toInt() and 0x04) != 0)
	}

	@Test
	fun dualSenseUsb0x02_legacyFirmwareHalvesRumble() {
		val report = DualSenseHidProtocol.buildUsbOutputReport(
			rumbleLeft = 200,
			rumbleRight = 100,
			enableRumble = true,
			isDualSenseEdge = false,
			firmwareVersion = 0x0200
		)
		assertTrue((report[1].toInt() and 0x01) != 0)
		assertEquals(100.toByte(), report[4])
		assertEquals(50.toByte(), report[3])
	}

	@Test
	fun dualSenseClearTriggers_sends0x05OnBothTriggers() {
		val report = DualSenseHidProtocol.buildClearTriggerEffectsReport()
		assertEquals(DualSenseHidProtocol.USB_REPORT_SIZE, report.size)
		assertEquals(0x02.toByte(), report[0])
		assertEquals(0x05.toByte(), report[11]) // right trigger type
		assertEquals(0x05.toByte(), report[22]) // left trigger type
		assertTrue((report[1].toInt() and 0x0C) == 0x0C)
		for (i in 12..21) assertEquals(0.toByte(), report[i])
		for (i in 23..32) assertEquals(0.toByte(), report[i])
	}

	@Test
	fun dualSenseBt0x32_encodesHeaderSamplesAndCrc32() {
		val samples = ShortArray(DualSenseHidProtocol.BT_WAVEFORM_SAMPLES)
		samples[0] = 32767
		samples[1] = -32768
		samples[2] = 2560 // 2560 / 256 = 10

		val report = DualSenseHidProtocol.encodeBtWaveformReport(samples, counter = 7, sequence = 3)
		assertEquals(DualSenseHidProtocol.BT_WAVEFORM_REPORT_SIZE, report.size)
		assertEquals(0x32.toByte(), report[0])
		assertEquals(0x30.toByte(), report[1]) // (3 & 15) << 4
		assertEquals(0x91.toByte(), report[2])
		assertEquals(4.toByte(), report[3])
		assertEquals(0x66.toByte(), report[4])
		assertEquals(64.toByte(), report[5])
		assertEquals(64.toByte(), report[6])
		assertEquals(7.toByte(), report[7])
		assertEquals(0xd2.toByte(), report[8])
		assertEquals(64.toByte(), report[9])
		assertEquals(127.toByte(), report[10])
		assertEquals((-128).toByte(), report[11])
		assertEquals(10.toByte(), report[12])

		// Verify CRC-32 is non-zero and deterministic
		val report2 = DualSenseHidProtocol.encodeBtWaveformReport(samples, counter = 7, sequence = 3)
		assertTrue(report.contentEquals(report2))
		val crcBytes = report.copyOfRange(138, 142)
		assertTrue(crcBytes.any { it != 0.toByte() })
	}

	@Test
	fun dualMotorEnvelope_computesFromRumbleAndHapticPcm() {
		val rumbleEnv = DualMotorEnvelope.fromRumble(180U, 90U)
		assertEquals(180, rumbleEnv.leftAmplitude)
		assertEquals(90, rumbleEnv.rightAmplitude)
		assertFalse(rumbleEnv.isSilent)

		val silentEnv = DualMotorEnvelope.fromRumble(0U, 0U)
		assertTrue(silentEnv.isSilent)

		val pcm = ShortArray(64) { idx -> if (idx % 2 == 0) 16384 else 0 }
		val pcmEnv = DualMotorEnvelope.fromHapticPcm(pcm)
		assertTrue(pcmEnv.leftAmplitude > 100)
		assertEquals(0, pcmEnv.rightAmplitude)
	}

	@Test
	fun sixAxisMapper_compensatesDisplayRotation() {
		val (ax0, ay0, az0) = SixAxisMapper.mapAccelerometer(9.80665f, 0f, 9.80665f, Surface.ROTATION_0)
		assertEquals(0f, ax0, 0.01f)
		assertEquals(1f, ay0, 0.01f)
		assertEquals(1f, az0, 0.01f)

		val (ax90, ay90, az90) = SixAxisMapper.mapAccelerometer(9.80665f, 9.80665f, 0f, Surface.ROTATION_90)
		assertEquals(-1f, ax90, 0.01f)
		assertEquals(0f, ay90, 0.01f)
		assertEquals(-1f, az90, 0.01f)

		val (gx90, gy90, gz90) = SixAxisMapper.mapGyroscope(1.5f, 2.0f, 0.5f, Surface.ROTATION_90)
		assertEquals(-2.0f, gx90, 0.001f)
		assertEquals(0.5f, gy90, 0.001f)
		assertEquals(-1.5f, gz90, 0.001f)
	}

	@Test
	fun comboMenuDetector_triggersOnceAfterHoldThreshold() {
		val detector = ComboMenuDetector(holdThresholdMs = 300L)
		val combo = ComboMenuDetector.DEFAULT_COMBO_MASK

		assertFalse(detector.update(ControllerState.BUTTON_L1, 1000L))
		assertFalse(detector.update(combo, 1000L))
		assertFalse(detector.update(combo, 1250L))
		assertTrue(detector.update(combo, 1300L))
		// Does not re-trigger while still held
		assertFalse(detector.update(combo, 1600L))
		// Resets on release
		assertFalse(detector.update(0U, 1700L))
		assertFalse(detector.update(combo, 1800L))
		assertTrue(detector.update(combo, 2150L))
	}

	@Test
	fun dpadTouchMapper_mapsDirectionsToTouchpadPoints() {
		val mapper = DPadTouchMapper(ps5Touchpad = true)
		assertNull(mapper.directionToTouchPoint(0U))

		val leftUp = mapper.directionToTouchPoint(ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_UP)
		assertNotNull(leftUp)
		assertTrue(leftUp!!.first.toInt() < mapper.maxX / 2)
		assertTrue(leftUp.second.toInt() < mapper.maxY / 2)

		val rightDown = mapper.directionToTouchPoint(ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_DOWN)
		assertNotNull(rightDown)
		assertTrue(rightDown!!.first.toInt() > mapper.maxX / 2)
		assertTrue(rightDown.second.toInt() > mapper.maxY / 2)
	}

	@Test
	fun keyboardMouseMapper_mapsWasdButtonsAndMouseDelta() {
		val mapper = KeyboardMouseMapper(mouseSensitivity = 20.0f)
		assertTrue(mapper.onKey(KeyEvent.KEYCODE_W, true))
		assertTrue(mapper.onKey(KeyEvent.KEYCODE_D, true))
		assertTrue(mapper.onKey(KeyEvent.KEYCODE_SPACE, true))
		mapper.onMouseButton(left = true, right = false)
		mapper.onMouseMove(10f, -5f)

		val state = mapper.buildControllerState()
		assertEquals(Short.MAX_VALUE, state.leftX)
		assertEquals(Short.MIN_VALUE, state.leftY)
		assertTrue((state.buttons and ControllerState.BUTTON_CROSS) != 0U)
		assertEquals(UByte.MAX_VALUE, state.r2State)
		assertEquals(0.toUByte(), state.l2State)
		assertTrue(state.rightX > 0)
		assertTrue(state.rightY < 0)
	}

	@Test
	fun multiTouchPadMapper_tracksTwoSimultaneousTouches() {
		val mapper = MultiTouchPadMapper(ps5Touchpad = true)
		val t0 = mapper.onPointerDown(0, 100f, 100f, 1000f, 500f)
		val t1 = mapper.onPointerDown(1, 900f, 400f, 1000f, 500f)
		val t2 = mapper.onPointerDown(2, 500f, 250f, 1000f, 500f)

		assertNotNull(t0)
		assertNotNull(t1)
		assertNull(t2) // max 2 touches
		assertEquals(2, mapper.activeTouchCount())

		assertTrue(mapper.onPointerMove(0, 200f, 150f, 1000f, 500f))
		mapper.onPointerUp(0)
		assertEquals(1, mapper.activeTouchCount())
		mapper.clearAll()
		assertEquals(0, mapper.activeTouchCount())
	}

	@Test
	fun micPcmFrameBuffer_chunksFramesAndZeroesWhenMuted() {
		val buf = MicPcmFrameBuffer(samplesPerFrame = 480) // 960 bytes per frame
		val frames = mutableListOf<ByteArray>()
		val input = ByteArray(1920) { 0x42 }

		buf.push(input) { frames.add(it) }
		assertEquals(2, frames.size)
		assertEquals(960, frames[0].size)
		assertEquals(0x42.toByte(), frames[0][0])

		frames.clear()
		buf.muted = true
		buf.push(ByteArray(960) { 0x55 }) { frames.add(it) }
		assertEquals(1, frames.size)
		assertTrue(frames[0].all { it == 0.toByte() })
	}

	@Test
	fun rollingDiagnostics60s_computesAverageSumAndExpiresOldSamples() {
		val avg = RollingAverage60s()
		avg.record(1_000_000L, 1.0)
		avg.record(30_000_000L, 3.0)
		assertEquals(2.0, avg.average(30_000_000L), 0.001)
		// At 62s, the 1s sample expires
		assertEquals(3.0, avg.average(62_000_000L), 0.001)

		val counter = RollingCounter60s()
		counter.recordTotal(1_000_000L, 10L)
		counter.recordTotal(10_000_000L, 15L) // +5
		counter.recordTotal(40_000_000L, 18L) // +3
		assertEquals(8L, counter.sum(40_000_000L))
		// At 75s, the +5 at 10s expires, leaving +3
		assertEquals(3L, counter.sum(75_000_000L))
	}

	@Test
	fun streamDiagnosticsTracker_aggregatesSnapshot() {
		val tracker = StreamDiagnosticsTracker()
		tracker.recordSample(
			nowUs = 1_000_000L,
			receivedVideoMbps = 14.5,
			receivedVideoFps = 59.9,
			targetVideoMbps = 15.0,
			packetLossPercent = 0.2,
			totalFramesLost = 100L,
			rttMs = 12.0
		)
		val snap = tracker.recordSample(
			nowUs = 5_000_000L,
			receivedVideoMbps = 15.0,
			receivedVideoFps = 60.0,
			targetVideoMbps = 15.0,
			packetLossPercent = 0.6,
			totalFramesLost = 104L,
			rttMs = 16.0
		)
		assertEquals(15.0, snap.receivedVideoMbps, 0.001)
		assertEquals(60.0, snap.receivedVideoFps, 0.001)
		assertEquals(0.4, snap.recentPacketLossPercent, 0.001)
		assertEquals(4L, snap.recentFramesLost)
		assertEquals(14.0, snap.rttMs, 0.001)
	}

	@Test
	fun shutdownCoordinator_waitsForSessionExitBeforeHolepunchFini() {
		val order = mutableListOf<String>()
		val coordinator = SessionShutdownCoordinator(
			clearAdaptiveTriggers = { order.add("clear_triggers_0x05") },
			stopMicrophone = { order.add("stop_mic") },
			stopAndJoinSession = { order.add("session_stop_and_join") },
			finiHolepunchSession = { order.add("chiaki_holepunch_session_fini") }
		)
		coordinator.shutdown()
		assertEquals(
			listOf("clear_triggers_0x05", "stop_mic", "session_stop_and_join", "chiaki_holepunch_session_fini"),
			order
		)
	}

	@Test
	fun ergonomicGeometry_dpad8WayAndDeadzone() {
		assertEquals(0U, ErgonomicTouchGeometry.computeDpadMask(0.1f, 0.1f))
		assertEquals(ControllerState.BUTTON_DPAD_RIGHT, ErgonomicTouchGeometry.computeDpadMask(0.8f, 0f))
		assertEquals(ControllerState.BUTTON_DPAD_UP, ErgonomicTouchGeometry.computeDpadMask(0f, -0.8f))
		assertEquals(
			ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_DOWN,
			ErgonomicTouchGeometry.computeDpadMask(0.6f, 0.6f)
		)
		assertEquals(
			ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_UP,
			ErgonomicTouchGeometry.computeDpadMask(-0.6f, -0.6f)
		)
	}

	@Test
	fun ergonomicGeometry_faceButtonsAndDiagonalRollChords() {
		assertEquals(0U, ErgonomicTouchGeometry.computeFaceButtonsMask(0.05f, 0.05f))
		assertEquals(ControllerState.BUTTON_PYRAMID, ErgonomicTouchGeometry.computeFaceButtonsMask(0f, -0.8f))
		assertEquals(ControllerState.BUTTON_MOON, ErgonomicTouchGeometry.computeFaceButtonsMask(0.8f, 0f))
		assertEquals(ControllerState.BUTTON_CROSS, ErgonomicTouchGeometry.computeFaceButtonsMask(0f, 0.8f))
		assertEquals(ControllerState.BUTTON_BOX, ErgonomicTouchGeometry.computeFaceButtonsMask(-0.8f, 0f))
		// Diagonal thumb-roll chords: Cross+Box and Cross+Moon
		assertEquals(
			ControllerState.BUTTON_BOX or ControllerState.BUTTON_CROSS,
			ErgonomicTouchGeometry.computeFaceButtonsMask(-0.6f, 0.6f)
		)
		assertEquals(
			ControllerState.BUTTON_MOON or ControllerState.BUTTON_CROSS,
			ErgonomicTouchGeometry.computeFaceButtonsMask(0.6f, 0.6f)
		)
	}

	@Test
	fun ergonomicGeometry_faceButtonsSwapCrossMoon() {
		assertEquals(
			ControllerState.BUTTON_CROSS,
			ErgonomicTouchGeometry.computeFaceButtonsMask(0.8f, 0f, swapCrossMoon = true)
		)
		assertEquals(
			ControllerState.BUTTON_MOON,
			ErgonomicTouchGeometry.computeFaceButtonsMask(0f, 0.8f, swapCrossMoon = true)
		)
	}

	@Test
	fun ergonomicGeometry_stickAxesDeadzoneAndSaturation() {
		// Inside deadzone -> (0, 0)
		assertEquals(0.toShort() to 0.toShort(), ErgonomicTouchGeometry.computeStickAxes(5f, 5f, 100f, deadzone = 0.08f))
		// Full deflection right -> (32767, 0)
		assertEquals(32767.toShort() to 0.toShort(), ErgonomicTouchGeometry.computeStickAxes(150f, 0f, 100f))
		// Full deflection up -> (0, -32767)
		assertEquals(0.toShort() to (-32767).toShort(), ErgonomicTouchGeometry.computeStickAxes(0f, -200f, 100f))
		// Diagonal saturation stays within circle
		val (sx, sy) = ErgonomicTouchGeometry.computeStickAxes(200f, 200f, 100f)
		assertTrue(sx in 23000..23300)
		assertTrue(sy in 23000..23300)
	}

	@Test
	fun ergonomicGeometry_touchpadClamping() {
		assertEquals(0.toUShort() to 0.toUShort(), ErgonomicTouchGeometry.mapTouchpadPoint(-0.5f, -1.0f))
		assertEquals(
			ControllerState.TOUCHPAD_WIDTH to ControllerState.TOUCHPAD_HEIGHT,
			ErgonomicTouchGeometry.mapTouchpadPoint(1.5f, 2.0f)
		)
		val (mx, my) = ErgonomicTouchGeometry.mapTouchpadPoint(0.5f, 0.5f)
		assertEquals(960.toUShort(), mx)
		assertEquals(471.toUShort(), my)
	}

	@Test
	fun ergonomicGeometry_resolveVirtualPadVisible() {
		assertTrue(ErgonomicTouchGeometry.resolveVirtualPadVisible(hasPhysicalGamepad = false, userOverride = null))
		assertFalse(ErgonomicTouchGeometry.resolveVirtualPadVisible(hasPhysicalGamepad = true, userOverride = null))
		assertTrue(ErgonomicTouchGeometry.resolveVirtualPadVisible(hasPhysicalGamepad = true, userOverride = true))
		assertFalse(ErgonomicTouchGeometry.resolveVirtualPadVisible(hasPhysicalGamepad = false, userOverride = false))
	}

	@Test
	fun ergonomicGeometry_leftStickSprintLock() {
		// Inside normal stick radius -> false
		assertFalse(ErgonomicTouchGeometry.isLeftStickSprintLocked(0f, -100f, 100f))
		// Beyond 1.22x radius straight up -> true
		assertTrue(ErgonomicTouchGeometry.isLeftStickSprintLocked(0f, -130f, 100f))
		// Beyond 1.22x radius slight angle up -> true
		assertTrue(ErgonomicTouchGeometry.isLeftStickSprintLocked(30f, -130f, 100f))
		// Beyond 1.22x radius downward or sideways -> false
		assertFalse(ErgonomicTouchGeometry.isLeftStickSprintLocked(0f, 130f, 100f))
		assertFalse(ErgonomicTouchGeometry.isLeftStickSprintLocked(130f, 0f, 100f))
	}

	@Test
	fun phoneHapticsMapper_perceptualAmplitudeAndThrottle() {
		val mapper = PhoneHapticsMapper(minIntervalMs = 45L, transientDeltaThreshold = 48)
		assertEquals(0, mapper.computePerceptualAmplitude(0, 0))
		val heavy = mapper.computePerceptualAmplitude(200, 0)
		val light = mapper.computePerceptualAmplitude(0, 80)
		assertTrue(heavy > light && light > 0)

		// First silent event is suppressed (already idle)
		assertFalse(mapper.shouldEmit(0, 1000L))
		// Idle -> active emits immediately
		assertTrue(mapper.shouldEmit(120, 1000L))
		// Within 45ms with small delta -> throttled
		assertFalse(mapper.shouldEmit(130, 1020L))
		// Within 45ms with sharp transient (>= 48) -> allowed
		assertTrue(mapper.shouldEmit(200, 1025L))
		// After >= 45ms -> allowed
		assertTrue(mapper.shouldEmit(195, 1075L))
		// Active -> silent emits once, then suppresses duplicate cancels
		assertTrue(mapper.shouldEmit(0, 1080L))
		assertFalse(mapper.shouldEmit(0, 1085L))
	}

	@Test
	fun phoneHapticsMapper_shouldVibratePhoneRule() {
		// Touch mode (no external gamepad) -> vibrate phone when rumble is enabled
		assertTrue(PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled = true, externalGamepadConnected = false))
		// External/Bluetooth gamepad connected -> never vibrate phone
		assertFalse(PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled = true, externalGamepadConnected = true))
		// Rumble disabled -> never vibrate phone
		assertFalse(PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled = false, externalGamepadConnected = false))
		assertFalse(PhoneHapticsMapper.shouldVibratePhone(rumbleEnabled = false, externalGamepadConnected = true))
	}
}
