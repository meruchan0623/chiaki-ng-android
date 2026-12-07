// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.optimization

import android.view.KeyEvent
import android.view.Surface
import com.metallic.chiaki.controller.DualMotorEnvelope
import com.metallic.chiaki.controller.DualSenseHidProtocol
import com.metallic.chiaki.controller.ErgonomicTouchGeometry
import com.metallic.chiaki.controller.KeyboardMouseMapper
import com.metallic.chiaki.controller.SixAxisMapper
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.render.BuiltInVideoPresets
import com.metallic.chiaki.render.DynamicRefreshRateController
import com.metallic.chiaki.render.GlPresentationMetrics
import com.metallic.chiaki.render.RefreshRatePolicy
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.ShaderPrograms
import com.metallic.chiaki.render.SharpeningMode
import com.metallic.chiaki.runtime.RuntimeKnobs
import com.metallic.chiaki.runtime.RuntimeKnobsStore
import com.metallic.chiaki.runtime.RuntimeLogRing
import com.metallic.chiaki.session.StreamDiagnosticsTracker
import com.metallic.chiaki.ui.stream.StreamTelemetryFormatter
import com.metallic.chiaki.ui.stream.StreamTelemetryStats
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceAlignmentTest {

    @Test
    fun glPresentationMetrics_rollingStatsAndExpiry() {
        var nowUs = 1_000_000L
        val metrics = GlPresentationMetrics(clockUs = { nowUs })

        val empty = metrics.snapshot(nowUs)
        assertFalse(empty.recentFrames)
        assertEquals(-1.0, empty.arrivalFps, 0.001)
        assertEquals(-1.0, empty.localWaitMeanMs, 0.001)
        assertEquals(-1.0, empty.localWaitP95Ms, 0.001)
        assertEquals(-1.0, empty.avgSubmitMs, 0.001)

        // Feed 60 frames over 1s; overwrite 2 frames along the way
        for (i in 0 until 60) {
            nowUs += 16_667L
            metrics.onFrameReady(nowUs)
            if (i == 10 || i == 25) {
                // Simulate overwritten pending frame (new arrival before consume)
                nowUs += 5_000L
                metrics.onFrameReady(nowUs)
            }
            nowUs += if (i >= 54) 8_000L else 2_000L
            metrics.onFrameConsumed(nowUs)
            metrics.onFramePresented(420L)
        }

        val active = metrics.snapshot(nowUs)
        assertTrue(active.recentFrames)
        assertTrue("arrivalFps=${active.arrivalFps}", active.arrivalFps in 50.0..66.0)
        assertTrue("localWaitMeanMs=${active.localWaitMeanMs}", active.localWaitMeanMs > 1.5 && active.localWaitMeanMs < 5.0)
        assertTrue("localWaitP95Ms=${active.localWaitP95Ms}", active.localWaitP95Ms >= active.localWaitMeanMs)
        assertEquals(2L, active.overwrittenFrames)
        assertEquals(60L, active.presentedFrames)
        assertEquals(0.42, active.avgSubmitMs, 0.02)

        // Expire 2s rolling window
        nowUs += 2_500_000L
        val expired = metrics.snapshot(nowUs)
        assertFalse(expired.recentFrames)
        assertEquals(-1.0, expired.arrivalFps, 0.001)
        assertEquals(-1.0, expired.localWaitMeanMs, 0.001)
    }

    @Test
    fun streamTelemetryFormatter_honestUnavailableAndDetailedLines() {
        val unavailable = StreamTelemetryStats(
            rttMs = -1,
            packetLossPercent = -1.0,
            bitrateMbps = -1.0,
            measuredFps = -1.0,
            frameTimeMs = -1.0,
            effectiveContentFps = -1.0,
            resolutionHeight = 1080
        )
        assertEquals(
            listOf("00:00:00", "— fps", "—", "— ms", "— ms frm.", "—% loss", "1080P"),
            StreamTelemetryFormatter.buildLines(unavailable)
        )

        val rich = StreamTelemetryStats(
            elapsedSeconds = 75L,
            measuredFps = 60.0,
            effectiveContentFps = 30.0,
            bitrateMbps = 12.5,
            targetBitrateMbps = 15.0,
            rttMs = 14,
            inputSubmitMs = 1.2,
            frameTimeMs = 6.0,
            localFrameWaitMs = 3.5,
            packetLossPercent = 0.2,
            recentPipelineDropped = 4L,
            resolutionHeight = 1080
        )
        assertEquals(
            listOf(
                "00:01:15",
                "60 fps (≈ 30 fps)",
                "12.5 Mbps / 15.0 Mbps",
                "14 ms · in 1.2ms",
                "6 ms frm. · wait 3.5ms",
                "0.2% loss · drop 4",
                "1080P"
            ),
            StreamTelemetryFormatter.buildDetailedLines(rich)
        )
    }

    @Test
    fun streamDiagnosticsTracker_tracks60sPipelineDrops() {
        val tracker = StreamDiagnosticsTracker()
        val s1 = tracker.recordSample(1_000_000L, 12.0, 60.0, 15.0, 0.0, 1L, rttMs = 8.0, totalPipelineDropped = 2L)
        assertEquals(0L, s1.recentPipelineDropped)
        val s2 = tracker.recordSample(2_000_000L, 12.0, 60.0, 15.0, 0.0, 2L, rttMs = 10.0, totalPipelineDropped = 7L)
        assertEquals(5L, s2.recentPipelineDropped)
        val s3 = tracker.recordSample(65_000_000L, 12.0, 60.0, 15.0, 0.0, 2L, rttMs = 10.0, totalPipelineDropped = 9L)
        assertEquals(2L, s3.recentPipelineDropped)
    }

    @Test
    fun shaderPrograms_fsrVertexNeighborsColorBypassAndShadowCurve() {
        assertTrue(ShaderPrograms.VERTEX_SHADER_ES300.contains("vNeighborCardinal0"))
        assertTrue(ShaderPrograms.VERTEX_SHADER_ES300.contains("vNeighborCardinal1"))
        assertTrue(ShaderPrograms.FRAGMENT_SHADER_ES300.contains("applyFsr"))
        assertTrue(ShaderPrograms.FRAGMENT_SHADER_ES300.contains("fsrEasuTap"))
        assertTrue(ShaderPrograms.FRAGMENT_SHADER_ES300.contains("applyRcasFromTaps"))
        assertTrue(ShaderPrograms.FRAGMENT_SHADER_ES300.contains("applyRcas"))
        assertTrue(ShaderPrograms.FRAGMENT_SHADER_ES300.contains("uColorAdjustActive"))
        assertFalse(
            "samplerExternalOES must not use textureLodOffset",
            ShaderPrograms.FRAGMENT_SHADER_ES300.contains("textureLodOffset")
        )

        val cfg = ShaderConfig(shadowBoostPercent = 45, sharpeningMode = SharpeningMode.FSR)
        assertTrue(cfg.needsGlPipeline())
        val expected = cfg.computeShadowCurve()
        val actual = FloatArray(3)
        cfg.computeShadowCurveInto(actual)
        assertArrayEquals(expected, actual, 1e-6f)

        assertEquals(SharpeningMode.FSR.id, BuiltInVideoPresets.spatialFsrPreset.sharpeningModeId)
        assertEquals(5, BuiltInVideoPresets.all.size)
    }

    @Test
    fun dynamicRefreshRateController_negativeOneWarmupDoesNotDownshift() {
        val controller = DynamicRefreshRateController(listOf(30f, 60f, 90f, 120f))
        val d0 = controller.evaluate(
            nowMs = 0L,
            profileMaxFps = 60,
            completedFps = 60.0,
            effectiveContentFps = -1.0,
            hasDecodedFrames = true,
            policy = RefreshRatePolicy.BALANCED
        )
        assertEquals(120f, d0.targetHz, 0.01f)

        // Even 5s of -1.0 warmup must NOT drop refresh rate
        val dWarmup = controller.evaluate(
            nowMs = 5_000L,
            profileMaxFps = 60,
            completedFps = 60.0,
            effectiveContentFps = -1.0,
            hasDecodedFrames = true,
            policy = RefreshRatePolicy.BALANCED
        )
        assertEquals(120f, dWarmup.targetHz, 0.01f)
        assertFalse(dWarmup.shouldApply)

        // Real 30fps detected -> downshifts after dwell
        controller.evaluate(6_000L, 60, 60.0, 30.0, true, RefreshRatePolicy.BALANCED)
        val dDown = controller.evaluate(10_000L, 60, 60.0, 30.0, true, RefreshRatePolicy.BALANCED)
        assertEquals(30f, dDown.targetHz, 0.01f)
        assertTrue(dDown.shouldApply)

        // Low completedFps during -1.0 warmup must also never downshift
        val cLowWarmup = DynamicRefreshRateController(listOf(30f, 60f, 90f, 120f))
        cLowWarmup.evaluate(0L, 60, 20.0, -1.0, true, RefreshRatePolicy.BALANCED)
        val dLowWarmup = cLowWarmup.evaluate(5_000L, 60, 20.0, -1.0, true, RefreshRatePolicy.BALANCED)
        assertEquals(120f, dLowWarmup.targetHz, 0.01f)
        assertFalse(dLowWarmup.shouldApply)

        // 40fps recovery from 30Hz (static menu -> 40fps VRR gameplay)
        val c40Recover = DynamicRefreshRateController(listOf(30f, 60f, 90f, 120f))
        c40Recover.evaluate(0L, 60, 60.0, 0.0, true, RefreshRatePolicy.BALANCED)
        c40Recover.evaluate(4_000L, 60, 60.0, 0.0, true, RefreshRatePolicy.BALANCED)
        assertEquals(30f, c40Recover.currentTargetHz, 0.01f)
        c40Recover.evaluate(8_000L, 60, 40.0, 40.0, true, RefreshRatePolicy.BALANCED)
        val d40Up = c40Recover.evaluate(8_400L, 60, 40.0, 40.0, true, RefreshRatePolicy.BALANCED)
        assertEquals(120f, d40Up.targetHz, 0.01f)
        assertTrue(d40Up.shouldApply)

        // reset() restores target refresh rate to 0f
        var resetHz = -1f
        c40Recover.onTargetRefreshRateChanged = { resetHz = it }
        c40Recover.reset()
        assertEquals(0f, c40Recover.currentTargetHz, 0.01f)
        assertEquals(0f, resetHz, 0.01f)
    }

    @Test
    fun zeroAllocHotPaths_equivalenceAndBenchmark() {
        val rotations = intArrayOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270)
        val state = ControllerState()
        for (rot in rotations) {
            val (ax, ay, az) = SixAxisMapper.mapAccelerometer(1.23f, -4.56f, 9.12f, rot)
            SixAxisMapper.applyAccelerometerInto(state, 1.23f, -4.56f, 9.12f, rot)
            assertEquals(ax, state.accelX, 1e-6f)
            assertEquals(ay, state.accelY, 1e-6f)
            assertEquals(az, state.accelZ, 1e-6f)

            val (gx, gy, gz) = SixAxisMapper.mapGyroscope(-0.4f, 0.8f, -1.2f, rot)
            SixAxisMapper.applyGyroscopeInto(state, -0.4f, 0.8f, -1.2f, rot)
            assertEquals(gx, state.gyroX, 1e-6f)
            assertEquals(gy, state.gyroY, 1e-6f)
            assertEquals(gz, state.gyroZ, 1e-6f)
        }

        val kb = KeyboardMouseMapper(mouseSensitivity = 20f)
        kb.onKey(KeyEvent.KEYCODE_W, true)
        kb.onKey(KeyEvent.KEYCODE_SPACE, true)
        kb.onMouseButton(left = true, right = false, middle = true)
        kb.onMouseMove(-12.5f, 8.25f)
        assertTrue(kb.hasActiveMouseDelta())
        val expectedKb = kb.buildControllerState()
        val intoKb = ControllerState()
        kb.buildControllerStateInto(intoKb)
        assertEquals(expectedKb, intoKb)
        kb.decayMouseDelta()
        assertFalse(kb.hasActiveMouseDelta())

        val (sx, sy) = ErgonomicTouchGeometry.computeStickAxes(-42f, 28f, 80f)
        val packedStick = ErgonomicTouchGeometry.packStickAxes(-42f, 28f, 80f)
        assertEquals(sx, (packedStick shr 16).toShort())
        assertEquals(sy, packedStick.toShort())

        val (tx, ty) = ErgonomicTouchGeometry.mapTouchpadPoint(0.37f, 0.81f)
        val packedTp = ErgonomicTouchGeometry.packTouchpadPoint(0.37f, 0.81f)
        assertEquals(tx, (packedTp ushr 16).toUShort())
        assertEquals(ty, (packedTp and 0xFFFF).toUShort())

        // DualSense PCM bytes vs ShortArray + buildUsbOutputReportInto vs buildUsbOutputReport
        val pcmSamples = ShortArray(60) { idx ->
            if (idx % 2 == 0) ((idx * 500) % 24000).toShort() else (-(idx * 350) % 24000).toShort()
        }
        val pcmBytes = ByteArray(pcmSamples.size * 2)
        for (i in pcmSamples.indices) {
            val v = pcmSamples[i].toInt()
            pcmBytes[i * 2] = (v and 0xFF).toByte()
            pcmBytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        assertEquals(
            DualMotorEnvelope.fromHapticPcm(pcmSamples, 40L, 1.25f),
            DualMotorEnvelope.fromHapticPcmBytes(pcmBytes, 40L, 1.25f)
        )

        val expectedReport = DualSenseHidProtocol.buildUsbOutputReport(
            rumbleLeft = 180,
            rumbleRight = 95,
            enableRumble = true,
            isDualSenseEdge = false,
            intensity = 0x55
        )
        val scratchReport = ByteArray(DualSenseHidProtocol.USB_REPORT_SIZE) { 0x7F }
        DualSenseHidProtocol.buildUsbOutputReportInto(
            report = scratchReport,
            rumbleLeft = 180,
            rumbleRight = 95,
            enableRumble = true,
            isDualSenseEdge = false,
            intensity = 0x55
        )
        assertArrayEquals(expectedReport, scratchReport)

        // JVM microbenchmark
        val t0 = System.nanoTime()
        var sink = 0
        for (i in 0 until 50_000) {
            SixAxisMapper.applyAccelerometerInto(state, 1.1f, 2.2f, 9.8f, Surface.ROTATION_90)
            DualSenseHidProtocol.buildUsbOutputReportInto(scratchReport, rumbleLeft = i and 0xFF, rumbleRight = 64, enableRumble = true)
            sink += scratchReport[4].toInt()
        }
        val nsPerIter = (System.nanoTime() - t0).toDouble() / 50_000.0
        println("JVM_BENCH zero_alloc_imu_and_usb_report: ${nsPerIter} ns/iter (sink=$sink)")
        assertTrue(nsPerIter < 100_000.0)
    }

    @Test
    fun runtimeLogRing_andAtomicKnobsBatch() {
        var nowMs = 10_000L
        val ring = RuntimeLogRing(maxEntries = 6, maxBytes = 4096, clockMs = { nowMs })

        val s1 = ring.append(
            "I",
            "Auth",
            "regist_key=ABCDEF0123456789ABCDEF0123456789 morning=c2VjcmV0dG9rZW5mb3J0ZXN0aW5n== pin=1234 Bearer mytok123456 account_id=acc99"
        )
        val q1 = ring.query(sinceCursor = 0L, limit = 10)
        assertEquals(1, q1.entries.size)
        val msg = q1.entries[0].message
        assertFalse("Secret leaked in: $msg", msg.contains("ABCDEF0123456789"))
        assertFalse("morning leaked in: $msg", msg.contains("c2VjcmV0"))
        assertFalse("pin leaked in: $msg", msg.contains("1234"))
        assertFalse("Bearer token leaked in: $msg", msg.contains("mytok123456"))
        assertFalse("account_id leaked in: $msg", msg.contains("acc99"))
        assertEquals(s1, q1.cursor)

        // Trigger eviction and gap detection
        for (i in 1..8) {
            nowMs += 100L
            ring.append("I", "Stream", "frame event $i")
        }
        val qGap = ring.query(sinceCursor = s1, limit = 3)
        assertTrue(qGap.gap)
        assertTrue(qGap.truncated)
        assertEquals(3, qGap.entries.size)
        assertEquals(3L, qGap.droppedCount)

        // Marker slug validation
        assertTrue(ring.mark("scene_1.boss-fight").isSuccess)
        assertTrue(ring.mark("bad slug!").isFailure)

        // Timed diagnostics lease clamped 0..120s
        assertEquals(120, ring.setDiagnosticsDuration(999, nowMs))
        assertTrue(ring.isDiagnosticsActive(nowMs))
        assertEquals(120, ring.remainingDiagnosticsSeconds(nowMs))
        nowMs += 121_000L
        assertFalse(ring.isDiagnosticsActive(nowMs))
        assertEquals(0, ring.remainingDiagnosticsSeconds(nowMs))

        // Atomic batch validation rolls back on any bad key/value
        val base = RuntimeKnobs()
        val ok = RuntimeKnobsStore.applyBatchUpdates(
            base,
            mapOf("reorder_timeout_us" to 4500, "refresh_rate_policy" to "balanced", "fec_early_flush" to false)
        ).getOrThrow()
        assertEquals(4500, ok.reorderTimeoutUs)
        assertEquals("balanced", ok.refreshRatePolicy)
        assertFalse(ok.fecEarlyFlush)

        assertTrue(
            RuntimeKnobsStore.applyBatchUpdates(
                base,
                mapOf("reorder_timeout_us" to 4500, "refresh_rate_policy" to "not_valid_enum")
            ).isFailure
        )
        assertTrue(
            RuntimeKnobsStore.applyBatchUpdates(
                base,
                mapOf("fec_early_flush" to "maybe")
            ).isFailure
        )
    }
}
