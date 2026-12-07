// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.hardware.Sensor
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.metallic.chiaki.R
import com.metallic.chiaki.common.ConsoleMetadataStore
import com.metallic.chiaki.common.ConsoleQualityPreset
import com.metallic.chiaki.common.LogManager
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.common.PsnCloudHostRecord
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.common.applyImportedAuxSettings
import com.metallic.chiaki.common.deserializeSettingsFromJson
import com.metallic.chiaki.common.exportAllSettings
import com.metallic.chiaki.common.fileProviderAuthority
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.controller.ControllerConnectionResolver
import com.metallic.chiaki.controller.ControllerConnectionSnapshot
import com.metallic.chiaki.controller.ControllerMappingTable
import com.metallic.chiaki.controller.ControllerProfile
import com.metallic.chiaki.controller.ControllerTouchpadHelper
import com.metallic.chiaki.controller.GamepadDeviceClassifier
import com.metallic.chiaki.manualconsole.EditManualConsoleActivity
import com.metallic.chiaki.regist.RegistActivity
import com.metallic.chiaki.remote.NativeHolepunchPsnBackend
import com.metallic.chiaki.remote.PsnOAuthClient
import com.metallic.chiaki.remote.PsnRemoteController
import com.metallic.chiaki.render.BuiltInVideoPresets
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.ShaderPreferences
import com.metallic.chiaki.render.VideoPreset
import com.metallic.chiaki.render.VideoPresetStore
import com.metallic.chiaki.render.VideoStreamParams
import com.metallic.chiaki.runtime.RuntimeKnobsStore
import com.metallic.chiaki.ui.regist.PsnWebLoginActivity
import com.metallic.chiaki.ui.settings.SettingsScreen
import com.metallic.chiaki.ui.settings.SettingsUiState
import com.metallic.chiaki.ui.theme.ChiakiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SettingsActivity : AppCompatActivity() {

    private lateinit var preferences: Preferences
    private lateinit var shaderPreferences: ShaderPreferences
    private lateinit var profileManager: ProfileManager
    private lateinit var psnController: PsnRemoteController
    private lateinit var knobsStore: RuntimeKnobsStore
    private lateinit var metadataStore: ConsoleMetadataStore
    private lateinit var logManager: LogManager
    private lateinit var videoPresetStore: VideoPresetStore
    private lateinit var inputManager: InputManager

    private var uiState by mutableStateOf(SettingsUiState())

    private val controllerDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshConnectedControllerUi()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshConnectedControllerUi()
        override fun onInputDeviceChanged(deviceId: Int) = refreshConnectedControllerUi()
    }

    private val usbHotplugReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == UsbManager.ACTION_USB_DEVICE_ATTACHED ||
                action == UsbManager.ACTION_USB_DEVICE_DETACHED
            ) {
                refreshConnectedControllerUi()
            }
        }
    }
    private var usbReceiverRegistered = false

    private val psnLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val accountId = result.data?.getStringExtra(PsnWebLoginActivity.EXTRA_PSN_ACCOUNT_ID)
                ?: profileManager.getProfileSettings().psnAccountId
            uiState = uiState.copy(
                psnAccountId = accountId,
                statusMessage = if (accountId != null) {
                    getString(R.string.settings_psn_signed_in_as, accountId)
                } else {
                    getString(R.string.settings_psn_login_hint)
                }
            )
            discoverPsnCloudHosts()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        preferences = Preferences(this)
        shaderPreferences = ShaderPreferences(this)
        profileManager = ProfileManager.create(this)
        knobsStore = RuntimeKnobsStore(this)
        knobsStore.applyToNative()
        metadataStore = ConsoleMetadataStore(this)
        logManager = LogManager(this)
        videoPresetStore = VideoPresetStore(this)
        inputManager = getSystemService(Context.INPUT_SERVICE) as InputManager
        inputManager.registerInputDeviceListener(controllerDeviceListener, Handler(Looper.getMainLooper()))
        runCatching {
            val usbFilter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(this, usbHotplugReceiver, usbFilter, ContextCompat.RECEIVER_EXPORTED)
            usbReceiverRegistered = true
        }
        psnController = PsnRemoteController(
            oauthClient = PsnOAuthClient(),
            profileManager = profileManager,
            backend = NativeHolepunchPsnBackend(),
            caCacheDir = cacheDir
        )

        refreshUiStateFromStores()

        lifecycleScope.launch {
            getDatabase(this@SettingsActivity).registeredHostDao().getAll().collect { hosts ->
                uiState = uiState.copy(registeredHosts = hosts)
            }
        }

        setContent {
            ChiakiTheme {
                SettingsScreen(
                    state = uiState,
                    onBack = { finish() },
                    onUpdateShader = { cfg ->
                        shaderPreferences.save(cfg)
                        knobsStore.setKnob("force_gl_pipeline", cfg.forceGlPipeline.toString())
                        uiState = uiState.copy(
                            shaderConfig = cfg,
                            isVideoPresetDirty = videoPresetStore.isDirty(cfg)
                        )
                    },
                    onSelectResolution = { res ->
                        preferences.resolution = res
                        syncActiveProfile()
                        uiState = uiState.copy(resolution = res)
                    },
                    onSelectFps = { fps ->
                        preferences.fps = fps
                        syncActiveProfile()
                        uiState = uiState.copy(fps = fps)
                    },
                    onSelectCodec = { codec ->
                        preferences.codec = codec
                        if (codec == Preferences.Codec.CODEC_H265_HDR) {
                            val updatedShader = uiState.shaderConfig.copy(hdrOutput = true)
                            shaderPreferences.save(updatedShader)
                            uiState = uiState.copy(shaderConfig = updatedShader)
                        }
                        syncActiveProfile()
                        uiState = uiState.copy(codec = codec)
                    },
                    onChangeBitrate = { kbps ->
                        preferences.bitrate = kbps
                        syncActiveProfile()
                        uiState = uiState.copy(bitrateKbps = kbps)
                    },
                    onChangeAudioBuffer = { buf ->
                        preferences.audioBufferSize = buf
                        syncActiveProfile()
                        uiState = uiState.copy(audioBufferSize = buf)
                    },
                    onApplyScenarioPreset = { preset -> applyScenarioPreset(preset) },
                    onSelectLowLatencyMode = { mode ->
                        knobsStore.setKnob("low_latency_mode", mode)
                        uiState = uiState.copy(lowLatencyMode = knobsStore.load().lowLatencyMode)
                    },
                    onSelectOboeSharingMode = { mode ->
                        knobsStore.setKnob("oboe_sharing_mode", mode)
                        uiState = uiState.copy(oboeSharingMode = knobsStore.load().oboeSharingMode)
                    },
                    onChangeAudioPrefillFrames = { frames ->
                        knobsStore.setKnob("audio_prefill_frames", frames.toString())
                        uiState = uiState.copy(audioPrefillFrames = knobsStore.load().audioPrefillFrames)
                    },
                    onSelectBackgroundMode = { mode ->
                        preferences.backgroundMode = mode
                        knobsStore.setKnob("background_mode", mode)
                        syncActiveProfile()
                        uiState = uiState.copy(backgroundMode = knobsStore.load().backgroundMode)
                    },
                    onToggleLogVerbose = { enabled ->
                        preferences.logVerbose = enabled
                        syncActiveProfile()
                        uiState = uiState.copy(logVerbose = enabled)
                    },
                    onToggleSwapCrossMoon = { enabled ->
                        preferences.swapCrossMoon = enabled
                        syncActiveProfile()
                        uiState = uiState.copy(swapCrossMoon = enabled)
                    },
                    onToggleButtonHaptic = { enabled ->
                        preferences.buttonHapticEnabled = enabled
                        syncActiveProfile()
                        uiState = uiState.copy(buttonHapticEnabled = enabled)
                    },
                    onToggleMotion = { enabled ->
                        preferences.motionEnabled = enabled
                        syncActiveProfile()
                        uiState = uiState.copy(motionEnabled = enabled)
                    },
                    onToggleDualSenseUsb = { enabled ->
                        preferences.dualSenseDirectUsb = enabled
                        syncActiveProfile()
                        val snap = detectControllerSnapshot()
                        uiState = uiState.copy(
                            dualSenseDirectUsb = enabled,
                            controllerConnectionSummary = snap.formatShortStatus(),
                            controllerTransportBadge = snap.transport.name
                        )
                    },
                    onToggleBluetoothTriggerHaptics = { enabled ->
                        preferences.bluetoothTriggerHaptics = enabled
                        syncActiveProfile()
                        val snap = detectControllerSnapshot()
                        uiState = uiState.copy(
                            bluetoothTriggerHaptics = enabled,
                            controllerConnectionSummary = snap.formatShortStatus(),
                            controllerTransportBadge = snap.transport.name
                        )
                    },
                    onChangeRumbleGain = { gain ->
                        preferences.rumbleGain = gain
                        syncActiveProfile()
                        uiState = uiState.copy(rumbleGain = preferences.rumbleGain)
                    },
                    onToggleStreamerMode = { enabled ->
                        preferences.streamerMode = enabled
                        syncActiveProfile()
                        uiState = uiState.copy(streamerMode = enabled)
                    },
                    onToggleMenuShortcut = { enabled ->
                        preferences.menuShortcutEnabled = enabled
                        syncActiveProfile()
                        uiState = uiState.copy(menuShortcutEnabled = enabled)
                    },
                    onTogglePromptSleepOnDisconnect = { enabled ->
                        preferences.promptSleepOnDisconnect = enabled
                        syncActiveProfile()
                        uiState = uiState.copy(promptSleepOnDisconnect = enabled)
                    },
                    onDeleteRegisteredHost = { host -> deleteHost(host) },
                    onOpenRegister = {
                        startActivity(Intent(this, RegistActivity::class.java))
                    },
                    onOpenManualConsole = {
                        startActivity(Intent(this, EditManualConsoleActivity::class.java))
                    },
                    onSelectProfile = { profileName ->
                        syncActiveProfile()
                        if (profileManager.setCurrentProfile(profileName)) {
                            val settings = profileManager.getProfileSettings(profileName)
                            preferences.applyProfileSettings(settings)
                            refreshUiStateFromStores(
                                statusMessage = getString(R.string.settings_profile_switched, profileName)
                            )
                        }
                    },
                    onCreateProfile = {
                        syncActiveProfile()
                        val nextName = "Profile ${profileManager.listProfiles().size + 1}"
                        val initialSettings = preferences.toProfileSettings()
                        if (profileManager.createProfile(nextName, initialSettings)) {
                            profileManager.setCurrentProfile(nextName)
                            refreshUiStateFromStores(
                                statusMessage = getString(R.string.settings_profile_created, nextName)
                            )
                        }
                    },
                    onExportConfig = { exportConfigJson() },
                    onImportConfig = { importConfigJson() },
                    onShareLogFile = { filename -> shareLogFile(filename) },
                    onOpenPsnLogin = { launchPsnLogin() },
                    onRefreshPsnToken = { refreshPsnToken() },
                    onDiscoverPsnCloudHosts = { discoverPsnCloudHosts() },
                    onWakePsnCloudHost = { duid -> wakePsnCloudHost(duid) },
                    onSelectRefreshRatePolicy = { policy ->
                        knobsStore.setKnob("refresh_rate_policy", policy)
                        uiState = uiState.copy(refreshRatePolicy = knobsStore.load().refreshRatePolicy)
                    },
                    onSelectVideoPreset = { preset -> applyVideoPreset(preset) },
                    onSaveOverwriteVideoPreset = { preset -> saveOverwriteVideoPreset(preset) },
                    onSaveAsNewVideoPreset = { name, subtitle, includeStream ->
                        saveAsNewVideoPreset(name, subtitle, includeStream)
                    },
                    onRenameVideoPreset = { preset, newName, newSubtitle ->
                        renameVideoPreset(preset, newName, newSubtitle)
                    },
                    onDuplicateVideoPreset = { preset, newName ->
                        duplicateVideoPreset(preset, newName)
                    },
                    onDeleteVideoPreset = { preset -> deleteVideoPreset(preset) },
                    onResetVideoPreset = { preset -> applyVideoPreset(preset) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshConnectedControllerUi()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::inputManager.isInitialized) {
            runCatching { inputManager.unregisterInputDeviceListener(controllerDeviceListener) }
        }
        if (usbReceiverRegistered) {
            runCatching { unregisterReceiver(usbHotplugReceiver) }
            usbReceiverRegistered = false
        }
    }

    private fun detectControllerSnapshot(): ControllerConnectionSnapshot {
        val systemProfiles = mutableListOf<ControllerProfile>()
        var hasTouchpad = false
        var hasGamepadImu = false
        for (id in InputDevice.getDeviceIds()) {
            val dev = InputDevice.getDevice(id) ?: continue
            if (GamepadDeviceClassifier.isPhysicalGamepad(dev)) {
                systemProfiles.add(ControllerMappingTable.resolve(dev))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching {
                        if (dev.sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null) {
                            hasGamepadImu = true
                        }
                    }
                }
            }
            if (ControllerTouchpadHelper.isControllerTouchpadDevice(dev)) {
                hasTouchpad = true
            }
        }
        val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager
        val usbDualSense = usbManager?.deviceList?.values?.firstOrNull {
            ControllerMappingTable.isDualSense(it.vendorId, it.productId)
        }
        val usbActive = preferences.dualSenseDirectUsb && usbDualSense != null
        val usbProfile = usbDualSense?.let {
            ControllerMappingTable.resolve(it.vendorId, it.productId, it.productName ?: "Sony DualSense")
        }
        return ControllerConnectionResolver.resolve(
            usbConnected = usbActive,
            usbProfile = usbProfile,
            systemGamepads = systemProfiles,
            hasTouchpadDevice = hasTouchpad,
            hasGamepadImu = hasGamepadImu,
            hapticsMode = if (usbActive) "usb_hid" else if (systemProfiles.isNotEmpty()) "bt_dual_motor_waveform" else "phone_lra",
            triggerMode = if (usbActive) "usb_hid" else if (systemProfiles.any { it.supportsAdaptiveTriggers } && preferences.bluetoothTriggerHaptics) "bluetooth_haptic_synth" else "none"
        )
    }

    private fun refreshConnectedControllerUi() {
        val snap = detectControllerSnapshot()
        uiState = uiState.copy(
            controllerConnectionSummary = snap.formatShortStatus(),
            controllerTransportBadge = snap.transport.name
        )
    }

    private fun refreshUiStateFromStores(statusMessage: String? = null) {
        val activeProfile = profileManager.getCurrentProfile()
        val activeProfileSettings = profileManager.getProfileSettings(activeProfile)
        val knobs = knobsStore.load()
        val shaderCfg = shaderPreferences.load()
        val controllerSnap = detectControllerSnapshot()
        uiState = uiState.copy(
            shaderConfig = shaderCfg,
            resolution = preferences.resolution,
            fps = preferences.fps,
            codec = preferences.codec,
            bitrateKbps = preferences.bitrate ?: 15000,
            audioBufferSize = preferences.audioBufferSize,
            logVerbose = preferences.logVerbose,
            swapCrossMoon = preferences.swapCrossMoon,
            buttonHapticEnabled = preferences.buttonHapticEnabled,
            motionEnabled = preferences.motionEnabled,
            dualSenseDirectUsb = preferences.dualSenseDirectUsb,
            bluetoothTriggerHaptics = preferences.bluetoothTriggerHaptics,
            rumbleGain = preferences.rumbleGain,
            streamerMode = preferences.streamerMode,
            menuShortcutEnabled = preferences.menuShortcutEnabled,
            promptSleepOnDisconnect = preferences.promptSleepOnDisconnect,
            backgroundMode = knobs.backgroundMode,
            lowLatencyMode = knobs.lowLatencyMode,
            oboeSharingMode = knobs.oboeSharingMode,
            audioPrefillFrames = knobs.audioPrefillFrames,
            refreshRatePolicy = knobs.refreshRatePolicy,
            videoPresets = videoPresetStore.listAll(),
            activeVideoPresetId = videoPresetStore.getActivePresetId(),
            isVideoPresetDirty = videoPresetStore.isDirty(shaderCfg),
            profiles = profileManager.listProfiles(),
            activeProfile = activeProfile,
            psnAccountId = activeProfileSettings.psnAccountId,
            psnCloudHosts = metadataStore.cloudHostsFlow.value.map { "${it.name} (${it.duid})" },
            recentLogFiles = logManager.files.map { it.filename },
            statusMessage = statusMessage,
            controllerConnectionSummary = controllerSnap.formatShortStatus(),
            controllerTransportBadge = controllerSnap.transport.name
        )
    }

    private fun syncActiveProfile() {
        val active = profileManager.getCurrentProfile()
        val existing = profileManager.getProfileSettings(active)
        profileManager.saveProfileSettings(active, preferences.toProfileSettings(existing))
    }

    private fun applyVideoPreset(preset: VideoPreset) {
        val currentHdr = uiState.shaderConfig.hdrOutput
        val targetShader = preset.toShaderConfig().let { cfg ->
            if (preset.streamParams == null) cfg.copy(hdrOutput = currentHdr) else cfg
        }
        shaderPreferences.save(targetShader)
        knobsStore.setKnob("force_gl_pipeline", targetShader.forceGlPipeline.toString())
        videoPresetStore.setActivePresetId(preset.id)

        preset.streamParams?.let { sp ->
            runCatching { Preferences.Resolution.valueOf(sp.resolution) }.getOrNull()?.let {
                preferences.resolution = it
            }
            Preferences.FPS.entries.firstOrNull { it.preset.value == sp.fps }?.let {
                preferences.fps = it
            }
            runCatching { Preferences.Codec.valueOf(sp.codec) }.getOrNull()?.let {
                preferences.codec = it
            }
            preferences.bitrate = sp.bitrateKbps
            knobsStore.setKnob("refresh_rate_policy", sp.refreshRatePolicy)
            syncActiveProfile()
        }

        refreshUiStateFromStores(statusMessage = "已应用画面预设：${preset.name}")
    }

    private fun saveOverwriteVideoPreset(preset: VideoPreset) {
        val currentShader = shaderPreferences.load()
        val updatedStreamParams = preset.streamParams?.let { captureCurrentStreamParams() }
        videoPresetStore.updateCustom(preset.id, currentShader, updatedStreamParams).fold(
            onSuccess = { saved ->
                videoPresetStore.setActivePresetId(saved.id)
                refreshUiStateFromStores(statusMessage = "已覆盖保存预设：${saved.name}")
            },
            onFailure = { err ->
                uiState = uiState.copy(statusMessage = err.message ?: "保存失败")
            }
        )
    }

    private fun saveAsNewVideoPreset(name: String, subtitle: String, includeStreamParams: Boolean) {
        val currentShader = shaderPreferences.load()
        val streamParams = if (includeStreamParams) captureCurrentStreamParams() else null
        videoPresetStore.createCustom(
            name = name,
            subtitle = subtitle,
            config = currentShader,
            streamParams = streamParams,
            activate = true
        ).fold(
            onSuccess = { created ->
                refreshUiStateFromStores(statusMessage = "已保存新预设：${created.name}")
            },
            onFailure = { err ->
                uiState = uiState.copy(statusMessage = err.message ?: "新建预设失败")
            }
        )
    }

    private fun renameVideoPreset(preset: VideoPreset, newName: String, newSubtitle: String) {
        videoPresetStore.renameCustom(preset.id, newName, newSubtitle).fold(
            onSuccess = { renamed ->
                refreshUiStateFromStores(statusMessage = "已重命名预设：${renamed.name}")
            },
            onFailure = { err ->
                uiState = uiState.copy(statusMessage = err.message ?: "重命名失败")
            }
        )
    }

    private fun duplicateVideoPreset(preset: VideoPreset, newName: String) {
        videoPresetStore.duplicateAsCustom(preset.id, newName).fold(
            onSuccess = { copy ->
                refreshUiStateFromStores(statusMessage = "已复制为新预设：${copy.name}")
            },
            onFailure = { err ->
                uiState = uiState.copy(statusMessage = err.message ?: "复制失败")
            }
        )
    }

    private fun deleteVideoPreset(preset: VideoPreset) {
        videoPresetStore.deleteCustom(preset.id).fold(
            onSuccess = {
                val active = videoPresetStore.getActivePreset()
                if (active.id == BuiltInVideoPresets.ID_ZERO_COPY &&
                    uiState.activeVideoPresetId == preset.id
                ) {
                    val fallbackShader = active.toShaderConfig().copy(hdrOutput = uiState.shaderConfig.hdrOutput)
                    shaderPreferences.save(fallbackShader)
                    knobsStore.setKnob("force_gl_pipeline", fallbackShader.forceGlPipeline.toString())
                }
                refreshUiStateFromStores(statusMessage = "已删除预设：${preset.name}")
            },
            onFailure = { err ->
                uiState = uiState.copy(statusMessage = err.message ?: "删除失败")
            }
        )
    }

    private fun captureCurrentStreamParams(): VideoStreamParams {
        val knobs = knobsStore.load()
        return VideoStreamParams(
            resolution = preferences.resolution.name,
            fps = preferences.fps.preset.value,
            codec = preferences.codec.name,
            bitrateKbps = preferences.bitrate ?: 15000,
            refreshRatePolicy = knobs.refreshRatePolicy
        )
    }

    private fun applyScenarioPreset(preset: ConsoleQualityPreset) {
        when (preset) {
            ConsoleQualityPreset.LOW_LATENCY -> {
                preferences.resolution = Preferences.Resolution.RES_1080P
                preferences.fps = Preferences.FPS.FPS_60
                preferences.codec = Preferences.Codec.CODEC_H265
                preferences.bitrate = 20000
                shaderPreferences.save(ShaderConfig(forceGlPipeline = false, hdrOutput = false))
                videoPresetStore.setActivePresetId(BuiltInVideoPresets.ID_ZERO_COPY)
                knobsStore.save(
                    knobsStore.load().copy(
                        lowLatencyMode = "standard",
                        reorderTimeoutUs = 2000,
                        fecEarlyFlush = true,
                        audioPrefillFrames = 2,
                        oboeSharingMode = "shared",
                        forceGlPipeline = false
                    )
                )
            }
            ConsoleQualityPreset.HDR_NATIVE -> {
                preferences.resolution = Preferences.Resolution.RES_1080P
                preferences.fps = Preferences.FPS.FPS_60
                preferences.codec = Preferences.Codec.CODEC_H265_HDR
                preferences.bitrate = 35000
                shaderPreferences.save(ShaderConfig(forceGlPipeline = false, hdrOutput = true))
                videoPresetStore.setActivePresetId(BuiltInVideoPresets.ID_ZERO_COPY)
                knobsStore.save(
                    knobsStore.load().copy(
                        lowLatencyMode = "standard",
                        reorderTimeoutUs = 2500,
                        fecEarlyFlush = true,
                        audioPrefillFrames = 2,
                        oboeSharingMode = "shared",
                        forceGlPipeline = false
                    )
                )
            }
            ConsoleQualityPreset.WEAK_NETWORK -> {
                preferences.resolution = Preferences.Resolution.RES_720P
                preferences.fps = Preferences.FPS.FPS_60
                preferences.codec = Preferences.Codec.CODEC_H265
                preferences.bitrate = 8000
                shaderPreferences.save(ShaderConfig(forceGlPipeline = false, hdrOutput = false))
                videoPresetStore.setActivePresetId(BuiltInVideoPresets.ID_ZERO_COPY)
                knobsStore.save(
                    knobsStore.load().copy(
                        lowLatencyMode = "standard",
                        reorderTimeoutUs = 5000,
                        fecEarlyFlush = true,
                        audioPrefillFrames = 2,
                        oboeSharingMode = "shared",
                        forceGlPipeline = false
                    )
                )
            }
            ConsoleQualityPreset.GLOBAL -> Unit
        }
        knobsStore.applyToNative()
        syncActiveProfile()
        refreshUiStateFromStores(
            statusMessage = when (preset) {
                ConsoleQualityPreset.LOW_LATENCY -> "已应用：⚡ 竞技超低延迟模式"
                ConsoleQualityPreset.HDR_NATIVE -> "已应用：🌟 PS5 HDR 原画模式"
                ConsoleQualityPreset.WEAK_NETWORK -> "已应用：📶 弱网稳帧模式"
                ConsoleQualityPreset.GLOBAL -> null
            }
        )
    }

    private fun exportConfigJson() {
        syncActiveProfile()
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val json = exportAllSettings(
                    db = getDatabase(this@SettingsActivity),
                    profileManager = profileManager,
                    videoPresetStore = videoPresetStore,
                    runtimeKnobsStore = knobsStore,
                    shaderPreferences = shaderPreferences
                )
                val internalFile = File(filesDir, "chiaki_settings_export.json")
                internalFile.writeText(json)
                getExternalFilesDir(null)?.let { extDir ->
                    File(extDir, "chiaki_settings_export.json").writeText(json)
                }
                internalFile.name
            }
            withContext(Dispatchers.Main) {
                uiState = uiState.copy(
                    statusMessage = result.fold(
                        onSuccess = { getString(R.string.settings_export_done) },
                        onFailure = { it.message ?: getString(R.string.settings_export_done) }
                    )
                )
            }
        }
    }

    private fun importConfigJson() {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val extFile = getExternalFilesDir(null)?.let { File(it, "chiaki_settings_export.json") }
                val internalFile = File(filesDir, "chiaki_settings_export.json")
                val inFile = listOfNotNull(extFile, internalFile).firstOrNull { it.exists() }
                    ?: throw IllegalStateException("未找到可导入的 chiaki_settings_export.json")
                val parsed = deserializeSettingsFromJson(inFile.readText())
                getDatabase(this@SettingsActivity).importDao().import(parsed)
                applyImportedAuxSettings(this@SettingsActivity, parsed)
            }
            withContext(Dispatchers.Main) {
                if (result.isSuccess) {
                    refreshUiStateFromStores(statusMessage = getString(R.string.settings_import_done))
                } else {
                    uiState = uiState.copy(
                        statusMessage = result.exceptionOrNull()?.message ?: getString(R.string.settings_import_done)
                    )
                }
            }
        }
    }

    private fun shareLogFile(filename: String) {
        val logFile = logManager.files.firstOrNull { it.filename == filename }?.file ?: return
        if (!logFile.exists()) return
        runCatching {
            val uri = FileProvider.getUriForFile(this, fileProviderAuthority(this), logFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, filename))
        }
    }

    private fun launchPsnLogin() {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { psnController.ensureCaBundleExported() }
            withContext(Dispatchers.Main) {
                psnLoginLauncher.launch(Intent(this@SettingsActivity, PsnWebLoginActivity::class.java))
            }
        }
    }

    private fun refreshPsnToken() {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                psnController.ensureCaBundleExported()
                psnController.ensureValidAccessToken()
            }
            withContext(Dispatchers.Main) {
                uiState = uiState.copy(
                    statusMessage = result.fold(
                        onSuccess = { getString(R.string.settings_psn_token_refreshed) },
                        onFailure = { it.message ?: getString(R.string.settings_psn_not_signed_in) }
                    )
                )
            }
        }
    }

    private fun discoverPsnCloudHosts() {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                psnController.ensureCaBundleExported()
                val hosts = psnController.discoverCloudHosts()
                metadataStore.saveCloudHosts(
                    hosts.map { PsnCloudHostRecord(duid = it.duid, name = it.name, isPs5 = it.isPs5) }
                )
                hosts
            }
            withContext(Dispatchers.Main) {
                result.fold(
                    onSuccess = { hosts ->
                        uiState = uiState.copy(
                            psnCloudHosts = hosts.map { "${it.name} (${it.duid})" },
                            statusMessage = getString(R.string.settings_psn_cloud_found, hosts.size)
                        )
                    },
                    onFailure = { err ->
                        uiState = uiState.copy(
                            statusMessage = err.message ?: getString(R.string.settings_psn_not_signed_in)
                        )
                    }
                )
            }
        }
    }

    private fun wakePsnCloudHost(entry: String) {
        val duid = entry.substringAfterLast('(').substringBeforeLast(')').ifBlank { entry }
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                psnController.ensureCaBundleExported()
                psnController.wakeConsoleFromStandby(
                    hostAddress = "",
                    registKey = ByteArray(0),
                    isPs5 = true,
                    cloudDuid = duid
                )
            }
            withContext(Dispatchers.Main) {
                uiState = uiState.copy(
                    statusMessage = result.fold(
                        onSuccess = { getString(R.string.settings_psn_wakeup_sent) },
                        onFailure = { it.message ?: getString(R.string.settings_psn_not_signed_in) }
                    )
                )
            }
        }
    }

    private fun deleteHost(host: RegisteredHost) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                getDatabase(this@SettingsActivity).registeredHostDao().delete(host)
            } catch (_: Exception) {}
        }
    }
}
