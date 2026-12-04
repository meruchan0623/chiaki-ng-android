// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.stream

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.controller.ErgonomicTouchGeometry
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.ShaderPreferences
import com.metallic.chiaki.render.VideoSurfaceHost
import com.metallic.chiaki.session.StreamStateConnected
import com.metallic.chiaki.session.StreamStateLoginPinRequest
import com.metallic.chiaki.session.StreamStateQuit
import com.metallic.chiaki.ui.stream.ConsolePinEntryDialog
import com.metallic.chiaki.ui.stream.ErgonomicTouchGamepad
import com.metallic.chiaki.ui.stream.StreamHudOverlay
import com.metallic.chiaki.ui.stream.StreamQuitDialog
import com.metallic.chiaki.ui.stream.StreamTelemetryStats
import com.metallic.chiaki.ui.stream.TouchLayoutConfig
import com.metallic.chiaki.ui.stream.TouchLayoutPreferences
import com.metallic.chiaki.ui.theme.ChiakiTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min

class StreamActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CONNECT_INFO = "connect_info"
    }

    private lateinit var viewModel: StreamViewModel
    private lateinit var shaderPreferences: ShaderPreferences
    private lateinit var touchLayoutPreferences: TouchLayoutPreferences
    private lateinit var insetsController: WindowInsetsControllerCompat
    private lateinit var inputManager: InputManager
    private var videoSurfaceHost: VideoSurfaceHost? = null

    private var shaderConfigState by mutableStateOf(ShaderConfig())
    private var touchLayoutState by mutableStateOf(TouchLayoutConfig.default())
    private var isEditLayoutModeState by mutableStateOf(false)
    private var telemetryState by mutableStateOf(StreamTelemetryStats())
    private var showDebugHudState by mutableStateOf(true)
    private var overlayVisibleState by mutableStateOf(false)
    private var hasPhysicalGamepadState by mutableStateOf(false)
    private var userVirtualPadOverrideState by mutableStateOf<Boolean?>(null)
    private var touchpadOnlyState by mutableStateOf(false)
    private var showQuitDialogState by mutableStateOf(false)
    private var showPinDialogState by mutableStateOf(false)

    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshPhysicalGamepadState()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshPhysicalGamepadState()
        override fun onInputDeviceChanged(deviceId: Int) = refreshPhysicalGamepadState()
    }

    private val effectiveVirtualPadVisible: Boolean
        get() = ErgonomicTouchGeometry.resolveVirtualPadVisible(
            hasPhysicalGamepad = hasPhysicalGamepadState,
            userOverride = userVirtualPadOverrideState
        )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val connectInfo = IntentCompat.getParcelableExtra(intent, EXTRA_CONNECT_INFO, ConnectInfo::class.java)
        if (connectInfo == null) {
            finish()
            return
        }

        val prefs = Preferences(this)
        shaderPreferences = ShaderPreferences(this)
        shaderConfigState = shaderPreferences.load()
        touchLayoutPreferences = TouchLayoutPreferences(this)
        touchLayoutState = touchLayoutPreferences.load()

        inputManager = getSystemService(Context.INPUT_SERVICE) as InputManager
        refreshPhysicalGamepadState()
        inputManager.registerInputDeviceListener(inputDeviceListener, Handler(Looper.getMainLooper()))

        viewModel = ViewModelProvider(this, viewModelFactory {
            StreamViewModel(application, connectInfo)
        })[StreamViewModel::class.java]

        viewModel.input.observe(this)
        viewModel.session.dualSenseTransport.onExternalGamepadStateChanged(hasPhysicalGamepadState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = false
        insetsController.isAppearanceLightNavigationBars = false
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        viewModel.touchpadOnlyEnabled.observe(this) { enabled ->
            touchpadOnlyState = enabled == true
        }
        viewModel.session.state.observe(this) { state ->
            when (state) {
                is StreamStateQuit -> finish()
                is StreamStateLoginPinRequest -> showPinDialogState = true
                is StreamStateConnected -> autoEnableMicrophoneIfPermitted()
                else -> Unit
            }
        }

        onBackPressedDispatcher.addCallback(this) {
            if (overlayVisibleState) {
                overlayVisibleState = false
            } else {
                handleDisconnectRequest()
            }
        }

        setContent {
            ChiakiTheme {
                val virtualPadVisible = effectiveVirtualPadVisible

                LaunchedEffect(virtualPadVisible, overlayVisibleState, showQuitDialogState, showPinDialogState) {
                    syncPointerCapture()
                }
                LaunchedEffect(Unit) {
                    while (true) {
                        val stats = viewModel.session.session?.getStats()
                        val totalPkts = (stats?.packetsReceived ?: 0L) + (stats?.packetsLost ?: 0L)
                        val lossPct = if (totalPkts > 0L) {
                            (stats?.packetsLost ?: 0L) * 100.0 / totalPkts
                        } else 0.0
                        val codecName = connectInfo.videoProfile.codec.name
                            .removePrefix("CODEC_")
                            .replace("_", " ")
                        telemetryState = StreamTelemetryStats(
                            rttMs = ((stats?.rttUs ?: 0L) / 1000L).toInt().coerceAtLeast(0),
                            packetLossPercent = lossPct,
                            packetsLost = stats?.packetsLost ?: 0L,
                            bitrateMbps = connectInfo.videoProfile.bitrate / 1000.0,
                            resolutionHeight = connectInfo.videoProfile.height,
                            fps = connectInfo.videoProfile.maxFPS,
                            codecLabel = codecName
                        )
                        delay(1000L)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .clickable(
                            enabled = !virtualPadVisible,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            overlayVisibleState = !overlayVisibleState
                        }
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            VideoSurfaceHost(ctx).also { host ->
                                videoSurfaceHost = host
                                host.isFocusable = true
                                host.isFocusableInTouchMode = true
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    host.setOnCapturedPointerListener { _, event ->
                                        val isPointerOrTouchpad =
                                            (event.source and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD ||
                                            (event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
                                            (event.source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
                                        if (isPointerOrTouchpad) {
                                            viewModel.input.onGenericMotionEvent(event)
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                }
                                host.setVideoSize(
                                    connectInfo.videoProfile.width,
                                    connectInfo.videoProfile.height
                                )
                                host.onSurfaceReady = { surface ->
                                    viewModel.session.session?.setSurface(surface)
                                }
                                host.updateShaderConfig(shaderConfigState)
                                host.post { syncPointerCapture() }
                            }
                        },
                        update = { host ->
                            host.updateShaderConfig(shaderConfigState)
                        }
                    )

                    if (virtualPadVisible || isEditLayoutModeState) {
                        ErgonomicTouchGamepad(
                            layoutConfig = touchLayoutState,
                            isEditMode = isEditLayoutModeState,
                            touchpadOnly = touchpadOnlyState,
                            swapCrossMoon = prefs.swapCrossMoon,
                            buttonHapticEnabled = prefs.buttonHapticEnabled,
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

                    StreamHudOverlay(
                        visible = overlayVisibleState && !isEditLayoutModeState,
                        hasPhysicalGamepad = hasPhysicalGamepadState,
                        virtualPadEnabled = virtualPadVisible || isEditLayoutModeState,
                        touchpadOnlyEnabled = touchpadOnlyState,
                        shaderConfig = shaderConfigState,
                        telemetry = telemetryState,
                        showDebugHud = showDebugHudState,
                        onDismiss = { overlayVisibleState = false },
                        onToggleVirtualPad = {
                            val next = !virtualPadVisible
                            userVirtualPadOverrideState = next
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
                        onUpdateShader = { cfg ->
                            shaderConfigState = cfg
                            shaderPreferences.save(cfg)
                            videoSurfaceHost?.updateShaderConfig(cfg)
                        },
                        onToggleDebugHud = { enabled -> showDebugHudState = enabled },
                        onRequestQuit = {
                            overlayVisibleState = false
                            handleDisconnectRequest()
                        }
                    )

                    if (showQuitDialogState) {
                        StreamQuitDialog(
                            onDismiss = { showQuitDialogState = false },
                            onDisconnectOnly = {
                                showQuitDialogState = false
                                viewModel.session.shutdown()
                                finish()
                            },
                            onDisconnectAndSleep = {
                                showQuitDialogState = false
                                viewModel.session.putConsoleToSleepAndShutdown()
                                finish()
                            }
                        )
                    }

                    if (showPinDialogState) {
                        ConsolePinEntryDialog(
                            onDismiss = {
                                showPinDialogState = false
                                viewModel.session.shutdown()
                                finish()
                            },
                            onSubmitPin = { pin ->
                                showPinDialogState = false
                                viewModel.session.setLoginPin(pin)
                            }
                        )
                    }
                }
            }
        }
    }

    private fun handleDisconnectRequest() {
        if (Preferences(this).promptSleepOnDisconnect) {
            showQuitDialogState = true
        } else {
            viewModel.session.shutdown()
            finish()
        }
    }

    private fun refreshPhysicalGamepadState() {
        val found = InputDevice.getDeviceIds().any { id ->
            val dev = InputDevice.getDevice(id) ?: return@any false
            val src = dev.sources
            ((src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) &&
                !dev.isVirtual
        }
        hasPhysicalGamepadState = found
        if (::viewModel.isInitialized) {
            viewModel.session.dualSenseTransport.onExternalGamepadStateChanged(found)
        }
    }

    private fun autoEnableMicrophoneIfPermitted() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            runCatching {
                viewModel.session.session?.connectMicrophone()
                viewModel.session.session?.toggleMicrophone(false)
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

    override fun onResume() {
        super.onResume()
        hideSystemUI()
        refreshPhysicalGamepadState()
        videoSurfaceHost?.onResume()
        viewModel.session.resume()
    }

    override fun onPause() {
        super.onPause()
        videoSurfaceHost?.onPause()
        viewModel.session.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { inputManager.unregisterInputDeviceListener(inputDeviceListener) }
        videoSurfaceHost?.release()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemUI()
        }
        syncPointerCapture()
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if ((ev.source and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD) {
            viewModel.input.onGenericMotionEvent(ev)
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun syncPointerCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val host = videoSurfaceHost ?: return
        val shouldCapture = hasWindowFocus() &&
            !effectiveVirtualPadVisible &&
            !overlayVisibleState &&
            !showQuitDialogState &&
            !showPinDialogState
        if (shouldCapture) {
            if (!host.hasFocus()) host.requestFocus()
            if (!host.hasPointerCapture()) {
                runCatching { host.requestPointerCapture() }
            }
        } else {
            if (host.hasPointerCapture()) {
                runCatching { host.releasePointerCapture() }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (viewModel.input.dispatchKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (viewModel.input.onGenericMotionEvent(event)) return true
        return super.onGenericMotionEvent(event)
    }

    private fun hideSystemUI() {
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }
}
