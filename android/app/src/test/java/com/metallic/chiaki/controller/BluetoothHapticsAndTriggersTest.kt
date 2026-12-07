// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class BluetoothHapticsAndTriggersTest {

	@Test
	fun hapticsPcmRingQueue_preservesBurstOrderAndDropsOldestOnOverflow() {
		val queue = HapticsPcmRingQueue(capacity = 4, maxFrameBytes = 120)
		val outBuf = ByteArray(120)
		val outScale = FloatArray(1)

		for (i in 1..6) {
			val frame = ByteArray(120) { i.toByte() }
			assertTrue(queue.push(frame, i * 0.25f))
		}
		assertEquals(2L, queue.overflowDroppedFrames)
		assertEquals(4, queue.size())

		// Oldest two (1, 2) were evicted; remaining frames are 3, 4, 5, 6
		for (expected in 3..6) {
			val len = queue.pollInto(outBuf, outScale)
			assertEquals(120, len)
			assertEquals(expected.toByte(), outBuf[0])
			assertEquals(expected * 0.25f, outScale[0], 0.001f)
		}
		assertEquals(-1, queue.pollInto(outBuf, outScale))
	}

	@Test
	fun hapticBandAnalyzer_separatesBassAndHighFrequencyAcrossChannelsAndLiftsSubtleDetail() {
		val analyzer = DualSenseHapticBandAnalyzer()

		// 1. Noise / silence stays silent
		val noise = ShortArray(60) { 15 }
		val noiseEnv = analyzer.analyzePcmSamples(noise, intensityScale = 1.0f)
		assertTrue(noiseEnv.isSilent)

		// 2. Low-frequency 60 Hz rumble @ 3000 Hz drives heavy motor (leftAmplitude) stronger than detail
		analyzer.reset()
		val bass = ShortArray(120)
		for (i in 0 until 60) {
			val s = (sin(2.0 * PI * 60.0 * i / 3000.0) * 20000.0).roundToInt().toShort()
			bass[i * 2] = s
			bass[i * 2 + 1] = s
		}
		val bassEnv = analyzer.analyzePcmSamples(bass, intensityScale = 1.0f)
		assertTrue(bassEnv.leftAmplitude > 80)
		assertTrue(bassEnv.leftAmplitude > bassEnv.rightAmplitude)

		// 3. Left-only high-frequency 600 Hz transient still excites detail motor (rightAmplitude > 0)
		analyzer.reset()
		val leftHigh = ShortArray(60)
		for (i in 0 until 30) {
			val s = (sin(2.0 * PI * 600.0 * i / 3000.0) * 18000.0).roundToInt().toShort()
			leftHigh[i * 2] = s
			leftHigh[i * 2 + 1] = 0
		}
		val highEnv = analyzer.analyzePcmSamples(leftHigh, intensityScale = 1.0f)
		assertTrue("High-frequency transient on left channel should drive detail motor", highEnv.rightAmplitude >= 50)

		// 4. Subtle texture (~1200 peak) lifts above motor stiction deadband (>= 15)
		analyzer.reset()
		val subtle = ShortArray(60) { idx -> if (idx % 4 == 0) 1200 else 0 }
		val subtleEnv = analyzer.analyzePcmSamples(subtle, intensityScale = 1.0f)
		assertTrue(subtleEnv.rightAmplitude >= 15)
	}

	@Test
	fun bluetoothWaveformBatcher_preservesSubframesAndStopsCleanlyOnSilence() {
		val batcher = BluetoothWaveformBatcher(
			stepDurationMs = 10L,
			minDispatchIntervalMs = 20L,
			maxBatchSteps = 4,
			transientDeltaThreshold = 32,
			sustainTailMs = 90L
		)

		// Idle silence never dispatches
		batcher.pushStep(0, 0)
		assertNull(batcher.flushIfReady(1000L))

		// First non-zero pulse fires immediately (0 ms delay) with sustain tail
		batcher.pushStep(80, 140)
		val first = batcher.flushIfReady(1010L) as? BluetoothWaveformCommand.Waveform
		assertNotNull(first)
		assertFalse(first!!.endsWithSilence)
		assertEquals(12L + 90L, first.timings[0])
		assertEquals(80, first.heavyAmplitudes[0])
		assertEquals(140, first.detailAmplitudes[0])

		// Transition back to silence produces Cancel
		batcher.pushStep(0, 0)
		val cancel = batcher.flushIfReady(1040L, force = true)
		assertTrue(cancel is BluetoothWaveformCommand.Cancel)
		assertFalse(batcher.isActive)

		// Batch containing [sharp tap, silence] ends cleanly with NO sustain tail overhang
		batcher.pushStep(150, 220)
		batcher.pushStep(0, 0)
		val crispTap = batcher.flushIfReady(1100L) as? BluetoothWaveformCommand.Waveform
		assertNotNull(crispTap)
		assertTrue(crispTap!!.endsWithSilence)
		assertEquals(12L, crispTap.timings.single())
		assertFalse(batcher.isActive)

		// Multi-step textured batch preserves distinct steps in order
		batcher.pushStep(60, 100)
		batcher.pushStep(180, 240)
		batcher.pushStep(90, 130)
		val multi = batcher.flushIfReady(1140L) as? BluetoothWaveformCommand.Waveform
		assertNotNull(multi)
		assertEquals(3, multi!!.timings.size)
		assertEquals(10L, multi.timings[0])
		assertEquals(10L, multi.timings[1])
		assertEquals(10L + 90L, multi.timings[2])
		assertEquals(60, multi.heavyAmplitudes[0])
		assertEquals(180, multi.heavyAmplitudes[1])
		assertEquals(90, multi.heavyAmplitudes[2])
	}

	@Test
	fun bluetoothTriggerSynthesizer_emitsWeaponDetentAutoFireAndDampedFeedback() {
		val synth = BluetoothTriggerHapticsSynthesizer()
		val zeroData = ByteArray(10)

		// 1. Clear effect emits silence
		synth.updateEffects(0x05, zeroData, 0x05, zeroData)
		assertFalse(synth.hasActiveEffect())
		assertTrue(synth.synthesize(200U, 200U, 1000L, 1.0f).isSilent)

		// 2. Official Weapon mode (0x25) on R2: zones 3..6 active, strength 6
		val weaponData = ByteArray(10)
		val mask = (1 shl 3) or (1 shl 4) or (1 shl 5) or (1 shl 6)
		weaponData[0] = (mask and 0xFF).toByte()
		weaponData[1] = ((mask ushr 8) and 0x03).toByte()
		weaponData[2] = 0x06
		synth.updateEffects(0x05, zeroData, 0x25, weaponData)
		assertTrue(synth.hasActiveEffect())

		// Pre-wall slack -> silent
		assertTrue(synth.synthesize(0U, 40U, 1010L, 1.0f).isSilent)
		// Pulling into resistance zone -> moderate tension feedback
		val pull = synth.synthesize(0U, 110U, 1020L, 1.0f)
		assertTrue(pull.rightAmplitude > 0)
		// Crossing break point (>= ~178) -> crisp high-detail detent snap pulse
		val snap = synth.synthesize(0U, 190U, 1030L, 1.0f)
		assertTrue("Crossing weapon detent should fire crisp pulse", snap.rightAmplitude >= 180)
		// Holding past break point after pulse expires -> silent (no constant buzz)
		assertTrue(synth.synthesize(0U, 220U, 1070L, 1.0f).isSilent)
		// Release back below hysteresis threshold -> re-arms detent for next shot
		assertTrue(synth.synthesize(0U, 30U, 1100L, 1.0f).isSilent)
		synth.synthesize(0U, 110U, 1110L, 1.0f)
		val secondSnap = synth.synthesize(0U, 195U, 1120L, 1.0f)
		assertTrue(secondSnap.rightAmplitude >= 180)

		// 3. Official Vibration / Auto-gun mode (0x26): zones 2..9 active, amp=7, freq=25 Hz
		val vibData = ByteArray(10)
		val vibMask = 0x03FC // bits 2..9
		vibData[0] = (vibMask and 0xFF).toByte()
		vibData[1] = ((vibMask ushr 8) and 0x03).toByte()
		// Pack force=7 (0b111) into zones 2..9 (bits 6..29)
		val packedForces = (2..9).fold(0) { acc, z -> acc or (7 shl (z * 3)) }
		vibData[2] = (packedForces and 0xFF).toByte()
		vibData[3] = ((packedForces ushr 8) and 0xFF).toByte()
		vibData[4] = ((packedForces ushr 16) and 0xFF).toByte()
		vibData[5] = ((packedForces ushr 24) and 0xFF).toByte()
		vibData[8] = 25
		synth.updateEffects(0x05, zeroData, 0x26, vibData)
		assertTrue(synth.isVibrationLoopActive(0U, 160U))
		var peakVib = 0
		for (t in 0L..100L step 10L) {
			val env = synth.synthesize(0U, 160U, 2000L + t, 1.0f)
			peakVib = maxOf(peakVib, env.rightAmplitude)
		}
		assertTrue("Auto-fire trigger vibration should produce strong pulses", peakVib >= 140)
		// Releasing trigger stops oscillation immediately
		assertFalse(synth.isVibrationLoopActive(0U, 0U))
		assertTrue(synth.synthesize(0U, 0U, 2120L, 1.0f).isSilent)

		// 4. Simple Feedback (0x01) damps out when held stationary > 120ms (no annoying static buzz)
		val fbData = ByteArray(10)
		fbData[0] = 50
		fbData[1] = 200.toByte()
		synth.updateEffects(0x01, fbData, 0x05, zeroData)
		val moving = synth.synthesize(140U, 0U, 3000L, 1.0f)
		assertTrue(moving.rightAmplitude > 0)
		val staticHeld = synth.synthesize(140U, 0U, 3200L, 1.0f)
		assertTrue(staticHeld.isSilent)

		// 5. Trigger intensity scale 0.0 suppresses output completely
		assertTrue(synth.synthesize(180U, 0U, 3220L, 0.0f).isSilent)
	}
}
