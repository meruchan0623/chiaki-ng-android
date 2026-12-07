// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.optimization

import com.metallic.chiaki.common.ConsoleAggregator
import com.metallic.chiaki.common.ConsoleChannelState
import com.metallic.chiaki.common.ConsoleMetadata
import com.metallic.chiaki.common.ConsoleQualityPreset
import com.metallic.chiaki.common.MacAddress
import com.metallic.chiaki.common.ManualHost
import com.metallic.chiaki.common.PsnCloudHostRecord
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.controller.DualSenseUsbInputParser
import com.metallic.chiaki.controller.ErgonomicTouchGeometry
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.lib.Target
import com.metallic.chiaki.render.DynamicRefreshRateController
import com.metallic.chiaki.render.RefreshRatePolicy
import com.metallic.chiaki.render.ScaleMode
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.SharpeningMode
import com.metallic.chiaki.runtime.RuntimeControlServer
import com.metallic.chiaki.runtime.RuntimeKnobs
import com.metallic.chiaki.runtime.RuntimeKnobsStore
import com.metallic.chiaki.ui.stream.ConnectionErrorClassifier
import com.metallic.chiaki.ui.stream.StreamTelemetryFormatter
import com.metallic.chiaki.ui.stream.StreamTelemetryStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadmapOptimizationTest {

    @Test
    fun runtimeKnobs_applyKnobUpdateClampsAndValidates() {
        val base = RuntimeKnobs()

        val r1 = RuntimeKnobsStore.applyKnobUpdate(base, "reorder_timeout_us", "-500").getOrThrow()
        assertEquals(0, r1.reorderTimeoutUs)

        val r2 = RuntimeKnobsStore.applyKnobUpdate(base, "reorder_timeout_us", "99999").getOrThrow()
        assertEquals(16000, r2.reorderTimeoutUs)

        val r3 = RuntimeKnobsStore.applyKnobUpdate(base, "audio_prefill_frames", "0").getOrThrow()
        assertEquals(1, r3.audioPrefillFrames)

        val r4 = RuntimeKnobsStore.applyKnobUpdate(base, "audio_prefill_frames", "9").getOrThrow()
        assertEquals(4, r4.audioPrefillFrames)

        val r5 = RuntimeKnobsStore.applyKnobUpdate(base, "low_latency_mode", "standard").getOrThrow()
        assertEquals("standard", r5.lowLatencyMode)
        assertEquals(1, r5.lowLatencyModeInt())

        val r6 = RuntimeKnobsStore.applyKnobUpdate(base, "fec_early_flush", "false").getOrThrow()
        assertFalse(r6.fecEarlyFlush)

        val r7 = RuntimeKnobsStore.applyKnobUpdate(base, "oboe_sharing_mode", "shared").getOrThrow()
        assertEquals("shared", r7.oboeSharingMode)
        assertEquals(1, r7.oboeSharingModeInt())

        val r8 = RuntimeKnobsStore.applyKnobUpdate(base, "background_mode", "keepalive_60s").getOrThrow()
        assertEquals("keepalive_60s", r8.backgroundMode)

        val r9 = RuntimeKnobsStore.applyKnobUpdate(base, "refresh_rate_policy", "balanced").getOrThrow()
        assertEquals("balanced", r9.refreshRatePolicy)
        assertEquals("balanced", r9.toMap()["refresh_rate_policy"])

        val r10 = RuntimeKnobsStore.applyKnobUpdate(base, "refresh_rate_policy", "low_latency_120hz").getOrThrow()
        assertEquals("low_latency_120hz", r10.refreshRatePolicy)

        val r11 = RuntimeKnobsStore.applyKnobUpdate(base, "refresh_rate_policy", "invalid_policy").getOrThrow()
        assertEquals("low_latency_120hz", r11.refreshRatePolicy)

        assertTrue(RuntimeKnobsStore.applyKnobUpdate(base, "reorder_timeout_us", "not_a_number").isFailure)
        assertTrue(RuntimeKnobsStore.applyKnobUpdate(base, "unknown_key", "1").isFailure)
    }

    @Test
    fun dynamicRefreshRateController_policiesDwellCooldownAndHotSwitch() {
        val rates = listOf(60f, 72f, 90f, 120f)

        // 60fps maps to 60Hz (ADAPTIVE_THROTTLE) vs 120Hz (BALANCED / LOW_LATENCY_120HZ)
        val cAdaptive = DynamicRefreshRateController(rates)
        assertEquals(60f, cAdaptive.computeInitialTargetHz(60, RefreshRatePolicy.ADAPTIVE_THROTTLE), 0.01f)
        val initAdaptive = cAdaptive.evaluate(0L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertEquals(60f, initAdaptive.targetHz, 0.01f)
        assertTrue(initAdaptive.shouldApply)

        val cBalanced = DynamicRefreshRateController(rates)
        assertEquals(120f, cBalanced.computeInitialTargetHz(60, RefreshRatePolicy.BALANCED), 0.01f)
        assertEquals(120f, cBalanced.computeInitialTargetHz(60, RefreshRatePolicy.LOW_LATENCY_120HZ), 0.01f)
        val initBalanced = cBalanced.evaluate(0L, 60, 60.0, 60.0, true, RefreshRatePolicy.BALANCED)
        assertEquals(120f, initBalanced.targetHz, 0.01f)

        // 30fps stays at high Hz at 2000ms and drops to 30f after 3500ms
        val at100 = cAdaptive.evaluate(100L, 60, 60.0, 30.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertEquals(60f, at100.targetHz, 0.01f)
        assertFalse(at100.shouldApply)

        val at2100 = cAdaptive.evaluate(2100L, 60, 60.0, 30.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertEquals(60f, at2100.targetHz, 0.01f)
        assertFalse(at2100.shouldApply)

        val at3600 = cAdaptive.evaluate(3600L, 60, 60.0, 30.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertEquals(30f, at3600.targetHz, 0.01f)
        assertTrue(at3600.shouldApply)
        assertEquals(1, at3600.switchCount)

        // Static (completedFps=60.0, effectiveContentFps=0.0) in BALANCED stays at 120f at 2000ms and drops to 30f after 3500ms
        cBalanced.evaluate(100L, 60, 60.0, 0.0, true, RefreshRatePolicy.BALANCED)
        val staticAt2100 = cBalanced.evaluate(2100L, 60, 60.0, 0.0, true, RefreshRatePolicy.BALANCED)
        assertEquals(120f, staticAt2100.targetHz, 0.01f)
        assertFalse(staticAt2100.shouldApply)
        val staticAt3600 = cBalanced.evaluate(3600L, 60, 60.0, 0.0, true, RefreshRatePolicy.BALANCED)
        assertEquals(30f, staticAt3600.targetHz, 0.01f)
        assertTrue(staticAt3600.shouldApply)

        // 3000ms cooldown suppresses immediate ping-pong after drop at 3600ms, then 30->60 upgrades after 1000ms dwell
        cAdaptive.evaluate(3700L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        val duringCooldown = cAdaptive.evaluate(4700L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertEquals(30f, duringCooldown.targetHz, 0.01f)
        assertFalse(duringCooldown.shouldApply)

        val afterCooldown = cAdaptive.evaluate(6600L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertEquals(60f, afterCooldown.targetHz, 0.01f)
        assertTrue(afterCooldown.shouldApply)
        assertEquals(2, afterCooldown.switchCount)

        // Fresh upgrade dwell check: 30fps -> 60fps upgrades after default 300ms (once cooldown satisfied)
        val cUpgrade = DynamicRefreshRateController(rates)
        cUpgrade.evaluate(0L, 30, 30.0, 30.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertEquals(30f, cUpgrade.currentTargetHz, 0.01f)
        val upStart = cUpgrade.evaluate(4000L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertFalse(upStart.shouldApply)
        val upAt200 = cUpgrade.evaluate(4200L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertFalse(upAt200.shouldApply)
        val upAt300 = cUpgrade.evaluate(4300L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertTrue(upAt300.shouldApply)
        assertEquals(60f, upAt300.targetHz, 0.01f)

        // Explicit custom upgradeStableMs=1000L still honors 1000ms dwell
        val cUpgradeCustom = DynamicRefreshRateController(rates, upgradeStableMs = 1000L)
        cUpgradeCustom.evaluate(0L, 30, 30.0, 30.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertFalse(cUpgradeCustom.evaluate(4000L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE).shouldApply)
        assertFalse(cUpgradeCustom.evaluate(4900L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE).shouldApply)
        val customUpAt1000 = cUpgradeCustom.evaluate(5000L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertTrue(customUpAt1000.shouldApply)
        assertEquals(60f, customUpAt1000.targetHz, 0.01f)

        // 40fps maps to 120f on [60f, 72f, 90f, 120f] in BALANCED and 60f in ADAPTIVE_THROTTLE
        val c40Balanced = DynamicRefreshRateController(rates)
        val d40Balanced = c40Balanced.evaluate(0L, 60, 40.0, 40.0, true, RefreshRatePolicy.BALANCED)
        assertEquals(120f, d40Balanced.targetHz, 0.01f)

        val c40Adaptive = DynamicRefreshRateController(rates)
        val d40Adaptive = c40Adaptive.evaluate(0L, 60, 40.0, 40.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        assertEquals(60f, d40Adaptive.targetHz, 0.01f)

        // Policy hot-switch applies immediately (bypasses cooldown & dwell)
        val cHot = DynamicRefreshRateController(rates)
        cHot.evaluate(0L, 60, 60.0, 60.0, true, RefreshRatePolicy.ADAPTIVE_THROTTLE)
        val hotToBalanced = cHot.evaluate(200L, 60, 60.0, 60.0, true, RefreshRatePolicy.BALANCED)
        assertTrue(hotToBalanced.shouldApply)
        assertEquals(120f, hotToBalanced.targetHz, 0.01f)
        assertTrue(hotToBalanced.seamlessOnly)
        assertEquals(1, hotToBalanced.switchCount)

        val hotToLowLatency = cHot.evaluate(400L, 60, 30.0, 30.0, true, RefreshRatePolicy.LOW_LATENCY_120HZ)
        assertFalse(hotToLowLatency.shouldApply)
        assertEquals(120f, hotToLowLatency.targetHz, 0.01f)
    }

    @Test
    fun shaderConfig_keepsZeroCopyForDefaultScaleModes() {
        assertFalse(ShaderConfig(scaleMode = ScaleMode.FIT).needsGlPipeline())
        assertFalse(ShaderConfig(scaleMode = ScaleMode.ZOOM_TO_FILL).needsGlPipeline())
        assertFalse(ShaderConfig(scaleMode = ScaleMode.STRETCH).needsGlPipeline())
        assertFalse(ShaderConfig(scaleMode = ScaleMode.ZOOM_TO_FILL, hdrOutput = true).needsGlPipeline())

        assertTrue(ShaderConfig(scaleMode = ScaleMode.FIT, forceGlPipeline = true).needsGlPipeline())
        assertTrue(ShaderConfig(shadowBoostPercent = 25).needsGlPipeline())
        assertTrue(ShaderConfig(sharpeningMode = SharpeningMode.CAS, sharpeningStrength = 0.4f).needsGlPipeline())
        assertTrue(ShaderConfig(customZoom = 1.25f).needsGlPipeline())
        assertTrue(ShaderConfig(debandingEnabled = true).needsGlPipeline())
    }

    @Test
    fun consoleAggregator_dedupsFourSourcesAndPreservesOfflineMemory() {
        val mac = MacAddress("11:22:33:44:55:66")
        val reg = RegisteredHost(
            id = 1L,
            target = Target.PS5_1,
            apSsid = null,
            apBssid = null,
            apKey = null,
            apName = null,
            serverMac = mac,
            serverNickname = "PS5-LivingRoom",
            rpRegistKey = ByteArray(16) { 0x31 },
            rpKeyType = 0,
            rpKey = ByteArray(16) { 0x42 }
        )
        val manualSame = ManualHost(id = 10L, host = "192.168.5.43", registeredHost = 1L)
        val manualUnpaired = ManualHost(id = 11L, host = "192.168.5.88", registeredHost = null)
        val discoveredStandby = DiscoveryHost(
            state = DiscoveryHost.State.STANDBY,
            hostRequestPort = 9302U,
            hostAddr = "192.168.5.43",
            systemVersion = "10000000",
            deviceDiscoveryProtocolVersion = "00030010",
            hostName = "PS5-LivingRoom",
            hostType = "PS5",
            hostId = "112233445566",
            runningAppTitleid = null,
            runningAppName = null
        )
        val cloudSame = PsnCloudHostRecord(duid = "CLOUD_DUID_01", name = "PS5-LivingRoom", isPs5 = true)
        val cloudOther = PsnCloudHostRecord(duid = "CLOUD_DUID_02", name = "PS5-Office", isPs5 = true)
        val macKey = mac.toString().lowercase()
        val metadataMap = mapOf(
            macKey to ConsoleMetadata(
                key = macKey,
                lastKnownIp = "192.168.5.43",
                customAlias = "客厅主力 PS5",
                qualityPreset = ConsoleQualityPreset.HDR_NATIVE.id
            )
        )

        // When discovered on LAN, should merge discovered + registered + manual + matching cloud into ONE card
        val onlineList = ConsoleAggregator.merge(
            manualHosts = listOf(manualSame, manualUnpaired),
            registeredHosts = listOf(reg),
            discoveredHosts = listOf(discoveredStandby),
            cloudHosts = listOf(cloudSame, cloudOther),
            metadataMap = metadataMap
        )
        assertEquals(3, onlineList.size)
        val livingRoom = onlineList.first { it.uniqueKey == macKey }
        assertEquals("客厅主力 PS5", livingRoom.name)
        assertEquals("192.168.5.43", livingRoom.host)
        assertEquals(ConsoleChannelState.LAN_STANDBY, livingRoom.channelState)
        assertEquals("CLOUD_DUID_01", livingRoom.effectiveCloudDuid)
        assertEquals(ConsoleQualityPreset.HDR_NATIVE, livingRoom.qualityPreset)

        // When discovery finds nothing, registered host stays visible with remembered IP (never disappears!)
        val offlineList = ConsoleAggregator.merge(
            manualHosts = emptyList(),
            registeredHosts = listOf(reg),
            discoveredHosts = emptyList(),
            cloudHosts = emptyList(),
            metadataMap = metadataMap
        )
        assertEquals(1, offlineList.size)
        assertEquals(ConsoleChannelState.OFFLINE_MEMORY, offlineList[0].channelState)
        assertEquals("192.168.5.43", offlineList[0].host)
    }

    @Test
    fun connectionErrorClassifier_identifiesStandbyPinBusyAndAuth() {
        val standby = ConnectionErrorClassifier.classify("CHIAKI_QUIT_REASON_STREAM_CONNECTION_REMOTE_DISCONNECTED standby", null)
        assertTrue(standby.canWakeAndRetry)

        val busy = ConnectionErrorClassifier.classify("CHIAKI_QUIT_REASON_SESSION_REQUEST_RP_IN_USE", null)
        assertFalse(busy.canWakeAndRetry)

        val pin = ConnectionErrorClassifier.classify("Invalid PIN", null)
        assertFalse(pin.canWakeAndRetry)

        val regist = ConnectionErrorClassifier.classify("regist key invalid 403", null)
        assertFalse(regist.canWakeAndRetry)
    }

    @Test
    fun ergonomicTouchGeometry_triggerSlide() {
        assertEquals(180.toUByte(), ErgonomicTouchGeometry.computeAnalogTriggerSlide(0f, 120f, 180))
        assertEquals(255.toUByte(), ErgonomicTouchGeometry.computeAnalogTriggerSlide(120f, 120f, 180))
        assertEquals(0.toUByte(), ErgonomicTouchGeometry.computeAnalogTriggerSlide(-120f, 120f, 180))
    }

    @Test
    fun dualSenseUsbInputParser_parsesReport0x01() {
        val report = ByteArray(64)
        report[0] = 0x01
        report[1] = 0xFF.toByte() // lx = right max
        report[2] = 0x80.toByte() // ly = center (128)
        report[3] = 0x00.toByte() // rx = left min
        report[4] = 0x80.toByte() // ry = center
        report[5] = 200.toByte()  // L2
        report[6] = 120.toByte()  // R2
        report[8] = (0x02 or 0x20).toByte() // Dpad Right + Cross
        report[9] = (0x01 or 0x20).toByte() // L1 + Options
        report[10] = 0x01.toByte() // PS button
        report[33] = 0x80.toByte() // Touch 0 up
        report[37] = 0x80.toByte() // Touch 1 up

        val state = DualSenseUsbInputParser.parseUsbInputReport(report)
        assertNotNull(state)
        state!!
        assertEquals(32767.toShort(), state.leftX)
        assertEquals(0.toShort(), state.leftY)
        assertEquals((-32767).toShort(), state.rightX)
        assertEquals(200.toUByte(), state.l2State)
        assertEquals(120.toUByte(), state.r2State)
        assertTrue((state.buttons and ControllerState.BUTTON_DPAD_RIGHT) != 0U)
        assertTrue((state.buttons and ControllerState.BUTTON_CROSS) != 0U)
        assertTrue((state.buttons and ControllerState.BUTTON_L1) != 0U)
        assertTrue((state.buttons and ControllerState.BUTTON_OPTIONS) != 0U)
        assertTrue((state.buttons and ControllerState.BUTTON_PS) != 0U)

        assertNull(DualSenseUsbInputParser.parseUsbInputReport(ByteArray(10)))
    }

    @Test
    fun runtimeControlServer_handlesValidAndMalformedJson() {
        val server = RuntimeControlServer(enforceAuthorizedUid = false) { req ->
            when (req["cmd"]) {
                "ping" -> RuntimeControlServer.success(mapOf("pong" to true))
                else -> RuntimeControlServer.failure("unknown")
            }
        }
        val okResp = server.handleRequestLine("""{"cmd":"ping"}""")
        assertEquals(true, okResp["ok"])
        assertEquals(true, okResp["pong"])

        val errResp = server.handleRequestLine("""{invalid_json""")
        assertEquals(false, errResp["ok"])
    }

    @Test
    fun streamTelemetryFormatter_matchesUuRemoteFormatWithoutConnectionType() {
        assertEquals("00:00:00", StreamTelemetryFormatter.formatDuration(-5L))
        assertEquals("00:02:50", StreamTelemetryFormatter.formatDuration(170L))
        assertEquals("01:05:09", StreamTelemetryFormatter.formatDuration(3909L))

        assertEquals("233.5 Kbps", StreamTelemetryFormatter.formatBitrate(0.2335))
        assertEquals("15.2 Mbps", StreamTelemetryFormatter.formatBitrate(15.24))

        val lines = StreamTelemetryFormatter.buildLines(
            StreamTelemetryStats(
                elapsedSeconds = 170L,
                measuredFps = 2.0,
                bitrateMbps = 0.2335,
                rttMs = 17,
                frameTimeMs = 26.2,
                packetLossPercent = 0.0,
                resolutionHeight = 1080
            )
        )
        assertEquals(
            listOf(
                "00:02:50",
                "2 fps",
                "233.5 Kbps",
                "17 ms",
                "26 ms frm.",
                "0.0% loss",
                "1080P"
            ),
            lines
        )

        val detailed = StreamTelemetryFormatter.buildDetailedLines(
            StreamTelemetryStats(
                elapsedSeconds = 65L,
                measuredFps = 60.0,
                effectiveContentFps = 40.0,
                bitrateMbps = 18.4,
                targetBitrateMbps = 25.0,
                rttMs = 9,
                inputSubmitMs = 1.5,
                frameTimeMs = 7.0,
                localFrameWaitMs = 2.3,
                packetLossPercent = 0.2,
                recentPipelineDropped = 3L,
                resolutionHeight = 1080
            )
        )
        assertTrue(detailed[1].contains("60 fps") && detailed[1].contains("40 fps"))
        assertTrue(detailed[2].contains("18.4 Mbps") && detailed[2].contains("25.0 Mbps"))
        assertTrue(detailed[3].contains("9 ms") && detailed[3].contains("in 1.5ms"))
        assertTrue(detailed[4].contains("wait 2.3ms"))
        assertTrue(detailed[5].contains("drop 3"))
    }

    @Test
    fun runtimeKnobs_normalizesBackgroundModeAliasesStrictly() {
        assertEquals("pip", RuntimeKnobsStore.normalizeBackgroundMode(null))
        assertEquals("pip", RuntimeKnobsStore.normalizeBackgroundMode("unknown"))
        assertEquals("keepalive_60s", RuntimeKnobsStore.normalizeBackgroundMode("keepalive"))
        assertEquals("keepalive_60s", RuntimeKnobsStore.normalizeBackgroundMode("60s"))
        assertEquals("disconnect", RuntimeKnobsStore.normalizeBackgroundMode("off"))
        assertEquals("disconnect", RuntimeKnobsStore.normalizeBackgroundMode("disconnect"))
        assertEquals("shared", RuntimeKnobsStore.normalizeOboeSharingMode(null))
        assertEquals("shared", RuntimeKnobsStore.normalizeOboeSharingMode("unknown"))
        assertEquals("exclusive", RuntimeKnobsStore.normalizeOboeSharingMode("exclusive"))
        assertEquals("exclusive", RuntimeKnobsStore.normalizeOboeSharingMode("0"))
        assertTrue(RuntimeKnobsStore.applyKnobUpdateStrict(RuntimeKnobs(), "background_mode", "invalid").isFailure)
        assertEquals(
            "keepalive_60s",
            RuntimeKnobsStore.applyKnobUpdateStrict(RuntimeKnobs(), "background_mode", "keepalive_60s")
                .getOrThrow().backgroundMode
        )
    }
}
