// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.stream

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.controller.ControllerConnectionSnapshot
import com.metallic.chiaki.controller.ControllerTouchpadHelper
import com.metallic.chiaki.controller.ErgonomicTouchGeometry
import com.metallic.chiaki.controller.GamepadDeviceClassifier
import com.metallic.chiaki.controller.StreamInputRoutingPolicy
import com.metallic.chiaki.discovery.DiscoveryManager
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.lib.DiscoveryService
import com.metallic.chiaki.lib.KeyboardOpenEvent
import com.metallic.chiaki.lib.KeyboardRemoteCloseEvent
import com.metallic.chiaki.lib.KeyboardTextChangeEvent
import com.metallic.chiaki.remote.NativeHolepunchPsnBackend
import com.metallic.chiaki.remote.PsnOAuthClient
import com.metallic.chiaki.remote.PsnRemoteController
import com.metallic.chiaki.render.DynamicRefreshRateController
import com.metallic.chiaki.render.RefreshRatePolicy
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.ShaderPreferences
import com.metallic.chiaki.render.VideoPreset
import com.metallic.chiaki.render.VideoPresetStore
import com.metallic.chiaki.render.VideoSurfaceHost
import com.metallic.chiaki.runtime.ChiakiDebugBridge
import com.metallic.chiaki.runtime.RuntimeKnobsStore
import com.metallic.chiaki.session.RollingPacketLossWindow
import com.metallic.chiaki.session.StreamStateConnected
import com.metallic.chiaki.session.StreamStateCreateError
import com.metallic.chiaki.session.StreamStateLoginPinRequest
import com.metallic.chiaki.session.StreamStateQuit
import com.metallic.chiaki.ui.stream.ConnectionErrorClassifier
import com.metallic.chiaki.ui.stream.ConnectionPhase
import com.metallic.chiaki.ui.stream.ConsoleErrorDiagnosis
import com.metallic.chiaki.ui.stream.ConsolePinEntryDialog
import com.metallic.chiaki.ui.stream.ErgonomicTouchGamepad
import com.metallic.chiaki.ui.stream.NebulaConnectionCockpit
import com.metallic.chiaki.ui.stream.RemoteKeyboardDialog
import com.metallic.chiaki.ui.stream.StreamDiagnosticCard
import com.metallic.chiaki.ui.stream.StreamHudOverlay
import com.metallic.chiaki.ui.stream.StreamQuitDialog
import com.metallic.chiaki.ui.stream.StreamTelemetryStats
import com.metallic.chiaki.ui.stream.TouchLayoutConfig
import com.metallic.chiaki.ui.stream.TouchLayoutPreferences
import com.metallic.chiaki.ui.theme.ChiakiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.roundToInt

class StreamActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CONNECT_INFO = "connect_info"
        const val EXTRA_CONSOLE_NAME = "console_name"
        const val EXTRA_AUTO_WAKE_ENABLED = "auto_wake_enabled"
        const val EXTRA_IS_STANDBY = "is_standby"
        const val EXTRA_CLOUD_DUID = "cloud_duid"

        private const val MAX_AUTO_RETRIES = 3
        private const val WAKEUP_MAX_WAIT_SECONDS = 32
    }

    private lateinit var viewModel: StreamViewModel
    private lateinit var prefs: Preferences
    private lateinit var knobsStore: RuntimeKnobsStore
    private lateinit var shaderPreferences: ShaderPreferences
    private lateinit var videoPresetStore: VideoPresetStore
    private lateinit var touchLayoutPreferences: TouchLayoutPreferences
    private lateinit var insetsController: WindowInsetsControllerCompat
    private lateinit var inputManager: InputManager
    private var videoSurfaceHost: VideoSurfaceHost? = null
    private var refreshRateController: DynamicRefreshRateController? = null

    private var consoleName: String = "PlayStation"
    private var cloudDuid: String? = null
    private var wakeupDiscovery: DiscoveryManager? = null
    private var wakeupJob: Job? = null
    private var retryJob: Job? = null
    private var keepaliveShutdownJob: Job? = null
    private var hasEverConnected = false
    private var intentionalQuit = false
    private var streamStartElapsedMs: Long = 0L

    private var shaderConfigState by mutableStateOf(ShaderConfig())
    private var videoPresetsState by mutableStateOf<List<VideoPreset>>(emptyList())
    private var activeVideoPresetIdState by mutableStateOf("")
    private var touchLayoutState by mutableStateOf(TouchLayoutConfig.default())
    private var isEditLayoutModeState by mutableStateOf(false)
    private var telemetryState by mutableStateOf(StreamTelemetryStats())
    private var showDebugHudState by mutableStateOf(true)
    private var overlayVisibleState by mutableStateOf(false)
    private var hasPhysicalGamepadState by mutableStateOf(false)
    private var hasControllerTouchpadState by mutableStateOf(false)
    private var controllerConnectionState by mutableStateOf(ControllerConnectionSnapshot.disconnected())
    private var userVirtualPadOverrideState by mutableStateOf<Boolean?>(null)
    private var onScreenControlsEnabledState by mutableStateOf(true)
    private var touchpadOnlyState by mutableStateOf(false)
    private var micMutedState by mutableStateOf(false)
    private var showQuitDialogState by mutableStateOf(false)
    private var showPinDialogState by mutableStateOf(false)
    private var showRemoteKeyboardState by mutableStateOf(false)
    private var remoteKeyboardTextState by mutableStateOf("")
    private var isInPipModeState by mutableStateOf(false)

    // Connection Cockpit & Error Card state
    private var connectionPhaseState by mutableStateOf(ConnectionPhase.CONNECTING_SESSION)
    private var cockpitElapsedSecState by mutableIntStateOf(0)
    private var wakeupPacketsSentState by mutableIntStateOf(0)
    private var retryAttemptState by mutableIntStateOf(0)
    private var diagnosisState by mutableStateOf<ConsoleErrorDiagnosis?>(null)

    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshPhysicalGamepadState()
        override fun onInputDeviceRemoved(deviceId: Int) {
            if (::viewModel.isInitialized) {
                viewModel.input.resetPhysicalGamepadState()
            }
            refreshPhysicalGamepadState()
        }
        override fun onInputDeviceChanged(deviceId: Int) = refreshPhysicalGamepadState()
    }

    private val effectiveVirtualPadVisible: Boolean
        get() = when {
            userVirtualPadOverrideState != null -> userVirtualPadOverrideState == true
            !onScreenControlsEnabledState -> false
            else -> ErgonomicTouchGeometry.resolveVirtualPadVisible(
                hasPhysicalGamepad = hasPhysicalGamepadState,
                userOverride = null
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val connectInfo = IntentCompat.getParcelableExtra(intent, EXTRA_CONNECT_INFO, ConnectInfo::class.java)
        if (connectInfo == null) {
            finish()
            return
        }

        consoleName = intent.getStringExtra(EXTRA_CONSOLE_NAME) ?: connectInfo.host.ifBlank { "PlayStation" }
        val startInStandby = intent.getBooleanExtra(EXTRA_IS_STANDBY, false)
        val autoWakeEnabled = intent.getBooleanExtra(EXTRA_AUTO_WAKE_ENABLED, true)
        cloudDuid = intent.getStringExtra(EXTRA_CLOUD_DUID)

        prefs = Preferences(this)
        knobsStore = RuntimeKnobsStore(this)
        knobsStore.applyToNative()
        shaderPreferences = ShaderPreferences(this)
        shaderConfigState = shaderPreferences.load().copy(
            hdrOutput = connectInfo.videoProfile.codec == com.metallic.chiaki.lib.Codec.CODEC_H265_HDR
        )
        if (knobsStore.load().forceGlPipeline != shaderConfigState.forceGlPipeline) {
            knobsStore.setKnob("force_gl_pipeline", shaderConfigState.forceGlPipeline.toString())
        }
        onScreenControlsEnabledState = prefs.onScreenControlsEnabled
        videoPresetStore = VideoPresetStore(this)
        videoPresetsState = videoPresetStore.listAll()
        activeVideoPresetIdState = videoPresetStore.getActivePresetId()
        touchLayoutPreferences = TouchLayoutPreferences(this)
        touchLayoutState = touchLayoutPreferences.load()

        inputManager = getSystemService(Context.INPUT_SERVICE) as InputManager
        refreshPhysicalGamepadState()
        inputManager.registerInputDeviceListener(inputDeviceListener, Handler(Looper.getMainLooper()))

        viewModel = ViewModelProvider(this, viewModelFactory {
            StreamViewModel(application, connectInfo)
        })[StreamViewModel::class.java]

        viewModel.input.observe(this)
        viewModel.input.comboMenuTriggeredCallback = {
            runOnUiThread {
                if (prefs.menuShortcutEnabled) {
                    overlayVisibleState = !overlayVisibleState
                }
            }
        }
        viewModel.session.dualSenseTransport.setDirectUsbEnabled(prefs.dualSenseDirectUsb)
        viewModel.session.dualSenseTransport.setBluetoothTriggerHapticsEnabled(prefs.bluetoothTriggerHaptics)
        viewModel.session.dualSenseTransport.rumbleEnabled = prefs.rumbleEnabled
        viewModel.session.dualSenseTransport.setHapticsGain(prefs.rumbleGain)
        viewModel.session.dualSenseTransport.onUsbConnectionChanged = {
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    refreshPhysicalGamepadState()
                }
            }
        }
        refreshPhysicalGamepadState()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        enableUnbufferedInputDispatch(window.decorView)
        insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = false
        insetsController.isAppearanceLightNavigationBars = false
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        viewModel.onScreenControlsEnabled.observe(this) { enabled ->
            onScreenControlsEnabledState = enabled == true
        }
        viewModel.touchpadOnlyEnabled.observe(this) { enabled ->
            touchpadOnlyState = enabled == true
        }
        viewModel.session.uiEvent.observe(this) { event ->
            when (event) {
                is KeyboardOpenEvent -> showRemoteKeyboardState = true
                is KeyboardTextChangeEvent -> remoteKeyboardTextState = event.text ?: ""
                is KeyboardRemoteCloseEvent -> showRemoteKeyboardState = false
                else -> Unit
            }
        }
        viewModel.session.state.observe(this) { state ->
            when (state) {
                is StreamStateConnected -> {
                    hasEverConnected = true
                    retryAttemptState = 0
                    diagnosisState = null
                    connectionPhaseState = ConnectionPhase.WAITING_FIRST_FRAME
                    autoEnableMicrophoneIfPermitted()
                    updatePipParams()
                }
                is StreamStateLoginPinRequest -> {
                    connectionPhaseState = ConnectionPhase.STREAMING
                    showPinDialogState = true
                }
                is StreamStateCreateError -> {
                    handleSessionFailure(state.error.toString(), isFatalAuth = false)
                }
                is StreamStateQuit -> {
                    if (intentionalQuit || !state.reason.isError) {
                        finish()
                    } else {
                        val reasonText = "${state.reason} ${state.reasonString.orEmpty()}"
                        handleSessionFailure(reasonText, isFatalAuth = false)
                    }
                }
                else -> Unit
            }
        }

        onBackPressedDispatcher.addCallback(this) {
            if (overlayVisibleState) {
                overlayVisibleState = false
            } else if (connectionPhaseState != ConnectionPhase.STREAMING && diagnosisState == null) {
                cancelAndExit()
            } else if (diagnosisState != null) {
                cancelAndExit()
            } else {
                handleDisconnectRequest()
            }
        }

        ChiakiDebugBridge.attachStreamHost(
            this,
            onKnobUpdated = { updated ->
                runOnUiThread {
                    val current = shaderConfigState
                    if (current.forceGlPipeline != updated.forceGlPipeline) {
                        shaderConfigState = current.copy(forceGlPipeline = updated.forceGlPipeline)
                        shaderPreferences.save(shaderConfigState)
                        videoSurfaceHost?.updateShaderConfig(shaderConfigState)
                    }
                    val host = videoSurfaceHost
                    val controller = refreshRateController
                    if (host != null && controller != null) {
                        val policy = RefreshRatePolicy.fromId(updated.refreshRatePolicy)
                        val decision = controller.evaluate(
                            nowMs = SystemClock.elapsedRealtime(),
                            profileMaxFps = connectInfo.videoProfile.maxFPS,
                            completedFps = telemetryState.measuredFps,
                            effectiveContentFps = telemetryState.effectiveContentFps,
                            hasDecodedFrames = telemetryState.videoDecodedFrames > 0L,
                            policy = policy
                        )
                        if (decision.shouldApply) {
                            host.applyTargetRefreshRate(decision.targetHz, seamlessOnly = true)
                        }
                        telemetryState = telemetryState.copy(
                            targetRefreshHz = decision.targetHz,
                            displayRefreshHz = host.getCurrentDisplayRefreshRate(),
                            refreshRatePolicy = policy.id,
                            refreshSwitchCount = decision.switchCount
                        )
                    }
                    updatePipParams()
                }
            },
            onSimulateFlow = { flow, param ->
                handleSimulatedFlow(flow, param)
            },
            onSendButton = { button, durationMs ->
                sendDebugControllerButtonPulse(button, durationMs)
            },
            diagnosticsProvider = {
                ChiakiDebugBridge.StreamDiagnostics(
                    zeroCopyHwc = videoSurfaceHost?.isZeroCopyActive ?: true,
                    scaleMode = shaderConfigState.scaleMode.id,
                    cockpitPhase = connectionPhaseState.name,
                    telemetry = telemetryState,
                    sessionDiagnosticsJson = viewModel.session.session?.getDiagnosticsJson(),
                    surface = videoSurfaceHost?.activeSurface,
                    effectiveContentFps = telemetryState.effectiveContentFps,
                    targetRefreshHz = telemetryState.targetRefreshHz,
                    displayRefreshHz = videoSurfaceHost?.getCurrentDisplayRefreshRate() ?: telemetryState.displayRefreshHz,
                    refreshRatePolicy = telemetryState.refreshRatePolicy,
                    refreshSwitchCount = telemetryState.refreshSwitchCount,
                    hapticsDiagnostics = viewModel.session.dualSenseTransport.getHapticsDiagnostics(),
                    controllerDiagnostics = controllerConnectionState.toDiagnosticsMap()
                )
            }
        )

        setContent {
            ChiakiTheme {
                val virtualPadVisible = effectiveVirtualPadVisible && !isInPipModeState
                val gameplayInputActive = isGameplayInputActive()

                LaunchedEffect(gameplayInputActive) {
                    if (!gameplayInputActive) {
                        viewModel.input.resetPhysicalGamepadState()
                        viewModel.input.touchControllerState = ControllerState()
                    }
                }

                LaunchedEffect(virtualPadVisible, isInPipModeState) {
                    if (!virtualPadVisible || isInPipModeState) {
                        viewModel.input.touchControllerState = ControllerState()
                    }
                }

                LaunchedEffect(virtualPadVisible, hasPhysicalGamepadState, hasControllerTouchpadState, isEditLayoutModeState, overlayVisibleState, showQuitDialogState, showPinDialogState, showRemoteKeyboardState, connectionPhaseState) {
                    syncPointerCapture()
                }
                LaunchedEffect(Unit) {
                    val packetLossWindow = RollingPacketLossWindow()
                    while (true) {
                        val stats = withContext(Dispatchers.Default) {
                            viewModel.session.session?.getStats()
                        }
                        val nowMs = SystemClock.elapsedRealtime()
                        val lossPct = if (stats != null) {
                            packetLossWindow.recordTotals(
                                nowMs = nowMs,
                                totalReceived = stats.packetsReceived,
                                totalLost = stats.packetsLost
                            )
                        } else {
                            0.0
                        }
                        val codecName = connectInfo.videoProfile.codec.name
                            .removePrefix("CODEC_")
                            .replace("_", " ")
                        val hasVideoStats = stats?.videoStatsValid == true
                        val measuredBitrate = if (hasVideoStats && stats.completedBitrateMbps >= 0.0) {
                            stats.completedBitrateMbps
                        } else {
                            -1.0
                        }
                        val measuredFps = if (hasVideoStats && stats.completedFps >= 0.0) {
                            stats.completedFps
                        } else {
                            -1.0
                        }
                        val decodedFrames = stats?.videoDecodedFrames ?: 0L
                        if (connectionPhaseState == ConnectionPhase.WAITING_FIRST_FRAME && decodedFrames > 0L) {
                            connectionPhaseState = ConnectionPhase.STREAMING
                        }
                        if (connectionPhaseState == ConnectionPhase.STREAMING && streamStartElapsedMs == 0L) {
                            streamStartElapsedMs = nowMs
                        }
                        val elapsedSeconds = if (streamStartElapsedMs > 0L) {
                            ((nowMs - streamStartElapsedMs) / 1000L).coerceAtLeast(0L)
                        } else 0L
                        val effectiveContentFps = stats?.effectiveContentFps ?: -1.0
                        val policy = RefreshRatePolicy.fromId(knobsStore.load().refreshRatePolicy)
                        val host = videoSurfaceHost
                        val glSnap = host?.getGlPresentationSnapshot()
                        val controller = if (host != null) {
                            getOrCreateRefreshRateController(host)
                        } else null
                        val refreshDecision = controller?.evaluate(
                            nowMs = nowMs,
                            profileMaxFps = connectInfo.videoProfile.maxFPS,
                            completedFps = measuredFps.coerceAtLeast(0.0),
                            effectiveContentFps = effectiveContentFps,
                            hasDecodedFrames = decodedFrames > 0L,
                            policy = policy
                        )
                        if (host != null && refreshDecision != null && refreshDecision.shouldApply) {
                            host.applyTargetRefreshRate(refreshDecision.targetHz, seamlessOnly = true)
                        }
                        val displayHz = host?.getCurrentDisplayRefreshRate() ?: 60f
                        val rttMs = if (stats != null && stats.rttUs > 0L) {
                            (stats.rttUs / 1000.0).roundToInt().coerceAtLeast(0)
                        } else {
                            -1
                        }
                        val targetBitrateMbps = stats?.targetBitrateMbps ?: -1.0
                        val totalPipelineDropped = (stats?.decoderDroppedFrames ?: 0L) +
                            (glSnap?.overwrittenFrames ?: 0L)
                        val diagSnap = viewModel.session.recordDiagnosticsSample(
                            nowUs = nowMs * 1000L,
                            receivedVideoMbps = measuredBitrate,
                            receivedVideoFps = measuredFps,
                            targetVideoMbps = targetBitrateMbps,
                            packetLossPercent = lossPct,
                            totalFramesLost = stats?.framesLostTotal ?: 0L,
                            rttMs = rttMs.toDouble(),
                            totalPipelineDropped = totalPipelineDropped
                        )

                        telemetryState = StreamTelemetryStats(
                            rttMs = rttMs,
                            packetLossPercent = lossPct,
                            packetsLost = stats?.packetsLost ?: 0L,
                            bitrateMbps = measuredBitrate,
                            measuredFps = measuredFps,
                            resolutionHeight = connectInfo.videoProfile.height,
                            fps = connectInfo.videoProfile.maxFPS,
                            codecLabel = codecName,
                            zeroCopyHwc = videoSurfaceHost?.isZeroCopyActive ?: true,
                            videoDecodedFrames = decodedFrames,
                            audioXruns = stats?.audioXruns ?: 0L,
                            elapsedSeconds = elapsedSeconds,
                            frameTimeMs = stats?.frameDecodeMs ?: -1.0,
                            effectiveContentFps = effectiveContentFps,
                            targetRefreshHz = refreshDecision?.targetHz ?: controller?.currentTargetHz ?: 0f,
                            displayRefreshHz = displayHz,
                            refreshRatePolicy = policy.id,
                            refreshSwitchCount = refreshDecision?.switchCount ?: controller?.switchCount ?: 0,
                            videoStatsValid = hasVideoStats,
                            targetBitrateMbps = targetBitrateMbps,
                            inputSubmitMs = stats?.inputSubmitMs ?: -1.0,
                            localFrameWaitMs = glSnap?.localWaitMeanMs ?: -1.0,
                            frameArrivalFps = glSnap?.arrivalFps ?: -1.0,
                            recentPipelineDropped = diagSnap.recentPipelineDropped
                        )
                        delay(250L)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .pointerInput(virtualPadVisible, connectionPhaseState) {
                            if (!virtualPadVisible && connectionPhaseState == ConnectionPhase.STREAMING) {
                                detectTapGestures {
                                    overlayVisibleState = !overlayVisibleState
                                }
                            }
                        }
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            VideoSurfaceHost(ctx).also { host ->
                                videoSurfaceHost = host
                                enableUnbufferedInputDispatch(host)
                                host.isFocusable = true
                                host.isFocusableInTouchMode = true
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    host.defaultFocusHighlightEnabled = false
                                }
                                val initialPolicy = RefreshRatePolicy.fromId(knobsStore.load().refreshRatePolicy)
                                val controller = getOrCreateRefreshRateController(host)
                                val initialHz = controller.computeInitialTargetHz(
                                    connectInfo.videoProfile.maxFPS,
                                    initialPolicy
                                )
                                host.initialTargetRefreshHz = initialHz
                                host.onRefreshRateReset = {
                                    refreshRateController?.reset()
                                    applyPreferredDisplayModeForRefreshRate(0f)
                                }
                                if (initialHz > 0f) {
                                    applyPreferredDisplayModeForRefreshRate(initialHz)
                                }
                                host.onPointerCaptureChangedCallback = { hasCapture ->
                                    if (!hasCapture && shouldCapturePointer()) {
                                        host.post { syncPointerCapture() }
                                    }
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    host.setOnCapturedPointerListener { _, event ->
                                        val isPointerOrTouchpad =
                                            (event.source and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD ||
                                            (event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
                                            (event.source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE ||
                                            viewModel.input.isControllerTouchpadEvent(event)
                                        if (isPointerOrTouchpad) {
                                            viewModel.input.onGenericMotionEvent(
                                                event,
                                                host.width.toFloat(),
                                                host.height.toFloat()
                                            )
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                }
                                host.setVideoSize(
                                    connectInfo.videoProfile.width,
                                    connectInfo.videoProfile.height,
                                    connectInfo.videoProfile.maxFPS
                                )
                                host.onSurfaceReady = { surface ->
                                    viewModel.session.setSurface(surface)
                                }
                                host.onSurfaceDestroyed = {
                                    if (!isInPipModeState) {
                                        viewModel.session.setSurface(null)
                                    }
                                }
                                host.updateShaderConfig(shaderConfigState)
                                host.post { syncPointerCapture() }
                            }
                        },
                        update = { host ->
                            host.updateShaderConfig(shaderConfigState)
                        }
                    )

                    if ((virtualPadVisible || isEditLayoutModeState) && !isInPipModeState && connectionPhaseState == ConnectionPhase.STREAMING) {
                        ErgonomicTouchGamepad(
                            layoutConfig = touchLayoutState,
                            isEditMode = isEditLayoutModeState,
                            touchpadOnly = touchpadOnlyState,
                            swapCrossMoon = prefs.swapCrossMoon,
                            buttonHapticEnabled = prefs.buttonHapticEnabled,
                            ps5Touchpad = connectInfo.ps5,
                            onControllerStateChange = { state ->
                                viewModel.input.touchControllerState = state
                            },
                            onToggleMenu = {
                                overlayVisibleState = !overlayVisibleState
                            },
                            onUpdateLayout = { updated ->
                                touchLayoutState = updated
                            },
                            onResetLayout = {
                                touchLayoutState = touchLayoutPreferences.reset()
                            },
                            onFinishEdit = {
                                touchLayoutPreferences.save(touchLayoutState)
                                isEditLayoutModeState = false
                            }
                        )
                    }

                    if (!isInPipModeState && connectionPhaseState == ConnectionPhase.STREAMING) {
                        StreamHudOverlay(
                            visible = overlayVisibleState && !isEditLayoutModeState,
                            hasPhysicalGamepad = hasPhysicalGamepadState,
                            virtualPadEnabled = virtualPadVisible || isEditLayoutModeState,
                            touchpadOnlyEnabled = touchpadOnlyState,
                            micMuted = micMutedState,
                            shaderConfig = shaderConfigState,
                            telemetryProvider = { telemetryState },
                            showDebugHud = showDebugHudState && !prefs.streamerMode,
                            controllerStatusLabel = controllerConnectionState.formatShortStatus(),
                            onDismiss = { overlayVisibleState = false },
                            onToggleVirtualPad = {
                                val next = !virtualPadVisible
                                userVirtualPadOverrideState = next
                                if (!hasPhysicalGamepadState) {
                                    viewModel.setOnScreenControlsEnabled(next)
                                }
                                if (!next) {
                                    viewModel.input.touchControllerState = ControllerState()
                                }
                            },
                            onToggleTouchpadOnly = {
                                val next = !touchpadOnlyState
                                touchpadOnlyState = next
                                viewModel.setTouchpadOnlyEnabled(next)
                            },
                            onEnterEditLayout = {
                                overlayVisibleState = false
                                userVirtualPadOverrideState = true
                                isEditLayoutModeState = true
                            },
                            onSendPsPulse = { sendPsButtonPulse() },
                            onToggleMic = {
                                val nextMuted = !micMutedState
                                micMutedState = nextMuted
                                viewModel.session.setMicrophoneMuted(nextMuted)
                            },
                            onRefreshIdr = {
                                viewModel.session.session?.requestIdr()
                            },
                            onEnterPip = {
                                overlayVisibleState = false
                                enterPipSafely()
                            },
                            onUpdateShader = { cfg ->
                                shaderConfigState = cfg
                                shaderPreferences.save(cfg)
                                if (knobsStore.load().forceGlPipeline != cfg.forceGlPipeline) {
                                    knobsStore.setKnob("force_gl_pipeline", cfg.forceGlPipeline.toString())
                                }
                                videoSurfaceHost?.updateShaderConfig(cfg)
                            },
                            onToggleDebugHud = { enabled -> showDebugHudState = enabled },
                            onRequestQuit = {
                                overlayVisibleState = false
                                handleDisconnectRequest()
                            },
                            videoPresets = videoPresetsState,
                            activeVideoPresetId = activeVideoPresetIdState,
                            isVideoPresetDirty = !((videoPresetsState.firstOrNull { it.id == activeVideoPresetIdState }
                                ?: videoPresetsState.firstOrNull())?.matchesShaderConfig(shaderConfigState) ?: true),
                            onSelectVideoPreset = { preset ->
                                val updatedCfg = preset.toShaderConfig().copy(hdrOutput = shaderConfigState.hdrOutput)
                                shaderConfigState = updatedCfg
                                shaderPreferences.save(updatedCfg)
                                knobsStore.setKnob("force_gl_pipeline", updatedCfg.forceGlPipeline.toString())
                                videoSurfaceHost?.updateShaderConfig(updatedCfg)
                                videoPresetStore.setActivePresetId(preset.id)
                                videoPresetsState = videoPresetStore.listAll()
                                activeVideoPresetIdState = videoPresetStore.getActivePresetId()
                            },
                            onSaveNewVideoPreset = { name ->
                                videoPresetStore.createCustom(
                                    name = name,
                                    config = shaderConfigState,
                                    activate = true
                                ).onSuccess {
                                    videoPresetsState = videoPresetStore.listAll()
                                    activeVideoPresetIdState = videoPresetStore.getActivePresetId()
                                }
                            }
                        )
                    }

                    if (connectionPhaseState != ConnectionPhase.STREAMING && diagnosisState == null && !isInPipModeState) {
                        NebulaConnectionCockpit(
                            consoleName = consoleName,
                            hostAddress = connectInfo.host,
                            phase = connectionPhaseState,
                            elapsedSeconds = cockpitElapsedSecState,
                            wakeupPacketsSent = wakeupPacketsSentState,
                            retryAttempt = retryAttemptState,
                            maxRetries = MAX_AUTO_RETRIES,
                            onCancel = { cancelAndExit() }
                        )
                    }

                    diagnosisState?.let { diag ->
                        StreamDiagnosticCard(
                            diagnosis = diag,
                            telemetry = telemetryState,
                            onWakeAndReconnect = {
                                diagnosisState = null
                                retryAttemptState = 0
                                startSmartWakeAndConnect(connectInfo)
                            },
                            onRetry = {
                                diagnosisState = null
                                retryAttemptState = 0
                                connectDirectly()
                            },
                            onExportLog = { shareLatestLogFile() },
                            onBackToLobby = { cancelAndExit() }
                        )
                    }

                    if (showQuitDialogState) {
                        StreamQuitDialog(
                            onDismiss = { showQuitDialogState = false },
                            onDisconnectOnly = {
                                showQuitDialogState = false
                                cancelAndExit()
                            },
                            onDisconnectAndSleep = {
                                showQuitDialogState = false
                                intentionalQuit = true
                                viewModel.session.putConsoleToSleepAndShutdown()
                                finish()
                            }
                        )
                    }

                    if (showPinDialogState) {
                        ConsolePinEntryDialog(
                            onDismiss = {
                                showPinDialogState = false
                                cancelAndExit()
                            },
                            onSubmitPin = { pin ->
                                showPinDialogState = false
                                viewModel.session.setLoginPin(pin)
                            }
                        )
                    }

                    if (showRemoteKeyboardState) {
                        RemoteKeyboardDialog(
                            initialText = remoteKeyboardTextState,
                            onDismiss = {
                                showRemoteKeyboardState = false
                                viewModel.session.session?.keyboardReject()
                            },
                            onTextChanged = { txt ->
                                remoteKeyboardTextState = txt
                                viewModel.session.session?.keyboardSetText(txt)
                            },
                            onAccept = { txt ->
                                viewModel.session.session?.keyboardSetText(txt)
                                viewModel.session.session?.keyboardAccept()
                                showRemoteKeyboardState = false
                            }
                        )
                    }
                }
            }
        }

        if (startInStandby && autoWakeEnabled) {
            startSmartWakeAndConnect(connectInfo)
        } else {
            connectDirectly()
        }
    }

    private fun connectDirectly() {
        wakeupJob?.cancel()
        retryJob?.cancel()
        diagnosisState = null
        streamStartElapsedMs = 0L
        connectionPhaseState = ConnectionPhase.CONNECTING_SESSION
        cockpitElapsedSecState = 0
        viewModel.session.resume()
        lifecycleScope.launch {
            while (connectionPhaseState == ConnectionPhase.CONNECTING_SESSION ||
                connectionPhaseState == ConnectionPhase.NEGOTIATING_CRYPTO ||
                connectionPhaseState == ConnectionPhase.WAITING_FIRST_FRAME
            ) {
                delay(1000L)
                cockpitElapsedSecState++
            }
        }
    }

    private fun startSmartWakeAndConnect(connectInfo: ConnectInfo) {
        wakeupJob?.cancel()
        retryJob?.cancel()
        viewModel.session.shutdown()
        diagnosisState = null
        streamStartElapsedMs = 0L
        connectionPhaseState = ConnectionPhase.WAKING_CONSOLE
        cockpitElapsedSecState = 0
        wakeupPacketsSentState = 0

        val dm = wakeupDiscovery ?: DiscoveryManager(applicationContext).also {
            it.active = true
            wakeupDiscovery = it
        }
        dm.resume()

        val cred = parseRegistKeyCredential(connectInfo.registKey)
        wakeupJob = lifecycleScope.launch {
            // Optional PSN cloud wakeup in background
            cloudDuid?.takeIf { it.isNotBlank() }?.let { duid ->
                launch(Dispatchers.IO) {
                    runCatching {
                        val psn = PsnRemoteController(
                            oauthClient = PsnOAuthClient(),
                            profileManager = ProfileManager.create(applicationContext),
                            backend = NativeHolepunchPsnBackend(),
                            caCacheDir = cacheDir
                        )
                        psn.ensureCaBundleExported()
                        psn.wakeConsoleFromStandby(connectInfo.host, connectInfo.registKey, duid, connectInfo.ps5)
                    }
                }
            }

            var readyDetected = false
            var discoveredIp: String? = null
            for (sec in 0 until WAKEUP_MAX_WAIT_SECONDS) {
                cockpitElapsedSecState = sec
                val readyHost = dm.discoveredHosts.value.firstOrNull { h ->
                    h.state == DiscoveryHost.State.READY &&
                        (connectInfo.host.isBlank() || h.hostAddr == connectInfo.host)
                }
                if (readyHost != null) {
                    readyDetected = true
                    discoveredIp = readyHost.hostAddr
                    break
                }

                if (cred != null) {
                    if (connectInfo.host.isNotBlank()) {
                        DiscoveryService.wakeup(null, connectInfo.host, cred, connectInfo.ps5)
                    }
                    val bcast = DiscoveryManager.resolveDirectedBroadcastAddress()
                    if (!bcast.isNullOrBlank() && bcast != connectInfo.host) {
                        DiscoveryService.wakeup(null, bcast, cred, connectInfo.ps5)
                    }
                    wakeupPacketsSentState++
                }
                delay(1100L)
            }

            dm.pause()
            if (readyDetected || (connectInfo.host.isNotBlank() && cockpitElapsedSecState >= 4)) {
                val effectiveIp = discoveredIp?.takeIf { it.isNotBlank() } ?: connectInfo.host
                if (effectiveIp.isNotBlank() && effectiveIp != viewModel.connectInfo.host) {
                    viewModel.session.connectInfo = viewModel.connectInfo.copy(host = effectiveIp)
                }
                connectionPhaseState = ConnectionPhase.CONNECTING_SESSION
                viewModel.session.resume()
            } else {
                diagnosisState = ConnectionErrorClassifier.classify("standby timeout", null)
                connectionPhaseState = ConnectionPhase.DIAGNOSTIC_ERROR
            }
        }
    }

    private fun parseRegistKeyCredential(registKey: ByteArray): ULong? {
        val end = registKey.indexOfFirst { it == 0.toByte() }
        val str = registKey.copyOfRange(0, if (end >= 0) end else registKey.size).toString(StandardCharsets.UTF_8).trim()
        return str.toULongOrNull(16)
    }

    private fun handleSessionFailure(reasonText: String, isFatalAuth: Boolean) {
        viewModel.session.shutdown()
        streamStartElapsedMs = 0L
        val diag = ConnectionErrorClassifier.classify(reasonText, null)

        // If first connect failed with standby/timeout and we haven't tried smart wakeup yet, trigger wakeup!
        if (!hasEverConnected && retryAttemptState == 0 && diag.canWakeAndRetry &&
            intent.getBooleanExtra(EXTRA_AUTO_WAKE_ENABLED, true)
        ) {
            val connectInfo = viewModel.connectInfo
            retryAttemptState = 1
            startSmartWakeAndConnect(connectInfo)
            return
        }

        // Transient network retry up to MAX_AUTO_RETRIES
        val canAutoRetry = !isFatalAuth &&
            !("pin" in reasonText.lowercase()) &&
            !("in use" in reasonText.lowercase()) &&
            retryAttemptState < MAX_AUTO_RETRIES
        if (canAutoRetry) {
            retryAttemptState++
            connectionPhaseState = ConnectionPhase.RETRYING
            val backoffMs = when (retryAttemptState) {
                1 -> 1500L
                2 -> 3000L
                else -> 5000L
            }
            retryJob?.cancel()
            retryJob = lifecycleScope.launch {
                delay(backoffMs)
                connectionPhaseState = ConnectionPhase.CONNECTING_SESSION
                viewModel.session.resume()
            }
            return
        }

        diagnosisState = diag
        connectionPhaseState = ConnectionPhase.DIAGNOSTIC_ERROR
    }

    private fun handleSimulatedFlow(flow: String, param: String?) {
        runOnUiThread {
            when (flow) {
                "cockpit_standby" -> {
                    diagnosisState = null
                    connectionPhaseState = ConnectionPhase.WAKING_CONSOLE
                    cockpitElapsedSecState = 3
                    wakeupPacketsSentState = 4
                }
                "error_card" -> {
                    diagnosisState = ConnectionErrorClassifier.classify(param ?: "standby", null)
                    connectionPhaseState = ConnectionPhase.DIAGNOSTIC_ERROR
                }
                "clear_simulation" -> {
                    diagnosisState = null
                    connectionPhaseState = ConnectionPhase.STREAMING
                }
            }
        }
    }

    private fun shareLatestLogFile() {
        runCatching {
            val latest = viewModel.logManager.files.maxByOrNull { it.file.lastModified() }?.file
            if (latest == null || !latest.exists()) return
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", latest)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "导出会话日志"))
        }
    }

    private fun cancelAndExit() {
        intentionalQuit = true
        setSustainedPerformanceEnabled(false)
        wakeupJob?.cancel()
        retryJob?.cancel()
        keepaliveShutdownJob?.cancel()
        wakeupDiscovery?.dispose()
        viewModel.session.shutdown()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        finish()
    }

    override fun finish() {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        super.finish()
    }

    private fun handleDisconnectRequest() {
        if (prefs.promptSleepOnDisconnect) {
            showQuitDialogState = true
        } else {
            cancelAndExit()
        }
    }

    private fun refreshPhysicalGamepadState() {
        var foundInputGamepad = false
        var foundTouchpad = false
        for (id in InputDevice.getDeviceIds()) {
            val dev = InputDevice.getDevice(id) ?: continue
            if (GamepadDeviceClassifier.isPhysicalGamepad(dev)) {
                foundInputGamepad = true
            }
            if (ControllerTouchpadHelper.isControllerTouchpadDevice(dev)) {
                foundTouchpad = true
            }
        }
        val usbConnected = ::viewModel.isInitialized && viewModel.session.dualSenseTransport.isConnected
        val effectiveGamepadConnected = foundInputGamepad || usbConnected
        val effectiveTouchpadConnected = foundTouchpad || usbConnected
        hasPhysicalGamepadState = effectiveGamepadConnected
        hasControllerTouchpadState = effectiveTouchpadConnected
        if (::viewModel.isInitialized) {
            viewModel.input.clearDeviceProfileCache()
            viewModel.input.refreshMotionSensors()
            viewModel.session.dualSenseTransport.onExternalGamepadStateChanged(effectiveGamepadConnected)
            viewModel.session.refreshConnectedGamepads()
            controllerConnectionState = viewModel.session.dualSenseTransport.buildConnectionSnapshot(
                hasTouchpadDevice = effectiveTouchpadConnected,
                hasGamepadImu = viewModel.input.isUsingExternalGamepadImu
            )
        }
        syncPointerCapture()
    }

    private fun autoEnableMicrophoneIfPermitted() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            runCatching {
                viewModel.session.session?.connectMicrophone()
                viewModel.session.session?.toggleMicrophone(micMutedState)
            }
        }
    }

    private fun sendPsButtonPulse() {
        lifecycleScope.launch {
            viewModel.input.touchControllerState = ControllerState(buttons = ControllerState.BUTTON_PS)
            delay(120L)
            viewModel.input.touchControllerState = ControllerState()
        }
    }

    private fun sendDebugControllerButtonPulse(button: String, durationMs: Long) {
        val bit = when (button.lowercase().trim()) {
            "cross", "x", "a" -> ControllerState.BUTTON_CROSS
            "circle", "moon", "o", "b" -> ControllerState.BUTTON_MOON
            "square", "box" -> ControllerState.BUTTON_BOX
            "triangle", "pyramid" -> ControllerState.BUTTON_PYRAMID
            "dpad_left", "left" -> ControllerState.BUTTON_DPAD_LEFT
            "dpad_right", "right" -> ControllerState.BUTTON_DPAD_RIGHT
            "dpad_up", "up" -> ControllerState.BUTTON_DPAD_UP
            "dpad_down", "down" -> ControllerState.BUTTON_DPAD_DOWN
            "l1" -> ControllerState.BUTTON_L1
            "r1" -> ControllerState.BUTTON_R1
            "l3" -> ControllerState.BUTTON_L3
            "r3" -> ControllerState.BUTTON_R3
            "options" -> ControllerState.BUTTON_OPTIONS
            "share" -> ControllerState.BUTTON_SHARE
            "touchpad" -> ControllerState.BUTTON_TOUCHPAD
            "ps", "home" -> ControllerState.BUTTON_PS
            else -> 0U
        }
        if (bit == 0U) return
        lifecycleScope.launch {
            viewModel.input.touchControllerState = ControllerState(buttons = bit)
            delay(durationMs.coerceIn(40L, 1000L))
            viewModel.input.touchControllerState = ControllerState()
        }
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val bgMode = knobsStore.load().backgroundMode
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(bgMode == "pip" && connectionPhaseState == ConnectionPhase.STREAMING)
        }
        runCatching { setPictureInPictureParams(builder.build()) }
    }

    private fun enterPipSafely() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        runCatching { enterPictureInPictureMode(builder.build()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            if (knobsStore.load().backgroundMode == "pip" && connectionPhaseState == ConnectionPhase.STREAMING) {
                enterPipSafely()
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeState = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            overlayVisibleState = false
        } else {
            hideSystemUI()
            videoSurfaceHost?.activeSurface?.let { viewModel.session.setSurface(it) }
            viewModel.session.session?.requestIdr()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::viewModel.isInitialized) {
            viewModel.input.updateDisplayRotation()
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemUI()
        setSustainedPerformanceEnabled(true)
        if (::viewModel.isInitialized) {
            viewModel.input.updateDisplayRotation()
        }
        keepaliveShutdownJob?.cancel()
        keepaliveShutdownJob = null
        viewModel.session.dualSenseTransport.setDirectUsbEnabled(prefs.dualSenseDirectUsb)
        viewModel.session.dualSenseTransport.setBluetoothTriggerHapticsEnabled(prefs.bluetoothTriggerHaptics)
        viewModel.session.dualSenseTransport.rumbleEnabled = prefs.rumbleEnabled
        viewModel.session.dualSenseTransport.setHapticsGain(prefs.rumbleGain)
        refreshPhysicalGamepadState()
        videoSurfaceHost?.onResume()
        if (viewModel.session.session != null) {
            videoSurfaceHost?.activeSurface?.let { viewModel.session.setSurface(it) }
            viewModel.session.session?.requestIdr()
        } else if (!intentionalQuit &&
            diagnosisState == null &&
            wakeupJob?.isActive != true &&
            (connectionPhaseState == ConnectionPhase.STREAMING ||
                connectionPhaseState == ConnectionPhase.WAITING_FIRST_FRAME ||
                connectionPhaseState == ConnectionPhase.CONNECTING_SESSION)
        ) {
            viewModel.session.resume()
        }
        updatePipParams()
        syncPointerCapture()
    }

    private fun resetTransientInputAndHaptics() {
        if (::viewModel.isInitialized) {
            viewModel.input.resetAllInputStates()
            viewModel.session.dualSenseTransport.sendRumble(0u, 0u)
            viewModel.session.dualSenseTransport.stopRumbleAndClearTriggers()
        }
    }

    override fun onPause() {
        super.onPause()
        resetTransientInputAndHaptics()
        val bgMode = knobsStore.load().backgroundMode
        val keepAlivePip = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode) ||
            bgMode == "pip"
        if (keepAlivePip) {
            return
        }
        if (bgMode == "keepalive_60s") {
            keepaliveShutdownJob?.cancel()
            keepaliveShutdownJob = lifecycleScope.launch {
                delay(60_000L)
                videoSurfaceHost?.onPause()
                setSustainedPerformanceEnabled(false)
                viewModel.session.pause()
            }
            return
        }
        videoSurfaceHost?.onPause()
        setSustainedPerformanceEnabled(false)
        viewModel.session.pause()
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) {
            return
        }
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode
        if (inPip) {
            return
        }
        resetTransientInputAndHaptics()
        val bgMode = knobsStore.load().backgroundMode
        if (bgMode == "keepalive_60s") {
            videoSurfaceHost?.onPause()
            setSustainedPerformanceEnabled(false)
            if (keepaliveShutdownJob == null) {
                keepaliveShutdownJob = lifecycleScope.launch {
                    delay(60_000L)
                    viewModel.session.pause()
                }
            }
            return
        }
        videoSurfaceHost?.onPause()
        setSustainedPerformanceEnabled(false)
        viewModel.session.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        setSustainedPerformanceEnabled(false)
        if (isFinishing) {
            applyPreferredDisplayModeForRefreshRate(0f)
        }
        resetTransientInputAndHaptics()
        ChiakiDebugBridge.detachStreamHost(this)
        wakeupJob?.cancel()
        retryJob?.cancel()
        keepaliveShutdownJob?.cancel()
        wakeupDiscovery?.dispose()
        runCatching { inputManager.unregisterInputDeviceListener(inputDeviceListener) }
        videoSurfaceHost?.release()
        if (isFinishing) {
            viewModel.session.shutdown()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemUI()
        } else if (::viewModel.isInitialized) {
            viewModel.input.resetPhysicalGamepadState()
            viewModel.input.touchControllerState = ControllerState()
        }
        syncPointerCapture()
    }

    private fun isGameplayInputActive(): Boolean =
        connectionPhaseState == ConnectionPhase.STREAMING &&
            !isEditLayoutModeState &&
            !overlayVisibleState &&
            !showQuitDialogState &&
            !showPinDialogState &&
            !showRemoteKeyboardState

    private fun shouldCapturePointer(): Boolean =
        hasWindowFocus() &&
            !isInPipModeState &&
            isGameplayInputActive() &&
            (hasPhysicalGamepadState || hasControllerTouchpadState || !effectiveVirtualPadVisible)

    private fun fallbackInputWidth(): Float =
        (videoSurfaceHost?.width?.takeIf { it > 0 } ?: window.decorView.width).toFloat()

    private fun fallbackInputHeight(): Float =
        (videoSurfaceHost?.height?.takeIf { it > 0 } ?: window.decorView.height).toFloat()

    private fun enableUnbufferedInputDispatch(target: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { target.requestUnbufferedDispatch(InputDevice.SOURCE_ANY) }
        }
    }

    private fun setSustainedPerformanceEnabled(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { window.setSustainedPerformanceMode(enabled) }
        }
    }

    private fun getOrCreateRefreshRateController(host: VideoSurfaceHost): DynamicRefreshRateController {
        return refreshRateController ?: DynamicRefreshRateController(host.getSupportedRefreshRates()).also { ctrl ->
            ctrl.onTargetRefreshRateChanged = { targetHz ->
                applyPreferredDisplayModeForRefreshRate(targetHz)
            }
            refreshRateController = ctrl
        }
    }

    private fun applyPreferredDisplayModeForRefreshRate(targetHz: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val applyBlock: () -> Unit = {
            runCatching {
                val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    display
                } else {
                    @Suppress("DEPRECATION")
                    windowManager.defaultDisplay
                } ?: return@runCatching
                val attrs = window.attributes
                if (targetHz <= 0f) {
                    if (attrs.preferredDisplayModeId != 0) {
                        attrs.preferredDisplayModeId = 0
                        window.attributes = attrs
                    }
                    return@runCatching
                }
                val currentMode = activeDisplay.mode
                val bestMode = activeDisplay.supportedModes
                    .filter {
                        it.physicalWidth == currentMode.physicalWidth &&
                            it.physicalHeight == currentMode.physicalHeight
                    }
                    .minByOrNull { kotlin.math.abs(it.refreshRate - targetHz) }
                if (bestMode != null &&
                    kotlin.math.abs(bestMode.refreshRate - targetHz) <= 2.5f &&
                    attrs.preferredDisplayModeId != bestMode.modeId
                ) {
                    attrs.preferredDisplayModeId = bestMode.modeId
                    window.attributes = attrs
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyBlock()
        } else {
            runOnUiThread(applyBlock)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            runCatching { window.decorView.requestUnbufferedDispatch(ev) }
        }
        val src = ev.source
        val isTouchscreenOrStylus =
            (src and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN ||
            (src and InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS
        if (!isTouchscreenOrStylus && ::viewModel.isInitialized && viewModel.input.isControllerTouchpadEvent(ev)) {
            val isRawTouchpad = (src and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
            if (isRawTouchpad || isGameplayInputActive()) {
                viewModel.input.onControllerTouchpadEvent(ev, fallbackInputWidth(), fallbackInputHeight())
                if (shouldCapturePointer() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && videoSurfaceHost?.hasPointerCapture() == false) {
                    syncPointerCapture()
                }
                return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            runCatching { window.decorView.requestUnbufferedDispatch(ev) }
        }
        if (::viewModel.isInitialized) {
            val isRawTouchpad = (ev.source and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
            if (isRawTouchpad || (isGameplayInputActive() && viewModel.input.isControllerTouchpadEvent(ev))) {
                viewModel.input.onControllerTouchpadEvent(ev, fallbackInputWidth(), fallbackInputHeight())
                if (shouldCapturePointer() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && videoSurfaceHost?.hasPointerCapture() == false) {
                    syncPointerCapture()
                }
                return true
            }
            val isJoystickOrMouse =
                (ev.source and InputDevice.SOURCE_CLASS_JOYSTICK) == InputDevice.SOURCE_CLASS_JOYSTICK ||
                (ev.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
                (ev.source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
            if (isGameplayInputActive() && isJoystickOrMouse) {
                if (viewModel.input.onGenericMotionEvent(ev, fallbackInputWidth(), fallbackInputHeight())) {
                    return true
                }
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun syncPointerCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val host = videoSurfaceHost ?: return
        if (shouldCapturePointer()) {
            if (!host.hasFocus()) {
                host.requestFocus()
            }
            if (!host.hasPointerCapture()) {
                runCatching { host.requestPointerCapture() }
            }
            if (!host.hasPointerCapture()) {
                host.post {
                    if (!isDestroyed && !isFinishing && shouldCapturePointer()) {
                        if (!host.hasFocus()) host.requestFocus()
                        if (!host.hasPointerCapture()) {
                            runCatching { host.requestPointerCapture() }
                        }
                    }
                }
                host.postDelayed({
                    if (!isDestroyed && !isFinishing && shouldCapturePointer()) {
                        if (!host.hasFocus()) host.requestFocus()
                        if (!host.hasPointerCapture()) {
                            runCatching { host.requestPointerCapture() }
                        }
                    }
                }, 120L)
            }
        } else {
            if (host.hasPointerCapture()) {
                runCatching { host.releasePointerCapture() }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::viewModel.isInitialized) {
            val hasModalDialog = showQuitDialogState || showPinDialogState || showRemoteKeyboardState
            when (
                StreamInputRoutingPolicy.resolveKeyRoute(
                    isGameplayActive = isGameplayInputActive(),
                    overlayVisible = overlayVisibleState,
                    hasModalDialog = hasModalDialog,
                    keyCode = event.keyCode
                )
            ) {
                StreamInputRoutingPolicy.KeyRoute.SEND_TO_GAMEPLAY -> {
                    if (viewModel.input.dispatchKeyEvent(event)) return true
                }
                StreamInputRoutingPolicy.KeyRoute.DISMISS_OVERLAY -> {
                    if (event.action == KeyEvent.ACTION_UP) {
                        overlayVisibleState = false
                    }
                    return true
                }
                StreamInputRoutingPolicy.KeyRoute.PASS_TO_UI -> {
                    return super.dispatchKeyEvent(event)
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (::viewModel.isInitialized && viewModel.input.onGenericMotionEvent(event, fallbackInputWidth(), fallbackInputHeight())) return true
        return super.onGenericMotionEvent(event)
    }

    private fun hideSystemUI() {
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }
}
