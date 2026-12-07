// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.session.MicPcmFrameBuffer
import com.metallic.chiaki.session.RollingAverage60s
import com.metallic.chiaki.session.RollingCounter60s
import com.metallic.chiaki.session.RollingPacketLossWindow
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
		val report = DualSenseHidProtocol.buildClearTriggerEffectsReport(intensity = 0x62)
		assertEquals(DualSenseHidProtocol.USB_REPORT_SIZE, report.size)
		assertEquals(0x02.toByte(), report[0])
		assertEquals(0x05.toByte(), report[11]) // right trigger type
		assertEquals(0x05.toByte(), report[22]) // left trigger type
		assertEquals(0x62.toByte(), report[37]) // intensity preserved
		assertTrue((report[1].toInt() and 0x0C) == 0x0C)
		assertTrue((report[2].toInt() and 0x40) == 0x40)
		for (i in 12..21) assertEquals(0.toByte(), report[i])
		for (i in 23..32) assertEquals(0.toByte(), report[i])
	}

	@Test
	fun dualSenseTriggerEffectsOnly_setsTriggerEnableBitsWithoutRumbleBits() {
		val leftData = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A)
		val rightData = byteArrayOf(0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A)
		val report = DualSenseHidProtocol.buildUsbOutputReport(
			intensity = 0x90,
			leftTriggerType = 0x26,
			leftTriggerData = leftData,
			rightTriggerType = 0x21,
			rightTriggerData = rightData
		)
		assertEquals(0x0C, report[1].toInt() and 0xFF)
		assertEquals(0x40, report[2].toInt() and 0xFF)
		assertEquals(0x00, report[39].toInt() and 0xFF)
		assertEquals(0x21.toByte(), report[11])
		assertEquals(0x26.toByte(), report[22])
		assertEquals(0x90.toByte(), report[37])
		for (i in 0 until 10) {
			assertEquals(rightData[i], report[12 + i])
			assertEquals(leftData[i], report[23 + i])
		}
	}

	@Test
	fun dualSenseRumbleOnly_preservesTriggerEnableBits() {
		val report = DualSenseHidProtocol.buildUsbOutputReport(
			rumbleLeft = 180,
			rumbleRight = 90,
			enableRumble = true,
			intensity = 0x00
		)
		// Trigger bits (0x04 | 0x08) must stay clear so firmware keeps active adaptive triggers
		assertEquals(0, report[1].toInt() and 0x0C)
		assertTrue((report[1].toInt() and 0x02) != 0)
		assertTrue((report[2].toInt() and 0x40) != 0)
		assertTrue((report[39].toInt() and 0x04) != 0)
	}

	@Test
	fun dualSenseIntensityState_allTriggerLevelsMatchChiakiNg() {
		assertEquals(0x00, DualSenseIntensityState.triggerNibbleFor(DualSenseIntensityState.LEVEL_STRONG))
		assertEquals(0x60, DualSenseIntensityState.triggerNibbleFor(DualSenseIntensityState.LEVEL_MEDIUM))
		assertEquals(0x90, DualSenseIntensityState.triggerNibbleFor(DualSenseIntensityState.LEVEL_WEAK))
		assertEquals(0xF0, DualSenseIntensityState.triggerNibbleFor(DualSenseIntensityState.LEVEL_OFF))

		assertEquals(0x00, DualSenseIntensityState.hapticNibbleFor(DualSenseIntensityState.LEVEL_STRONG))
		assertEquals(0x02, DualSenseIntensityState.hapticNibbleFor(DualSenseIntensityState.LEVEL_MEDIUM))
		assertEquals(0x03, DualSenseIntensityState.hapticNibbleFor(DualSenseIntensityState.LEVEL_WEAK))
		assertEquals(0x0F, DualSenseIntensityState.hapticNibbleFor(DualSenseIntensityState.LEVEL_OFF))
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

		// Noise-floor gating suppresses tiny DC/quantization noise
		val noise = ShortArray(64) { 20 }
		val noiseEnv = DualMotorEnvelope.fromHapticPcm(noise)
		assertTrue(noiseEnv.isSilent)

		// Subtle transient HD haptic pulse stays perceptible above motor deadband
		val subtleLeft = ShortArray(60) { idx -> if (idx == 0 || idx == 2) 1200 else 0 }
		val subtleEnv = DualMotorEnvelope.fromHapticPcm(subtleLeft, intensityScale = 1.0f)
		assertTrue(subtleEnv.leftAmplitude >= 6)
		assertEquals(0, subtleEnv.rightAmplitude)

		// Moderate signal (55% PCM) does not prematurely clip to 255 and scales smoothly with gain
		val moderatePcm = ShortArray(64) { idx -> if (idx % 2 == 0) 18000 else 0 }
		val moderateUnit = DualMotorEnvelope.fromHapticPcm(moderatePcm, intensityScale = 1.0f)
		assertTrue(moderateUnit.leftAmplitude in 90..150)
		val moderateSoft = DualMotorEnvelope.fromHapticPcm(moderatePcm, intensityScale = 0.6f)
		assertTrue(moderateSoft.leftAmplitude in 45 until moderateUnit.leftAmplitude)
		val moderateBoost = DualMotorEnvelope.fromHapticPcm(moderatePcm, intensityScale = 1.5f)
		assertTrue(moderateBoost.leftAmplitude > moderateUnit.leftAmplitude)

		// Off intensity scale silences output; weak reduces amplitude
		val offEnv = DualMotorEnvelope.fromHapticPcm(pcm, intensityScale = 0.0f)
		assertTrue(offEnv.isSilent)
		val weakEnv = DualMotorEnvelope.fromHapticPcm(pcm, intensityScale = 0.33f)
		assertTrue(weakEnv.leftAmplitude in 1 until pcmEnv.leftAmplitude)
	}

	@Test
	fun dualSenseIntensityState_mapsPs5LevelsToMultipliersAndNibbles() {
		val strong = DualSenseIntensityState(
			hapticLevel = DualSenseIntensityState.LEVEL_STRONG,
			triggerLevel = DualSenseIntensityState.LEVEL_STRONG
		)
		assertEquals(1.0f, strong.hapticMultiplier, 0.001f)
		assertFalse(strong.isTriggerSuppressed)
		assertEquals(0x00, strong.combinedIntensityByte)

		val mixed = DualSenseIntensityState(
			hapticLevel = DualSenseIntensityState.LEVEL_MEDIUM,
			triggerLevel = DualSenseIntensityState.LEVEL_WEAK
		)
		assertEquals(0.5f, mixed.hapticMultiplier, 0.001f)
		assertFalse(mixed.isTriggerSuppressed)
		assertEquals(0x92, mixed.combinedIntensityByte)

		val off = DualSenseIntensityState(
			hapticLevel = DualSenseIntensityState.LEVEL_OFF,
			triggerLevel = DualSenseIntensityState.LEVEL_OFF
		)
		assertEquals(0.0f, off.hapticMultiplier, 0.001f)
		assertTrue(off.isTriggerSuppressed)
		assertEquals(0xFF, off.combinedIntensityByte)
	}

	@Test
	fun gamepadHapticsAggregator_aggregatesWindowsAndSuppressesDuplicateSilence() {
		val agg = GamepadHapticsAggregator(
			windowFrames = 3,
			minIntervalMs = 30L,
			transientDeltaThreshold = 40,
			keepAliveDurationMs = 120L
		)
		val silent = DualMotorEnvelope(0, 0, 120L)

		// Silent packets while idle never emit vm.cancel()
		assertNull(agg.push(silent, 1000L))
		assertNull(agg.push(silent, 1010L))

		// Idle -> active emits immediately
		val first = agg.push(DualMotorEnvelope(60, 0, 120L), 1020L)
		assertNotNull(first)
		assertEquals(60, first!!.leftAmplitude)
		assertEquals(120L, first.durationMs)

		// Small changes within 30ms/3-frame window are aggregated; peak is preserved
		assertNull(agg.push(DualMotorEnvelope(65, 20, 120L), 1030L))
		assertNull(agg.push(DualMotorEnvelope(75, 10, 120L), 1040L))
		val flushed = agg.push(DualMotorEnvelope(50, 30, 120L), 1050L)
		assertNotNull(flushed)
		assertEquals(75, flushed!!.leftAmplitude)
		assertEquals(30, flushed.rightAmplitude)

		// Sharp transient (>= 40 delta) emits immediately without waiting for window end
		val transientOut = agg.push(DualMotorEnvelope(200, 30, 120L), 1060L)
		assertNotNull(transientOut)
		assertEquals(200, transientOut!!.leftAmplitude)

		// Transition back to idle emits a single silent stop after the window
		assertNull(agg.push(silent, 1070L))
		assertNull(agg.push(silent, 1080L))
		val stopOut = agg.push(silent, 1090L)
		assertNotNull(stopOut)
		assertTrue(stopOut!!.isSilent)

		// Further silent frames are suppressed
		assertNull(agg.push(silent, 1100L))

		// Reset clears state
		assertNotNull(agg.push(DualMotorEnvelope(90, 90, 120L), 1110L))
		agg.reset()
		assertNull(agg.push(silent, 1120L))
		// Immediate re-trigger works after reset (simulating session close -> resume reuse)
		val restarted = agg.push(DualMotorEnvelope(110, 80, 120L), 1130L)
		assertNotNull(restarted)
		assertEquals(110, restarted!!.leftAmplitude)
		assertEquals(80, restarted.rightAmplitude)
	}

	@Test
	fun dualSenseIntensityState_defaultsRestoreAfterResetAcrossSessions() {
		val offState = DualSenseIntensityState(
			hapticLevel = DualSenseIntensityState.LEVEL_OFF,
			triggerLevel = DualSenseIntensityState.LEVEL_OFF
		)
		assertEquals(0.0f, offState.hapticMultiplier, 0.001f)
		assertTrue(offState.isTriggerSuppressed)

		val defaultState = DualSenseIntensityState()
		assertEquals(1.0f, defaultState.hapticMultiplier, 0.001f)
		assertFalse(defaultState.isTriggerSuppressed)
		assertEquals(0x00, defaultState.combinedIntensityByte)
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

	@Test
	fun bluetoothTouchpad_identifiesControllerTouchpadAndExcludesTouchscreenMouseAndSticks() {
		// Captured SOURCE_TOUCHPAD from Bluetooth DualSense touchpad node
		assertTrue(
			ControllerTouchpadHelper.isControllerTouchpadMotion(
				eventSource = InputDevice.SOURCE_TOUCHPAD,
				vendorId = 0x054c,
				productId = 0x0ce6,
				deviceSources = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE,
				deviceName = "DualSense Wireless Controller Touchpad"
			)
		)

		// Uncaptured SOURCE_MOUSE fallback from Bluetooth DualSense / generic BT controller touchpad node
		assertTrue(
			ControllerTouchpadHelper.isControllerTouchpadMotion(
				eventSource = InputDevice.SOURCE_MOUSE,
				vendorId = 0x054c,
				productId = 0x0ce6,
				deviceSources = InputDevice.SOURCE_MOUSE,
				deviceName = "Wireless Controller Touchpad"
			)
		)
		assertTrue(
			ControllerTouchpadHelper.isControllerTouchpadMotion(
				eventSource = InputDevice.SOURCE_MOUSE,
				vendorId = 0,
				productId = 0,
				deviceSources = InputDevice.SOURCE_MOUSE,
				deviceName = "Wireless Controller Touchpad"
			)
		)

		// Phone touchscreen & stylus must NEVER be intercepted as controller touchpad
		assertFalse(
			ControllerTouchpadHelper.isControllerTouchpadMotion(
				eventSource = InputDevice.SOURCE_TOUCHSCREEN,
				vendorId = 0,
				productId = 0,
				deviceSources = InputDevice.SOURCE_TOUCHSCREEN,
				deviceName = "goodix_ts"
			)
		)
		assertFalse(
			ControllerTouchpadHelper.isControllerTouchpadMotion(
				eventSource = InputDevice.SOURCE_STYLUS,
				vendorId = 0x054c,
				productId = 0x0ce6,
				deviceSources = InputDevice.SOURCE_STYLUS,
				deviceName = "Stylus"
			)
		)

		// Regular external USB/BT optical mouse must remain a mouse, not a controller touchpad
		assertFalse(
			ControllerTouchpadHelper.isControllerTouchpadMotion(
				eventSource = InputDevice.SOURCE_MOUSE,
				vendorId = 0x046d,
				productId = 0xc077,
				deviceSources = InputDevice.SOURCE_MOUSE,
				deviceName = "Logitech USB Optical Mouse"
			)
		)

		// DualSense main gamepad joystick axes must stay on joystick path
		assertFalse(
			ControllerTouchpadHelper.isControllerTouchpadMotion(
				eventSource = InputDevice.SOURCE_JOYSTICK,
				vendorId = 0x054c,
				productId = 0x0ce6,
				deviceSources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK,
				deviceName = "DualSense Wireless Controller"
			)
		)
	}

	@Test
	fun bluetoothTouchpad_recognizesAllClickKeyEventsWithoutBreakingShareOrL3() {
		val gamepadSources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK
		val touchpadSources = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE

		// Standard AOSP KEYCODE_BUTTON_1 touchpad click
		assertTrue(
			ControllerTouchpadHelper.isTouchpadClickKeyEvent(
				keyCode = KeyEvent.KEYCODE_BUTTON_1,
				scanCode = 317,
				eventSource = InputDevice.SOURCE_GAMEPAD,
				vendorId = 0x054c,
				productId = 0x0ce6,
				deviceSources = gamepadSources,
				deviceName = "DualSense Wireless Controller"
			)
		)

		// Linux hid-playstation / hid-sony BTN_LEFT (scancode 272) on standalone touchpad node
		assertTrue(
			ControllerTouchpadHelper.isTouchpadClickKeyEvent(
				keyCode = KeyEvent.KEYCODE_DPAD_CENTER,
				scanCode = ControllerTouchpadHelper.SCAN_BTN_LEFT,
				eventSource = InputDevice.SOURCE_MOUSE,
				vendorId = 0x054c,
				productId = 0x0ce6,
				deviceSources = touchpadSources,
				deviceName = "DualSense Wireless Controller Touchpad"
			)
		)

		// Legacy Shield / Sony .kl mapping 0x13d (317) clickpad to BUTTON_SELECT
		assertTrue(
			ControllerTouchpadHelper.isTouchpadClickKeyEvent(
				keyCode = KeyEvent.KEYCODE_BUTTON_SELECT,
				scanCode = ControllerTouchpadHelper.SCAN_LEGACY_CLICKPAD,
				eventSource = InputDevice.SOURCE_GAMEPAD,
				vendorId = 0x054c,
				productId = 0x09cc,
				deviceSources = gamepadSources,
				deviceName = "Wireless Controller"
			)
		)

		// Real Share/Create button (BTN_SELECT = 314) on gamepad node must NOT be hijacked
		assertFalse(
			ControllerTouchpadHelper.isTouchpadClickKeyEvent(
				keyCode = KeyEvent.KEYCODE_BUTTON_SELECT,
				scanCode = 314,
				eventSource = InputDevice.SOURCE_GAMEPAD,
				vendorId = 0x054c,
				productId = 0x0ce6,
				deviceSources = gamepadSources,
				deviceName = "DualSense Wireless Controller"
			)
		)

		// Real L3 thumbstick press (BTN_THUMBL = 317 mapped to KEYCODE_BUTTON_THUMBL) must NOT be hijacked
		assertFalse(
			ControllerTouchpadHelper.isTouchpadClickKeyEvent(
				keyCode = KeyEvent.KEYCODE_BUTTON_THUMBL,
				scanCode = 317,
				eventSource = InputDevice.SOURCE_GAMEPAD,
				vendorId = 0x054c,
				productId = 0x0ce6,
				deviceSources = gamepadSources,
				deviceName = "DualSense Wireless Controller"
			)
		)
	}

	@Test
	fun bluetoothTouchpad_buttonAndMultiTouchLifecycleProducesButtonAndCoordinates() {
		val mapper = MultiTouchPadMapper(ps5Touchpad = true)

		// 1. Light finger touch down at center of DualSense hardware range (0..1919 x 0..1079)
		var pressed = ControllerTouchpadHelper.resolveTouchpadButtonState(
			actionMasked = MotionEvent.ACTION_DOWN,
			actionButton = 0,
			buttonState = 0,
			currentPressed = mapper.buttonPressed
		)
		mapper.setButtonPressed(pressed)
		val t0 = mapper.onAxisRangePointerDown(0, 960f, 540f, 0f, 1919f, 0f, 1079f)
		assertNotNull(t0)
		assertEquals(0U, mapper.state.buttons and ControllerState.BUTTON_TOUCHPAD)
		assertEquals(960.toUShort(), mapper.state.touches[0].x)
		assertEquals(540.toUShort(), mapper.state.touches[0].y)

		// 2. Physical clickpad press while finger is resting on pad (ACTION_BUTTON_PRESS + BUTTON_PRIMARY)
		pressed = ControllerTouchpadHelper.resolveTouchpadButtonState(
			actionMasked = MotionEvent.ACTION_BUTTON_PRESS,
			actionButton = MotionEvent.BUTTON_PRIMARY,
			buttonState = MotionEvent.BUTTON_PRIMARY,
			currentPressed = mapper.buttonPressed
		)
		assertTrue(mapper.setButtonPressed(pressed))
		assertEquals(ControllerState.BUTTON_TOUCHPAD, mapper.state.buttons and ControllerState.BUTTON_TOUCHPAD)
		assertEquals(1, mapper.activeTouchCount())

		// 3. Drag finger while holding click down (ACTION_MOVE with buttonState = BUTTON_PRIMARY)
		pressed = ControllerTouchpadHelper.resolveTouchpadButtonState(
			actionMasked = MotionEvent.ACTION_MOVE,
			actionButton = 0,
			buttonState = MotionEvent.BUTTON_PRIMARY,
			currentPressed = mapper.buttonPressed
		)
		mapper.setButtonPressed(pressed)
		assertTrue(mapper.onAxisRangePointerMove(0, 1400f, 700f, 0f, 1919f, 0f, 1079f, startIfAbsent = true))
		assertEquals(ControllerState.BUTTON_TOUCHPAD, mapper.state.buttons and ControllerState.BUTTON_TOUCHPAD)
		assertEquals(1400.toUShort(), mapper.state.touches[0].x)
		assertEquals(700.toUShort(), mapper.state.touches[0].y)

		// 4. Release physical click while finger stays on pad (ACTION_BUTTON_RELEASE)
		pressed = ControllerTouchpadHelper.resolveTouchpadButtonState(
			actionMasked = MotionEvent.ACTION_BUTTON_RELEASE,
			actionButton = MotionEvent.BUTTON_PRIMARY,
			buttonState = 0,
			currentPressed = mapper.buttonPressed
		)
		assertTrue(mapper.setButtonPressed(pressed))
		assertEquals(0U, mapper.state.buttons and ControllerState.BUTTON_TOUCHPAD)
		assertEquals(1, mapper.activeTouchCount())

		// 5. Lift finger (ACTION_UP)
		mapper.clearAll()
		assertEquals(0, mapper.activeTouchCount())
		assertTrue(mapper.state.touches[0].id < 0)

		// 6. Relative-mode OEM fallback swipe + idle auto-lift
		assertTrue(mapper.onRelativeSwipeDelta(40f, -20f, nowMs = 1000L))
		assertEquals(1, mapper.activeTouchCount())
		assertFalse(mapper.expireRelativeSwipeIfIdle(nowMs = 1050L, idleTimeoutMs = 120L))
		assertTrue(mapper.expireRelativeSwipeIfIdle(nowMs = 1130L, idleTimeoutMs = 120L))
		assertEquals(0, mapper.activeTouchCount())
	}

	@Test
	fun uncapturedTouchpadTapFilter_suppressesShortTapToClickWhilePromotingPhysicalHold() {
		val filter = UncapturedTouchpadTapFilter(holdThresholdMs = 45L)

		// Short Tap-to-Click pulse (< 45ms) in uncaptured SOURCE_MOUSE mode must NOT become BUTTON_TOUCHPAD
		filter.onPrimaryDown(nowMs = 1000L)
		assertTrue(filter.isPending)
		assertFalse(filter.isPressed)
		assertFalse(filter.evaluateHold(nowMs = 1030L))
		assertFalse(filter.isPressed)
		assertFalse(filter.onPrimaryUp())
		assertFalse(filter.isPending)
		assertFalse(filter.isPressed)

		// Real physical clickpad press held >= 45ms promotes to pressed and clears on release
		filter.onPrimaryDown(nowMs = 2000L)
		assertFalse(filter.evaluateHold(nowMs = 2040L))
		assertTrue(filter.evaluateHold(nowMs = 2045L))
		assertTrue(filter.isPressed)
		assertFalse(filter.isPending)
		assertTrue(filter.onPrimaryUp())
		assertFalse(filter.isPressed)
	}

	@Test
	fun multiTouchPadMapper_hoverTouchReportsCoordinatesWithoutClickAndAutoReleases() {
		val mapper = MultiTouchPadMapper(ps5Touchpad = true)

		assertTrue(mapper.onHoverTouchPoint(x = 959.5f, y = 539.5f, viewWidth = 1919f, viewHeight = 1079f, nowMs = 500L))
		assertEquals(1, mapper.activeTouchCount())
		assertEquals(0U, mapper.state.buttons and ControllerState.BUTTON_TOUCHPAD)
		assertEquals(960.toUShort(), mapper.state.touches[0].x)
		assertEquals(540.toUShort(), mapper.state.touches[0].y)

		assertFalse(mapper.expireHoverTouchIfIdle(nowMs = 580L, idleTimeoutMs = 120L))
		assertTrue(mapper.expireHoverTouchIfIdle(nowMs = 630L, idleTimeoutMs = 120L))
		assertEquals(0, mapper.activeTouchCount())
		assertTrue(mapper.state.touches[0].id < 0)
	}

	@Test
	fun capturedSourceTouchpad_pureTouchLeavesButtonTouchpadUnset() {
		val mapper = MultiTouchPadMapper(ps5Touchpad = true)

		// Native SOURCE_TOUCHPAD finger down/move/up without physical click (buttonState == 0)
		val downPressed = ControllerTouchpadHelper.resolveTouchpadButtonState(
			actionMasked = MotionEvent.ACTION_DOWN,
			actionButton = 0,
			buttonState = 0,
			currentPressed = mapper.buttonPressed
		)
		mapper.setButtonPressed(downPressed)
		assertNotNull(mapper.onAxisRangePointerDown(0, 320f, 240f, 0f, 1919f, 0f, 1079f))
		assertEquals(0U, mapper.state.buttons and ControllerState.BUTTON_TOUCHPAD)
		assertEquals(320.toUShort(), mapper.state.touches[0].x)
		assertEquals(240.toUShort(), mapper.state.touches[0].y)

		val movePressed = ControllerTouchpadHelper.resolveTouchpadButtonState(
			actionMasked = MotionEvent.ACTION_MOVE,
			actionButton = 0,
			buttonState = 0,
			currentPressed = mapper.buttonPressed
		)
		mapper.setButtonPressed(movePressed)
		assertTrue(mapper.onAxisRangePointerMove(0, 1280f, 640f, 0f, 1919f, 0f, 1079f, startIfAbsent = true))
		assertEquals(0U, mapper.state.buttons and ControllerState.BUTTON_TOUCHPAD)
		assertEquals(1280.toUShort(), mapper.state.touches[0].x)
		assertEquals(640.toUShort(), mapper.state.touches[0].y)

		mapper.clearAll()
		assertEquals(0, mapper.activeTouchCount())
		assertEquals(0U, mapper.state.buttons and ControllerState.BUTTON_TOUCHPAD)
	}

	@Test
	fun rollingPacketLossWindow_tracksPacketWeightedLossAndResets() {
		val window = RollingPacketLossWindow(windowMs = 5_000L)
		assertEquals(0.0, window.recordTotals(nowMs = 1_000L, totalReceived = 100L, totalLost = 0L), 0.0001)
		// +98 received, +2 lost => total window 200 packets, 2 lost => 1.0%
		assertEquals(1.0, window.recordTotals(nowMs = 2_000L, totalReceived = 198L, totalLost = 2L), 0.0001)
		// +200 received, +0 lost => total window 400 packets, 2 lost => 0.5%
		assertEquals(0.5, window.recordTotals(nowMs = 3_000L, totalReceived = 398L, totalLost = 2L), 0.0001)
		// Expire t=1_000 and t=2_000 samples (now=7_500 > 2_000 + 5_000)
		assertEquals(0.0, window.recordTotals(nowMs = 7_500L, totalReceived = 498L, totalLost = 2L), 0.0001)
		// Decreasing totals (session restart) resets cleanly
		assertEquals(10.0, window.recordTotals(nowMs = 8_000L, totalReceived = 9L, totalLost = 1L), 0.0001)
	}

	@Test
	fun dualSenseBt0x31_encodesHeaderPayloadAndCrc32() {
		val leftTriggerData = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A)
		val rightTriggerData = byteArrayOf(0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A)
		val usbReport = DualSenseHidProtocol.buildUsbOutputReport(
			rumbleLeft = 180,
			rumbleRight = 90,
			enableRumble = true,
			intensity = 0x60,
			leftTriggerType = 0x02,
			leftTriggerData = leftTriggerData,
			rightTriggerType = 0x06,
			rightTriggerData = rightTriggerData,
			ledRgb = Triple(0x20, 0x40, 0xFF),
			playerLights = 0x04
		)
		val btReport = DualSenseHidProtocol.buildBtOutputReport0x31(
			sequence = 5,
			rumbleLeft = 180,
			rumbleRight = 90,
			enableRumble = true,
			intensity = 0x60,
			leftTriggerType = 0x02,
			leftTriggerData = leftTriggerData,
			rightTriggerType = 0x06,
			rightTriggerData = rightTriggerData,
			ledRgb = Triple(0x20, 0x40, 0xFF),
			playerLights = 0x04
		)

		assertEquals(DualSenseHidProtocol.BT_OUTPUT_REPORT_SIZE, btReport.size)
		assertEquals(0x31.toByte(), btReport[0])
		assertEquals(((5 shl 4) or 0x02).toByte(), btReport[1])
		// Bytes [2..48] must match USB 0x02 payload bytes [1..47] verbatim
		for (i in 1 until DualSenseHidProtocol.USB_REPORT_SIZE) {
			assertEquals("Mismatch at payload offset $i", usbReport[i], btReport[i + 1])
		}
		// Padding bytes [49..73] are zero
		for (i in 49 until 74) {
			assertEquals(0.toByte(), btReport[i])
		}
		// CRC-32 bytes [74..77] are non-zero, deterministic, and change with sequence
		val crcBytes = btReport.copyOfRange(74, 78)
		assertTrue(crcBytes.any { it != 0.toByte() })
		val btReportSame = DualSenseHidProtocol.buildBtOutputReport0x31(
			sequence = 5,
			rumbleLeft = 180,
			rumbleRight = 90,
			enableRumble = true,
			intensity = 0x60,
			leftTriggerType = 0x02,
			leftTriggerData = leftTriggerData,
			rightTriggerType = 0x06,
			rightTriggerData = rightTriggerData,
			ledRgb = Triple(0x20, 0x40, 0xFF),
			playerLights = 0x04
		)
		assertTrue(btReport.contentEquals(btReportSame))
		val btReportNextSeq = DualSenseHidProtocol.buildBtOutputReport0x31(
			sequence = 6,
			rumbleLeft = 180,
			rumbleRight = 90,
			enableRumble = true,
			intensity = 0x60,
			leftTriggerType = 0x02,
			leftTriggerData = leftTriggerData,
			rightTriggerType = 0x06,
			rightTriggerData = rightTriggerData,
			ledRgb = Triple(0x20, 0x40, 0xFF),
			playerLights = 0x04
		)
		assertFalse(btReport.copyOfRange(74, 78).contentEquals(btReportNextSeq.copyOfRange(74, 78)))
	}

	@Test
	fun dualMotorEnvelope_alignsDesktopNormalGainAndDynamicRange() {
		assertEquals(1.0f, DualSenseUsbTransport.DEFAULT_HAPTICS_GAIN, 0.001f)
		// 50% constant PCM at default 1.0x gain should map close to 128 (desktop Normal)
		val halfScale = ShortArray(60) { idx -> if (idx % 2 == 0) 16384 else 0 }
		val env = DualMotorEnvelope.fromHapticPcm(halfScale, intensityScale = DualSenseUsbTransport.DEFAULT_HAPTICS_GAIN)
		assertTrue(env.leftAmplitude in 120..140)
		assertEquals(0, env.rightAmplitude)
	}

	@Test
	fun gamepadHapticsAggregator_watchdogResetsStuckVibratingState() {
		val agg = GamepadHapticsAggregator(
			windowFrames = 3,
			minIntervalMs = 30L,
			transientDeltaThreshold = 40,
			keepAliveDurationMs = 120L
		)
		assertFalse(agg.isActive)
		assertNull(agg.checkWatchdog(1000L))

		// Start vibrating at t=1000
		val first = agg.push(DualMotorEnvelope(120, 80, 120L), 1000L)
		assertNotNull(first)
		assertTrue(agg.isActive)

		// Before keepAliveDurationMs elapses, watchdog does nothing
		assertNull(agg.checkWatchdog(1100L))
		assertTrue(agg.isActive)

		// At t=1120 (>= 1000 + 120), watchdog emits silent stop and clears active flag
		val stop = agg.checkWatchdog(1120L)
		assertNotNull(stop)
		assertTrue(stop!!.isSilent)
		assertFalse(agg.isActive)

		// Second watchdog call is a no-op
		assertNull(agg.checkWatchdog(1200L))

		// Subsequent same-amplitude pulse re-triggers immediately (not swallowed by minIntervalMs)
		val retrigger = agg.push(DualMotorEnvelope(120, 80, 120L), 1130L)
		assertNotNull(retrigger)
		assertEquals(120, retrigger!!.leftAmplitude)
	}

	@Test
	fun gamepadHapticsAggregator_arbitrationSuppressesSilentCancelDuringLegacyRumble() {
		val silent = DualMotorEnvelope(0, 0, 10L)
		val active = DualMotorEnvelope(100, 50, 120L)

		// While classic RumbleEvent is active (until t=6000), silent haptics must NOT cancel it
		assertTrue(GamepadHapticsAggregator.shouldSuppressSilentHapticsCancel(silent, nowMs = 1500L, activeLegacyRumbleUntilMs = 6000L))
		// Non-silent haptics always passes through
		assertFalse(GamepadHapticsAggregator.shouldSuppressSilentHapticsCancel(active, nowMs = 1500L, activeLegacyRumbleUntilMs = 6000L))
		// Once classic RumbleEvent expires or is explicitly cleared (0L), silent haptics stops normally
		assertFalse(GamepadHapticsAggregator.shouldSuppressSilentHapticsCancel(silent, nowMs = 6000L, activeLegacyRumbleUntilMs = 6000L))
		assertFalse(GamepadHapticsAggregator.shouldSuppressSilentHapticsCancel(silent, nowMs = 1500L, activeLegacyRumbleUntilMs = 0L))
	}

	@Test
	fun dualSenseUsbInputParser_inPlaceMatchesAllocatingParser() {
		val report = ByteArray(64)
		report[0] = 0x01
		report[1] = 0xFF.toByte() // LX max
		report[2] = 0x00 // LY min
		report[3] = 0x80.toByte() // RX center
		report[4] = 0x80.toByte() // RY center
		report[5] = 0xAA.toByte() // L2
		report[6] = 0x55.toByte() // R2
		report[8] = 0x20.toByte() // Cross + dpad up (0)
		report[9] = 0x03.toByte() // L1 + R1
		report[10] = 0x02.toByte() // Touchpad button
		report[33] = 0x05.toByte() // touch 0 active, id=5
		report[34] = 0x64.toByte() // x low
		report[35] = 0x10.toByte() // y low=1, x high=0
		report[36] = 0x02.toByte() // y high=2 -> y = 1 | (2<<4) = 33
		report[37] = 0x80.toByte() // touch 1 inactive

		val allocated = DualSenseUsbInputParser.parseUsbInputReport(report)
		assertNotNull(allocated)

		val reused = ControllerState()
		assertTrue(DualSenseUsbInputParser.parseUsbInputReportInto(report, reused))
		assertEquals(allocated!!.buttons, reused.buttons)
		assertEquals(allocated.l2State, reused.l2State)
		assertEquals(allocated.r2State, reused.r2State)
		assertEquals(allocated.leftX, reused.leftX)
		assertEquals(allocated.leftY, reused.leftY)
		assertEquals(allocated.touches[0].id, reused.touches[0].id)
		assertEquals(allocated.touches[0].x, reused.touches[0].x)
		assertEquals(allocated.touches[0].y, reused.touches[0].y)
		assertEquals((-1).toByte(), reused.touches[1].id)
	}

	@Test
	fun dualSenseUsb0x02_buildUsbOutputReportIntoMatchesAllocatingBuilder() {
		val scratch = ByteArray(DualSenseHidProtocol.USB_REPORT_SIZE) { 0x7F }
		val leftData = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A)
		val rightData = byteArrayOf(0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A)
		DualSenseHidProtocol.buildUsbOutputReportInto(
			report = scratch,
			rumbleLeft = 180,
			rumbleRight = 90,
			enableRumble = true,
			intensity = 0x60,
			leftTriggerType = 0x02,
			leftTriggerData = leftData,
			rightTriggerType = 0x06,
			rightTriggerData = rightData,
			ledRgb = Triple(0x10, 0x20, 0x30),
			playerLights = 0x04,
			micMuteLed = true
		)
		val expected = DualSenseHidProtocol.buildUsbOutputReport(
			rumbleLeft = 180,
			rumbleRight = 90,
			enableRumble = true,
			intensity = 0x60,
			leftTriggerType = 0x02,
			leftTriggerData = leftData,
			rightTriggerType = 0x06,
			rightTriggerData = rightData,
			ledRgb = Triple(0x10, 0x20, 0x30),
			playerLights = 0x04,
			micMuteLed = true
		)
		assertTrue(expected.contentEquals(scratch))
	}

	@Test
	fun dpadTouchMapper_packedMatchesPairAndRespectsPs4VsPs5Bounds() {
		val ps5 = DPadTouchMapper(ps5Touchpad = true)
		assertEquals(-1, ps5.directionToPackedTouchPoint(0U))
		val pair5 = ps5.directionToTouchPoint(ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_DOWN)
		val packed5 = ps5.directionToPackedTouchPoint(ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_DOWN)
		assertNotNull(pair5)
		assertEquals(pair5!!.first, (packed5 ushr 16).toUShort())
		assertEquals(pair5.second, (packed5 and 0xFFFF).toUShort())

		val ps4 = DPadTouchMapper(ps5Touchpad = false)
		assertEquals(1920, ps4.maxX)
		assertEquals(942, ps4.maxY)
		val pair4 = ps4.directionToTouchPoint(ControllerState.BUTTON_DPAD_DOWN)
		assertNotNull(pair4)
		assertTrue(pair4!!.second.toInt() < 942)
	}

	@Test
	fun keyboardMouseMapper_resetClearsPressedKeysMouseButtonsAndStickDelta() {
		val mapper = KeyboardMouseMapper(mouseSensitivity = 20.0f)
		assertTrue(mapper.onKey(KeyEvent.KEYCODE_W, true))
		assertTrue(mapper.onKey(KeyEvent.KEYCODE_SPACE, true))
		mapper.onMouseButton(left = true, right = true, middle = true)
		mapper.onMouseMove(8f, -6f)

		mapper.reset()
		val cleared = mapper.buildControllerState()
		assertEquals(0U, cleared.buttons)
		assertEquals(0.toUByte(), cleared.l2State)
		assertEquals(0.toUByte(), cleared.r2State)
		assertEquals(0.toShort(), cleared.leftX)
		assertEquals(0.toShort(), cleared.leftY)
		assertEquals(0.toShort(), cleared.rightX)
		assertEquals(0.toShort(), cleared.rightY)
	}

	@Test
	fun ergonomicGeometry_analogTriggerSlideRange() {
		assertEquals(180.toUByte(), ErgonomicTouchGeometry.computeAnalogTriggerSlide(0f, 100f))
		assertEquals(255.toUByte(), ErgonomicTouchGeometry.computeAnalogTriggerSlide(150f, 100f))
		assertEquals(0.toUByte(), ErgonomicTouchGeometry.computeAnalogTriggerSlide(-150f, 100f))
		val halfDown = ErgonomicTouchGeometry.computeAnalogTriggerSlide(50f, 100f).toInt()
		assertTrue(halfDown in 215..220)
		val halfUp = ErgonomicTouchGeometry.computeAnalogTriggerSlide(-50f, 100f).toInt()
		assertTrue(halfUp in 88..92)
	}
}
