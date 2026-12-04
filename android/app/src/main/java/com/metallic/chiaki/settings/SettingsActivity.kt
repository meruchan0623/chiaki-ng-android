// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.settings

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.metallic.chiaki.R
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.common.deserializeSettingsFromJson
import com.metallic.chiaki.common.exportAllSettings
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.manualconsole.EditManualConsoleActivity
import com.metallic.chiaki.regist.RegistActivity
import com.metallic.chiaki.remote.NativeHolepunchPsnBackend
import com.metallic.chiaki.remote.PsnOAuthClient
import com.metallic.chiaki.remote.PsnRemoteController
import com.metallic.chiaki.render.ShaderPreferences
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

    private var uiState by mutableStateOf(SettingsUiState())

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
        psnController = PsnRemoteController(
            oauthClient = PsnOAuthClient(),
            profileManager = profileManager,
            backend = NativeHolepunchPsnBackend(),
            caCacheDir = cacheDir
        )

        val activeProfile = profileManager.getCurrentProfile()
        val activeProfileSettings = profileManager.getProfileSettings(activeProfile)

        uiState = SettingsUiState(
            shaderConfig = shaderPreferences.load(),
            resolution = preferences.resolution,
            fps = preferences.fps,
            codec = preferences.codec,
            bitrateKbps = preferences.bitrate ?: 15000,
            audioBufferSize = 19200,
            logVerbose = preferences.logVerbose,
            swapCrossMoon = preferences.swapCrossMoon,
            buttonHapticEnabled = preferences.buttonHapticEnabled,
            motionEnabled = preferences.motionEnabled,
            promptSleepOnDisconnect = preferences.promptSleepOnDisconnect,
            profiles = profileManager.listProfiles(),
            activeProfile = activeProfile,
            psnAccountId = activeProfileSettings.psnAccountId
        )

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
                        uiState = uiState.copy(shaderConfig = cfg)
                    },
                    onSelectResolution = { res ->
                        preferences.resolution = res
                        uiState = uiState.copy(resolution = res)
                    },
                    onSelectFps = { fps ->
                        preferences.fps = fps
                        uiState = uiState.copy(fps = fps)
                    },
                    onSelectCodec = { codec ->
                        preferences.codec = codec
                        uiState = uiState.copy(codec = codec)
                    },
                    onChangeBitrate = { kbps ->
                        preferences.bitrate = kbps
                        uiState = uiState.copy(bitrateKbps = kbps)
                    },
                    onChangeAudioBuffer = { buf ->
                        uiState = uiState.copy(audioBufferSize = buf)
                    },
                    onToggleLogVerbose = { enabled ->
                        preferences.logVerbose = enabled
                        uiState = uiState.copy(logVerbose = enabled)
                    },
                    onToggleSwapCrossMoon = { enabled ->
                        preferences.swapCrossMoon = enabled
                        uiState = uiState.copy(swapCrossMoon = enabled)
                    },
                    onToggleButtonHaptic = { enabled ->
                        preferences.buttonHapticEnabled = enabled
                        uiState = uiState.copy(buttonHapticEnabled = enabled)
                    },
                    onToggleMotion = { enabled ->
                        preferences.motionEnabled = enabled
                        uiState = uiState.copy(motionEnabled = enabled)
                    },
                    onToggleDualSenseUsb = { enabled ->
                        uiState = uiState.copy(dualSenseDirectUsb = enabled)
                    },
                    onToggleStreamerMode = { enabled ->
                        uiState = uiState.copy(streamerMode = enabled)
                    },
                    onToggleMenuShortcut = { enabled ->
                        uiState = uiState.copy(menuShortcutEnabled = enabled)
                    },
                    onTogglePromptSleepOnDisconnect = { enabled ->
                        preferences.promptSleepOnDisconnect = enabled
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
                        if (profileManager.setCurrentProfile(profileName)) {
                            val settings = profileManager.getProfileSettings(profileName)
                            uiState = uiState.copy(
                                activeProfile = profileName,
                                profiles = profileManager.listProfiles(),
                                psnAccountId = settings.psnAccountId,
                                statusMessage = getString(R.string.settings_profile_switched, profileName)
                            )
                        }
                    },
                    onCreateProfile = {
                        val nextName = "Profile ${profileManager.listProfiles().size + 1}"
                        if (profileManager.createProfile(nextName)) {
                            profileManager.setCurrentProfile(nextName)
                            uiState = uiState.copy(
                                activeProfile = nextName,
                                profiles = profileManager.listProfiles(),
                                statusMessage = getString(R.string.settings_profile_created, nextName)
                            )
                        }
                    },
                    onExportConfig = { exportConfigJson() },
                    onImportConfig = { importConfigJson() },
                    onOpenPsnLogin = { preparePsnCaAndLogin() },
                    onRefreshPsnToken = { refreshPsnToken() },
                    onDiscoverPsnCloudHosts = { discoverPsnCloudHosts() },
                    onWakePsnCloudHost = { duid -> wakePsnCloudHost(duid) }
                )
            }
        }
    }

    private fun exportConfigJson() {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val json = exportAllSettings(
                    db = getDatabase(this@SettingsActivity),
                    profileManager = profileManager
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
                    ?: throw IllegalStateException("No exported config file found")
                val parsed = deserializeSettingsFromJson(inFile.readText())
                getDatabase(this@SettingsActivity).importDao().import(parsed)
                if (parsed.profiles.isNotEmpty()) {
                    profileManager.importProfiles(parsed.profiles, parsed.activeProfile)
                }
            }
            withContext(Dispatchers.Main) {
                val active = profileManager.getCurrentProfile()
                uiState = uiState.copy(
                    activeProfile = active,
                    profiles = profileManager.listProfiles(),
                    statusMessage = result.fold(
                        onSuccess = { getString(R.string.settings_import_done) },
                        onFailure = { it.message ?: getString(R.string.settings_import_done) }
                    )
                )
            }
        }
    }

    private fun preparePsnCaAndLogin() {
        lifecycleScope.launch(Dispatchers.IO) {
            val caResult = runCatching { psnController.ensureCaBundleExported() }
            withContext(Dispatchers.Main) {
                uiState = uiState.copy(
                    statusMessage = caResult.fold(
                        onSuccess = { getString(R.string.settings_psn_login_hint) },
                        onFailure = { it.message ?: getString(R.string.settings_psn_login_hint) }
                    )
                )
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
                psnController.discoverCloudHosts()
            }
            withContext(Dispatchers.Main) {
                result.fold(
                    onSuccess = { hosts ->
                        uiState = uiState.copy(
                            psnCloudHosts = hosts.map { it.duid },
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

    private fun wakePsnCloudHost(duid: String) {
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
