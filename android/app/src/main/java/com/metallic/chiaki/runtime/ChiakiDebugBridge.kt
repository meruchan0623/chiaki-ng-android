// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.runtime

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Log
import android.view.InputDevice
import android.view.Surface
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.metallic.chiaki.BuildConfig
import com.metallic.chiaki.controller.DualSenseUsbTransport
import com.metallic.chiaki.lib.ChiakiRuntimeNative
import com.metallic.chiaki.render.ShaderPreferences
import com.metallic.chiaki.ui.stream.StreamTelemetryStats
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.io.File
import java.lang.ref.WeakReference

/**
 * Debug-only ADB hot-tuning & diagnostics bridge (`BuildConfig.DEBUG` gated).
 * Supports both `adb shell am broadcast -a com.metallic.chiaki.DEBUG_BRIDGE` (requires `DUMP` permission,
 * which `adb shell` UID 2000 holds while third-party apps do not) and [RuntimeControlServer] local socket
 * (`SO_PEERCRED` UID == 2000 or self).
 */
object ChiakiDebugBridge {

    const val ACTION_DEBUG_BRIDGE = "com.metallic.chiaki.DEBUG_BRIDGE"
    private const val TAG = "ChiakiDebugBridge"

    data class StreamDiagnostics(
        val zeroCopyHwc: Boolean,
        val scaleMode: String,
        val cockpitPhase: String,
        val telemetry: StreamTelemetryStats,
        val sessionDiagnosticsJson: String?,
        val surface: Surface?,
        val effectiveContentFps: Double = 0.0,
        val targetRefreshHz: Float = 0f,
        val displayRefreshHz: Float = 60f,
        val refreshRatePolicy: String = "adaptive_throttle",
        val refreshSwitchCount: Int = 0,
        val hapticsDiagnostics: Map<String, Any?>? = null,
        val controllerDiagnostics: Map<String, Any?>? = null
    )

    data class LobbyDiagnostics(
        val route: String,
        val hostsSummary: List<Map<String, Any?>>,
        val discoveryActive: Boolean,
        val onToggleDiscovery: () -> Boolean
    )

    private val moshi = Moshi.Builder().build()
    private val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(mapType)

    private var appContext: Context? = null
    private var receiverRegistered = false
    private var controlServer: RuntimeControlServer? = null

    private var streamActivityRef: WeakReference<Any>? = null
    private var streamKnobCallback: ((RuntimeKnobs) -> Unit)? = null
    private var streamSimulateCallback: ((String, String?) -> Unit)? = null
    private var streamDiagnosticsProvider: (() -> StreamDiagnostics)? = null
    private var streamSendButtonCallback: ((String, Long) -> Unit)? = null
    private var lobbyDiagnosticsProvider: (() -> LobbyDiagnostics)? = null

    fun init(context: Context) {
        if (!BuildConfig.DEBUG) return
        val app = context.applicationContext
        appContext = app

        // Apply persisted runtime knobs to native library at startup
        RuntimeKnobsStore(app).applyToNative()

        if (!receiverRegistered) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (!BuildConfig.DEBUG || intent?.action != ACTION_DEBUG_BRIDGE) return
                    val req = linkedMapOf<String, Any?>()
                    req["cmd"] = intent.getStringExtra("cmd") ?: intent.getStringExtra("action")
                    intent.getStringExtra("key")?.let { req["key"] = it }
                    intent.getStringExtra("value")?.let { req["value"] = it }
                    intent.getStringExtra("flow")?.let { req["flow"] = it }
                    intent.getStringExtra("param")?.let { req["param"] = it }
                    intent.getStringExtra("button")?.let { req["button"] = it }
                    val resp = handleCommand(req)
                    val json = mapAdapter.toJson(resp)
                    Log.i(TAG, json)
                    writeLastResponse(app, json)
                }
            }
            runCatching {
                ContextCompat.registerReceiver(
                    app,
                    receiver,
                    IntentFilter(ACTION_DEBUG_BRIDGE),
                    Manifest.permission.DUMP,
                    null,
                    ContextCompat.RECEIVER_EXPORTED
                )
                receiverRegistered = true
            }.onFailure {
                Log.w(TAG, "Failed to register debug bridge receiver: ${it.message}")
            }
        }

        if (controlServer == null) {
            controlServer = RuntimeControlServer(enforceAuthorizedUid = true) { req ->
                val resp = handleCommand(req)
                writeLastResponse(app, mapAdapter.toJson(resp))
                resp
            }.also { server ->
                runCatching { server.start("chiaki_runtime_control") }
            }
        }
    }

    fun attachLobbyProvider(provider: () -> LobbyDiagnostics) {
        if (!BuildConfig.DEBUG) return
        lobbyDiagnosticsProvider = provider
    }

    fun detachLobbyProvider() {
        lobbyDiagnosticsProvider = null
    }

    fun attachStreamHost(
        owner: Any,
        onKnobUpdated: (RuntimeKnobs) -> Unit,
        onSimulateFlow: (String, String?) -> Unit,
        onSendButton: ((String, Long) -> Unit)? = null,
        diagnosticsProvider: () -> StreamDiagnostics
    ) {
        if (!BuildConfig.DEBUG) return
        streamActivityRef = WeakReference(owner)
        streamKnobCallback = onKnobUpdated
        streamSimulateCallback = onSimulateFlow
        streamSendButtonCallback = onSendButton
        streamDiagnosticsProvider = diagnosticsProvider
    }

    fun detachStreamHost(owner: Any) {
        if (streamActivityRef?.get() === owner) {
            streamActivityRef = null
            streamKnobCallback = null
            streamSimulateCallback = null
            streamSendButtonCallback = null
            streamDiagnosticsProvider = null
        }
    }

    fun handleCommand(req: Map<String, Any?>): Map<String, Any?> {
        if (!BuildConfig.DEBUG) {
            return RuntimeControlServer.failure("Debug bridge disabled in release build")
        }
        val cmd = (req["cmd"] as? String ?: req["action"] as? String)?.trim().orEmpty()
        val ctx = appContext ?: return RuntimeControlServer.failure("Bridge not initialized")

        return when (cmd) {
            "ping" -> RuntimeControlServer.success(mapOf("pong" to true, "debug" to true))
            "list_hosts" -> {
                val lobby = lobbyDiagnosticsProvider?.invoke()
                RuntimeControlServer.success(
                    mapOf("hosts" to (lobby?.hostsSummary ?: emptyList<Map<String, Any?>>()))
                )
            }
            "toggle_discovery" -> {
                val next = lobbyDiagnosticsProvider?.invoke()?.onToggleDiscovery?.invoke() ?: false
                RuntimeControlServer.success(mapOf("discovery_active" to next))
            }
            "dump_diagnostics", "status" -> {
                val resp = buildDiagnosticsResponse(ctx)
                val nowMs = System.currentTimeMillis()
                val ring = RuntimeLogRing.shared
                val enriched = linkedMapOf<String, Any?>()
                enriched.putAll(resp)
                enriched["diagnosticsActive"] = ring.isDiagnosticsActive(nowMs)
                enriched["diagnosticsRemainingSec"] = ring.remainingDiagnosticsSeconds(nowMs)
                enriched["logCursor"] = ring.currentCursor()
                enriched
            }
            "apply" -> {
                val rawKnobs = (req["knobs"] as? Map<*, *>)?.entries
                    ?.mapNotNull { (k, v) -> (k as? String)?.let { it to v } }
                    ?.toMap()
                    ?: req.filterKeys { it != "cmd" && it != "action" }
                val store = RuntimeKnobsStore(ctx)
                store.applyBatch(rawKnobs).fold(
                    onSuccess = { updated ->
                        streamKnobCallback?.invoke(updated)
                        RuntimeLogRing.shared.append("I", TAG, "apply keys=${rawKnobs.keys.joinToString(",")}")
                        RuntimeControlServer.success(
                            mapOf(
                                "applied" to rawKnobs.keys.toList(),
                                "runtimeKnobs" to updated.toMap()
                            )
                        )
                    },
                    onFailure = { err ->
                        RuntimeControlServer.failure(err.message ?: "Failed to apply knobs")
                    }
                )
            }
            "logs" -> {
                val cursor = (req["cursor"] as? Number)?.toLong()
                    ?: (req["since"] as? Number)?.toLong()
                    ?: req["cursor"]?.toString()?.toLongOrNull()
                    ?: 0L
                val limit = (req["limit"] as? Number)?.toInt()
                    ?: req["limit"]?.toString()?.toIntOrNull()
                    ?: 200
                RuntimeControlServer.success(RuntimeLogRing.shared.query(cursor, limit).toMap())
            }
            "diagnostics" -> {
                val seconds = (req["seconds"] as? Number)?.toInt()
                    ?: (req["duration"] as? Number)?.toInt()
                    ?: req["value"]?.toString()?.toIntOrNull()
                    ?: 30
                val nowMs = System.currentTimeMillis()
                val clamped = RuntimeLogRing.shared.setDiagnosticsDuration(seconds, nowMs)
                RuntimeLogRing.shared.append("I", TAG, "diagnostics lease=${clamped}s")
                val diag = buildDiagnosticsResponse(ctx)
                val out = linkedMapOf<String, Any?>()
                out.putAll(diag)
                out["diagnosticsActive"] = RuntimeLogRing.shared.isDiagnosticsActive(nowMs)
                out["diagnosticsRemainingSec"] = RuntimeLogRing.shared.remainingDiagnosticsSeconds(nowMs)
                out["requestedSeconds"] = clamped
                out
            }
            "mark" -> {
                val slug = (req["slug"] as? String
                    ?: req["label"] as? String
                    ?: req["param"] as? String
                    ?: req["value"] as? String).orEmpty()
                val note = req["note"] as? String
                RuntimeLogRing.shared.mark(slug, note).fold(
                    onSuccess = { seq ->
                        RuntimeControlServer.success(
                            mapOf(
                                "slug" to slug.trim(),
                                "cursor" to seq
                            )
                        )
                    },
                    onFailure = { err ->
                        RuntimeControlServer.failure(err.message ?: "Invalid marker slug")
                    }
                )
            }
            "set_runtime_knob" -> {
                val key = (req["key"] as? String)?.trim()
                    ?: return RuntimeControlServer.failure("Missing 'key'")
                val value = req["value"]?.toString()
                    ?: return RuntimeControlServer.failure("Missing 'value'")
                val store = RuntimeKnobsStore(ctx)
                store.setKnob(key, value).fold(
                    onSuccess = { updated ->
                        streamKnobCallback?.invoke(updated)
                        RuntimeLogRing.shared.append("I", TAG, "set_runtime_knob $key=$value")
                        RuntimeControlServer.success(
                            mapOf(
                                "updatedKey" to key,
                                "runtimeKnobs" to updated.toMap()
                            )
                        )
                    },
                    onFailure = { err ->
                        RuntimeControlServer.failure(err.message ?: "Failed to update knob")
                    }
                )
            }
            "simulate_flow" -> {
                val flow = (req["flow"] as? String)?.trim()
                    ?: return RuntimeControlServer.failure("Missing 'flow'")
                val param = req["param"] as? String
                executeSimulateFlow(ctx, flow, param)
            }
            "send_button" -> {
                val btn = (req["button"] as? String ?: req["key"] as? String)?.trim()
                    ?: return RuntimeControlServer.failure("Missing 'button' or 'key'")
                val durationMs = req["value"]?.toString()?.toLongOrNull()?.coerceIn(40L, 1000L) ?: 120L
                val cb = streamSendButtonCallback
                    ?: return RuntimeControlServer.failure("StreamActivity is not active for send_button")
                cb(btn, durationMs)
                RuntimeControlServer.success(mapOf("button" to btn, "durationMs" to durationMs))
            }
            else -> RuntimeControlServer.failure("Unknown cmd: $cmd")
        }
    }

    private fun buildDiagnosticsResponse(ctx: Context): Map<String, Any?> {
        val knobs = RuntimeKnobsStore(ctx).load()
        val shader = ShaderPreferences(ctx).load()
        val streamDiag = streamDiagnosticsProvider?.invoke()
        val lobbyDiag = lobbyDiagnosticsProvider?.invoke()
        val nativeJson = streamDiag?.sessionDiagnosticsJson ?: ChiakiRuntimeNative.getDiagnosticsJson(0L)
        val nativeMap = nativeJson?.let { runCatching { mapAdapter.fromJson(it) }.getOrNull() } ?: emptyMap<String, Any?>()

        val fallbackDisplayRefreshHz = runCatching {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            @Suppress("DEPRECATION")
            wm?.defaultDisplay?.refreshRate?.toDouble() ?: 60.0
        }.getOrDefault(60.0)
        val displayRefreshHz = streamDiag?.displayRefreshHz?.toDouble() ?: fallbackDisplayRefreshHz

        return RuntimeControlServer.success(
            linkedMapOf(
                "runtimeKnobs" to knobs.toMap(),
                "native" to nativeMap,
                "render" to linkedMapOf(
                    "zeroCopyHwc" to (streamDiag?.zeroCopyHwc ?: !shader.needsGlPipeline()),
                    "scaleMode" to (streamDiag?.scaleMode ?: shader.scaleMode.id),
                    "forceGlPipeline" to shader.forceGlPipeline,
                    "displayRefreshHz" to displayRefreshHz,
                    "targetRefreshHz" to (streamDiag?.targetRefreshHz?.toDouble() ?: 0.0),
                    "refreshRatePolicy" to (streamDiag?.refreshRatePolicy ?: knobs.refreshRatePolicy),
                    "refreshSwitchCount" to (streamDiag?.refreshSwitchCount ?: 0)
                ),
                "telemetry" to streamDiag?.telemetry?.let { t ->
                    linkedMapOf(
                        "rttMs" to t.rttMs,
                        "packetLossPct" to t.packetLossPercent,
                        "packetsLost" to t.packetsLost,
                        "bitrateMbps" to t.bitrateMbps,
                        "measuredFps" to t.measuredFps,
                        "effectiveContentFps" to streamDiag.effectiveContentFps,
                        "videoDecodedFrames" to t.videoDecodedFrames,
                        "audioXruns" to t.audioXruns,
                        "elapsedSeconds" to t.elapsedSeconds,
                        "frameTimeMs" to t.frameTimeMs
                    )
                },
                "ui" to linkedMapOf(
                    "activeRoute" to if (streamDiag != null) "StreamActivity" else (lobbyDiag?.route ?: "Unknown"),
                    "cockpitPhase" to (streamDiag?.cockpitPhase ?: "IDLE"),
                    "discoveryActive" to (lobbyDiag?.discoveryActive ?: false)
                ),
                "discoveredHosts" to (lobbyDiag?.hostsSummary ?: emptyList<Map<String, Any?>>()),
                "haptics" to (streamDiag?.hapticsDiagnostics ?: emptyMap<String, Any?>()),
                "controller" to (streamDiag?.controllerDiagnostics ?: emptyMap<String, Any?>())
            )
        )
    }

    private fun executeSimulateFlow(ctx: Context, flow: String, param: String?): Map<String, Any?> {
        return when (flow) {
            "decoder_selftest" -> {
                val hevc = !param.equals("avc", ignoreCase = true) && !param.equals("h264", ignoreCase = true)
                var tempTex: SurfaceTexture? = null
                var tempSurface: Surface? = null
                val targetSurface = streamDiagnosticsProvider?.invoke()?.surface ?: run {
                    val tex = SurfaceTexture(0).apply { setDefaultBufferSize(64, 64) }
                    tempTex = tex
                    Surface(tex).also { tempSurface = it }
                }
                val resultJson = try {
                    ChiakiRuntimeNative.runVideoSelftest(targetSurface, hevc)
                } finally {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        tempSurface?.release()
                    } else {
                        tempSurface?.release()
                    }
                    tempTex?.release()
                }
                val parsed = resultJson?.let { runCatching { mapAdapter.fromJson(it) }.getOrNull() }
                RuntimeControlServer.success(mapOf("flow" to flow, "result" to (parsed ?: resultJson)))
            }
            "audio_selftest" -> {
                val resultJson = ChiakiRuntimeNative.runAudioSelftest()
                val parsed = resultJson?.let { runCatching { mapAdapter.fromJson(it) }.getOrNull() }
                RuntimeControlServer.success(mapOf("flow" to flow, "result" to (parsed ?: resultJson)))
            }
            "haptics_selftest" -> runHapticsSelftest(ctx)
            "cockpit_standby", "error_card", "clear_simulation" -> {
                val cb = streamSimulateCallback
                    ?: return RuntimeControlServer.failure("StreamActivity is not active for $flow")
                cb(flow, param)
                RuntimeControlServer.success(mapOf("flow" to flow, "dispatched" to true))
            }
            else -> RuntimeControlServer.failure("Unknown simulation flow: $flow")
        }
    }

    private fun runHapticsSelftest(ctx: Context): Map<String, Any?> {
        val gamepads = mutableListOf<Map<String, Any?>>()
        for (deviceId in InputDevice.getDeviceIds()) {
            val dev = InputDevice.getDevice(deviceId) ?: continue
            if (dev.isVirtual) continue
            val isGamepad = (dev.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (dev.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            if (!isGamepad) continue
            val vibIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                dev.vibratorManager.vibratorIds.toList()
            } else {
                @Suppress("DEPRECATION")
                if (dev.vibrator.hasVibrator()) listOf(0) else emptyList()
            }
            gamepads.add(
                linkedMapOf(
                    "deviceId" to deviceId,
                    "name" to (dev.name ?: ""),
                    "vendorId" to dev.vendorId,
                    "productId" to dev.productId,
                    "vibratorIds" to vibIds
                )
            )
        }

        fun makeStereoPcmPacket(leftSample: Short, rightSample: Short): ByteArray {
            val buf = ByteArray(120) // 30 stereo frames @ 3000 Hz (10 ms)
            for (frame in 0 until 30) {
                val base = frame * 4
                buf[base] = (leftSample.toInt() and 0xFF).toByte()
                buf[base + 1] = ((leftSample.toInt() ushr 8) and 0xFF).toByte()
                buf[base + 2] = (rightSample.toInt() and 0xFF).toByte()
                buf[base + 3] = ((rightSample.toInt() ushr 8) and 0xFF).toByte()
            }
            return buf
        }

        val transport = DualSenseUsbTransport(ctx)
        transport.rumbleEnabled = true
        var reopenVerified = false
        val diagnostics = try {
            val leftPkt = makeStereoPcmPacket(12000, 0)
            val rightPkt = makeStereoPcmPacket(0, 12000)
            val dualPkt = makeStereoPcmPacket(18000, 14000)
            val silentPkt = makeStereoPcmPacket(0, 0)
            repeat(5) {
                transport.sendHapticsPcm(leftPkt)
                Thread.sleep(10L)
            }
            repeat(5) {
                transport.sendHapticsPcm(rightPkt)
                Thread.sleep(10L)
            }
            repeat(5) {
                transport.sendHapticsPcm(dualPkt)
                Thread.sleep(10L)
            }
            repeat(5) {
                transport.sendHapticsPcm(silentPkt)
                Thread.sleep(10L)
            }
            Thread.sleep(80L)
            val beforeCloseEmitted = (transport.getHapticsDiagnostics()["gamepadVibrationsEmitted"] as? Number)?.toLong() ?: 0L

            // Verify close() -> resetPs5Intensities() (standby wake / retry / onResume reuse) resumes haptics
            transport.close()
            val closedState = transport.isClosed
            transport.resetPs5Intensities()
            val reopenedState = !transport.isClosed
            repeat(3) {
                transport.sendHapticsPcm(dualPkt)
                Thread.sleep(10L)
            }
            repeat(3) {
                transport.sendHapticsPcm(silentPkt)
                Thread.sleep(10L)
            }
            Thread.sleep(80L)
            val afterReopenDiag = transport.getHapticsDiagnostics()
            val afterReopenEmitted = (afterReopenDiag["gamepadVibrationsEmitted"] as? Number)?.toLong() ?: 0L
            reopenVerified = closedState && reopenedState && afterReopenEmitted > beforeCloseEmitted
            afterReopenDiag
        } finally {
            transport.close()
        }

        return RuntimeControlServer.success(
            linkedMapOf(
                "flow" to "haptics_selftest",
                "reopenVerified" to reopenVerified,
                "gamepads" to gamepads,
                "diagnostics" to diagnostics
            )
        )
    }

    private fun writeLastResponse(ctx: Context, json: String) {
        runCatching {
            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            File(dir, "debug_bridge_last.json").writeText(json)
        }
    }
}
