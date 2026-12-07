// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.metallic.chiaki.R
import com.metallic.chiaki.common.ConsoleChannelState
import com.metallic.chiaki.common.ConsoleQualityPreset
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.UnifiedDisplayHost
import com.metallic.chiaki.common.ext.viewModelFactory
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.lib.Codec
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.lib.ConnectVideoProfile
import com.metallic.chiaki.lib.VideoFPSPreset
import com.metallic.chiaki.lib.VideoResolutionPreset
import com.metallic.chiaki.manualconsole.EditManualConsoleActivity
import com.metallic.chiaki.regist.RegistActivity
import com.metallic.chiaki.runtime.ChiakiDebugBridge
import com.metallic.chiaki.runtime.RuntimeKnobsStore
import com.metallic.chiaki.settings.SettingsActivity
import com.metallic.chiaki.stream.StreamActivity
import com.metallic.chiaki.ui.main.MainScreen
import com.metallic.chiaki.ui.theme.ChiakiTheme
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        const val ACTION_QUICK_CONNECT = "com.metallic.chiaki.ACTION_QUICK_CONNECT"
        const val EXTRA_SHORTCUT_KEY = "shortcut_console_key"
    }

    private lateinit var viewModel: MainViewModel
    private var hostsState by mutableStateOf<List<UnifiedDisplayHost>>(emptyList())
    private var discoveryActiveState by mutableStateOf(false)
    private var streamerModeState by mutableStateOf(false)
    private var powerStatesState by mutableStateOf<Map<String, LobbyHostPowerState>>(emptyMap())
    private var pinPromptState by mutableStateOf<LobbyPinPrompt?>(null)
    private var pendingShortcutKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        syncOrientationWithSystem()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        if (intent?.action == ACTION_QUICK_CONNECT) {
            pendingShortcutKey = intent.getStringExtra(EXTRA_SHORTCUT_KEY)
        }

        RuntimeKnobsStore(this).applyToNative()
        ChiakiDebugBridge.init(applicationContext)

        viewModel = ViewModelProvider(
            this,
            viewModelFactory { MainViewModel(getDatabase(this), Preferences(this), applicationContext) }
        )[MainViewModel::class.java]

        streamerModeState = viewModel.preferences.streamerMode

        viewModel.displayHosts.observe(this) { hosts ->
            val list = hosts ?: emptyList()
            hostsState = list
            val shortcutKey = pendingShortcutKey
            if (shortcutKey != null) {
                val target = list.firstOrNull { it.uniqueKey.equals(shortcutKey, ignoreCase = true) }
                if (target != null && target.registeredHost != null) {
                    pendingShortcutKey = null
                    hostTriggered(target)
                }
            }
        }
        viewModel.discoveryActive.observe(this) { active ->
            discoveryActiveState = active ?: false
        }

        lifecycleScope.launch {
            viewModel.powerStates?.collect { states ->
                powerStatesState = states
            }
        }
        lifecycleScope.launch {
            viewModel.pinPrompt?.collect { prompt ->
                pinPromptState = prompt
            }
        }
        lifecycleScope.launch {
            viewModel.powerEvents?.collect { event ->
                when (event) {
                    is LobbyPowerEvent.Feedback -> {
                        Toast.makeText(this@MainActivity, event.message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        ChiakiDebugBridge.attachLobbyProvider {
            ChiakiDebugBridge.LobbyDiagnostics(
                route = "MainActivity",
                hostsSummary = hostsState.map { h ->
                    linkedMapOf(
                        "key" to h.uniqueKey,
                        "name" to h.name,
                        "host" to h.host,
                        "isPs5" to h.isPS5,
                        "channelState" to h.channelState.name,
                        "registered" to h.isRegistered,
                        "runningApp" to h.runningAppName,
                        "cloudDuid" to h.effectiveCloudDuid
                    )
                },
                discoveryActive = discoveryActiveState,
                onToggleDiscovery = {
                    val next = !viewModel.discoveryManager.active
                    viewModel.discoveryManager.active = next
                    next
                }
            )
        }

        setContent {
            ChiakiTheme {
                MainScreen(
                    hosts = hostsState,
                    discoveryActive = discoveryActiveState,
                    streamerMode = streamerModeState,
                    powerStates = powerStatesState,
                    pinPrompt = pinPromptState,
                    onToggleDiscovery = {
                        viewModel.discoveryManager.active = !viewModel.discoveryManager.active
                    },
                    onOpenSettings = {
                        startActivity(Intent(this, SettingsActivity::class.java))
                    },
                    onAddManual = {
                        startActivity(Intent(this, EditManualConsoleActivity::class.java))
                    },
                    onRegisterConsole = {
                        startActivity(Intent(this, RegistActivity::class.java))
                    },
                    onConnectHost = { host -> hostTriggered(host) },
                    onWakeHost = { host -> viewModel.wakeHost(host) },
                    onSleepHost = { host -> viewModel.sleepHost(host) },
                    onPowerButtonClick = { host -> viewModel.toggleHostPower(host) },
                    onCancelPowerOp = { host -> viewModel.cancelPowerOp(host.uniqueKey) },
                    onSubmitPowerPin = { hostKey, pin -> viewModel.submitPowerPin(hostKey, pin) },
                    onDismissPowerPin = { hostKey -> viewModel.dismissPowerPin(hostKey) },
                    onEditManualHost = { host -> editHost(host) },
                    onDeleteHost = { host -> deleteHost(host) },
                    onRenameHost = { host, alias -> viewModel.renameConsole(host.uniqueKey, alias) },
                    onSelectQualityPreset = { host, preset -> viewModel.setConsoleQualityPreset(host.uniqueKey, preset) },
                    onPinShortcut = { host -> pinConsoleShortcut(host) }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_QUICK_CONNECT) {
            val key = intent.getStringExtra(EXTRA_SHORTCUT_KEY)
            val target = hostsState.firstOrNull { it.uniqueKey.equals(key, ignoreCase = true) }
            if (target != null && target.registeredHost != null) {
                hostTriggered(target)
            } else {
                pendingShortcutKey = key
            }
        }
    }

    override fun onStart() {
        super.onStart()
        streamerModeState = viewModel.preferences.streamerMode
        if (viewModel.discoveryManager.active != viewModel.preferences.discoveryEnabled) {
            viewModel.discoveryManager.active = viewModel.preferences.discoveryEnabled
        }
        viewModel.discoveryManager.resume()
    }

    override fun onResume() {
        super.onResume()
        syncOrientationWithSystem()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            syncOrientationWithSystem()
        }
    }

    override fun onStop() {
        super.onStop()
        viewModel.cancelAllPowerOps()
        viewModel.discoveryManager.pause()
    }

    private fun syncOrientationWithSystem() {
        val target = OrientationPolicy.resolveMainActivityOrientation(this)
        if (requestedOrientation != target) {
            requestedOrientation = target
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        ChiakiDebugBridge.detachLobbyProvider()
    }

    private fun hostTriggered(host: UnifiedDisplayHost) {
        viewModel.cancelAllPowerOps()
        val registeredHost = host.registeredHost
        if (registeredHost == null) {
            Intent(this, RegistActivity::class.java).also {
                if (host.host.isNotBlank()) {
                    it.putExtra(RegistActivity.EXTRA_HOST, host.host)
                }
                host.manualHost?.let { manual ->
                    it.putExtra(RegistActivity.EXTRA_ASSIGN_MANUAL_HOST_ID, manual.id)
                }
                startActivity(it)
            }
            return
        }

        val effectiveProfile = resolveVideoProfile(viewModel.preferences, host.qualityPreset)
        val connectInfo = ConnectInfo(
            ps5 = host.isPS5,
            host = host.host,
            registKey = registeredHost.rpRegistKey,
            morning = registeredHost.rpKey,
            videoProfile = effectiveProfile
        )
        val startInStandby = host.channelState == ConsoleChannelState.LAN_STANDBY ||
            host.channelState == ConsoleChannelState.OFFLINE_MEMORY ||
            host.channelState == ConsoleChannelState.CLOUD_REMOTE

        Intent(this, StreamActivity::class.java).also {
            it.putExtra(StreamActivity.EXTRA_CONNECT_INFO, connectInfo)
            it.putExtra(StreamActivity.EXTRA_CONSOLE_NAME, host.name ?: host.host.ifBlank { "PlayStation" })
            it.putExtra(StreamActivity.EXTRA_AUTO_WAKE_ENABLED, true)
            it.putExtra(StreamActivity.EXTRA_IS_STANDBY, startInStandby)
            host.effectiveCloudDuid?.let { duid -> it.putExtra(StreamActivity.EXTRA_CLOUD_DUID, duid) }
            startActivity(it)
        }
    }

    private fun resolveVideoProfile(prefs: Preferences, preset: ConsoleQualityPreset): ConnectVideoProfile {
        return when (preset) {
            ConsoleQualityPreset.GLOBAL -> prefs.videoProfile
            ConsoleQualityPreset.LOW_LATENCY -> ConnectVideoProfile.preset(
                VideoResolutionPreset.RES_1080P,
                VideoFPSPreset.FPS_60,
                Codec.CODEC_H265
            ).copy(bitrate = 20000)
            ConsoleQualityPreset.HDR_NATIVE -> ConnectVideoProfile.preset(
                VideoResolutionPreset.RES_1080P,
                VideoFPSPreset.FPS_60,
                Codec.CODEC_H265_HDR
            ).copy(bitrate = 35000)
            ConsoleQualityPreset.WEAK_NETWORK -> ConnectVideoProfile.preset(
                VideoResolutionPreset.RES_720P,
                VideoFPSPreset.FPS_60,
                Codec.CODEC_H265
            ).copy(bitrate = 8000)
        }
    }

    private fun editHost(host: UnifiedDisplayHost) {
        val manual = host.manualHost ?: return
        Intent(this, EditManualConsoleActivity::class.java).also {
            it.putExtra(EditManualConsoleActivity.EXTRA_MANUAL_HOST_ID, manual.id)
            startActivity(it)
        }
    }

    private fun deleteHost(host: UnifiedDisplayHost) {
        host.manualHost?.let { viewModel.deleteManualHost(it) }
        host.registeredHost?.let { viewModel.deleteRegisteredHost(it) }
    }

    private fun pinConsoleShortcut(host: UnifiedDisplayHost) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            Toast.makeText(this, "当前桌面启动器不支持固定快捷方式", Toast.LENGTH_SHORT).show()
            return
        }
        val label = host.name ?: host.host.ifBlank { "PlayStation" }
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_QUICK_CONNECT
            putExtra(EXTRA_SHORTCUT_KEY, host.uniqueKey)
        }
        val shortcut = ShortcutInfoCompat.Builder(this, "console_${host.uniqueKey}")
            .setShortLabel(label)
            .setLongLabel("一键唤醒并串流 $label")
            .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(launchIntent)
            .build()
        ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)
    }
}
