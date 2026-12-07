// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metallic.chiaki.R
import com.metallic.chiaki.common.ConsoleQualityPreset
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.render.RefreshRatePolicy
import com.metallic.chiaki.render.ScaleMode
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.SharpeningMode
import com.metallic.chiaki.render.VideoPreset
import com.metallic.chiaki.ui.components.PsIconAction
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.components.PsSectionHeader
import com.metallic.chiaki.ui.components.PsSettingDropdownRow
import com.metallic.chiaki.ui.components.PsSettingSliderRow
import com.metallic.chiaki.ui.components.PsSettingSwitchRow
import com.metallic.chiaki.ui.components.psFocusRing
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.theme.ObsidianColors
import kotlin.math.roundToInt

enum class SettingsTab(val titleRes: Int, val icon: ImageVector) {
    GENERAL(R.string.settings_tab_general, PsIcons.Settings),
    VIDEO(R.string.settings_tab_video, PsIcons.Shader),
    STREAM(R.string.settings_tab_stream, PsIcons.Play),
    AUDIO_WIFI(R.string.settings_tab_audio_wifi, PsIcons.Mic),
    CONSOLES(R.string.settings_tab_consoles, PsIcons.Console),
    KEYS(R.string.settings_tab_keys, PsIcons.Tune),
    CONTROLLERS(R.string.settings_tab_controllers, PsIcons.Controller),
    REMOTE(R.string.settings_tab_remote, PsIcons.Cloud),
    CONFIG(R.string.settings_tab_config, PsIcons.Edit)
}

data class SettingsUiState(
    val shaderConfig: ShaderConfig = ShaderConfig(),
    val resolution: Preferences.Resolution = Preferences.Resolution.RES_1080P,
    val fps: Preferences.FPS = Preferences.FPS.FPS_60,
    val codec: Preferences.Codec = Preferences.Codec.CODEC_H265,
    val bitrateKbps: Int = 15000,
    val audioBufferSize: Int = 9600,
    val logVerbose: Boolean = false,
    val swapCrossMoon: Boolean = false,
    val buttonHapticEnabled: Boolean = true,
    val motionEnabled: Boolean = true,
    val dualSenseDirectUsb: Boolean = true,
    val bluetoothTriggerHaptics: Boolean = true,
    val rumbleGain: Float = 1.0f,
    val streamerMode: Boolean = false,
    val menuShortcutEnabled: Boolean = true,
    val promptSleepOnDisconnect: Boolean = true,
    val backgroundMode: String = "pip",
    val lowLatencyMode: String = "vendor",
    val oboeSharingMode: String = "shared",
    val audioPrefillFrames: Int = 2,
    val refreshRatePolicy: String = RefreshRatePolicy.LOW_LATENCY_120HZ.id,
    val videoPresets: List<VideoPreset> = emptyList(),
    val activeVideoPresetId: String = "",
    val isVideoPresetDirty: Boolean = false,
    val registeredHosts: List<RegisteredHost> = emptyList(),
    val profiles: List<String> = listOf("default"),
    val activeProfile: String = "default",
    val psnAccountId: String? = null,
    val psnCloudHosts: List<String> = emptyList(),
    val recentLogFiles: List<String> = emptyList(),
    val statusMessage: String? = null,
    val controllerConnectionSummary: String? = null,
    val controllerTransportBadge: String = "NONE"
)

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onBack: () -> Unit,
    onUpdateShader: (ShaderConfig) -> Unit,
    onSelectResolution: (Preferences.Resolution) -> Unit,
    onSelectFps: (Preferences.FPS) -> Unit,
    onSelectCodec: (Preferences.Codec) -> Unit,
    onChangeBitrate: (Int) -> Unit,
    onChangeAudioBuffer: (Int) -> Unit,
    onApplyScenarioPreset: (ConsoleQualityPreset) -> Unit,
    onSelectLowLatencyMode: (String) -> Unit,
    onSelectOboeSharingMode: (String) -> Unit,
    onChangeAudioPrefillFrames: (Int) -> Unit,
    onSelectBackgroundMode: (String) -> Unit,
    onToggleLogVerbose: (Boolean) -> Unit,
    onToggleSwapCrossMoon: (Boolean) -> Unit,
    onToggleButtonHaptic: (Boolean) -> Unit,
    onToggleMotion: (Boolean) -> Unit,
    onToggleDualSenseUsb: (Boolean) -> Unit,
    onToggleBluetoothTriggerHaptics: (Boolean) -> Unit = {},
    onChangeRumbleGain: (Float) -> Unit = {},
    onToggleStreamerMode: (Boolean) -> Unit,
    onToggleMenuShortcut: (Boolean) -> Unit,
    onTogglePromptSleepOnDisconnect: (Boolean) -> Unit,
    onDeleteRegisteredHost: (RegisteredHost) -> Unit,
    onOpenRegister: () -> Unit,
    onOpenManualConsole: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onCreateProfile: () -> Unit,
    onExportConfig: () -> Unit,
    onImportConfig: () -> Unit,
    onShareLogFile: (String) -> Unit,
    onOpenPsnLogin: () -> Unit,
    onRefreshPsnToken: () -> Unit,
    onDiscoverPsnCloudHosts: () -> Unit,
    onWakePsnCloudHost: (String) -> Unit,
    onSelectRefreshRatePolicy: (String) -> Unit = {},
    onSelectVideoPreset: (VideoPreset) -> Unit = {},
    onSaveOverwriteVideoPreset: (VideoPreset) -> Unit = {},
    onSaveAsNewVideoPreset: (name: String, subtitle: String, includeStreamParams: Boolean) -> Unit = { _, _, _ -> },
    onRenameVideoPreset: (VideoPreset, String, String) -> Unit = { _, _, _ -> },
    onDuplicateVideoPreset: (VideoPreset, String) -> Unit = { _, _ -> },
    onDeleteVideoPreset: (VideoPreset) -> Unit = {},
    onResetVideoPreset: (VideoPreset) -> Unit = {}
) {
    var selectedCategory by remember { mutableStateOf<SettingsTab?>(null) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.Background)
            .navigationBarsPadding()
    ) {
        val isWide = maxWidth >= 600.dp
        val activeDetailTab = selectedCategory ?: SettingsTab.GENERAL

        BackHandler(enabled = !isWide && selectedCategory != null) {
            selectedCategory = null
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // Top Header
            Surface(color = ObsidianColors.Surface, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    PsIconAction(
                        icon = PsIcons.Back,
                        contentDescription = stringResource(R.string.action_back),
                        onClick = {
                            if (!isWide && selectedCategory != null) {
                                selectedCategory = null
                            } else {
                                onBack()
                            }
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (!isWide && selectedCategory != null) {
                                stringResource(selectedCategory!!.titleRes)
                            } else {
                                stringResource(R.string.title_settings)
                            },
                            style = MaterialTheme.typography.titleLarge,
                            color = ObsidianColors.TextPrimary
                        )
                        if (!state.statusMessage.isNullOrBlank()) {
                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = ObsidianColors.FocusRing,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (isWide) {
                Row(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        modifier = Modifier
                            .width(268.dp)
                            .fillMaxHeight()
                            .background(ObsidianColors.Surface),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(SettingsTab.entries) { tab ->
                            CategoryNavItem(
                                tab = tab,
                                summary = categorySummary(tab, state),
                                selected = activeDetailTab == tab,
                                showChevron = false,
                                onClick = { selectedCategory = tab }
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(ObsidianColors.Outline.copy(alpha = 0.5f))
                    )
                    SettingsDetailPane(
                        tab = activeDetailTab,
                        state = state,
                        onUpdateShader = onUpdateShader,
                        onSelectResolution = onSelectResolution,
                        onSelectFps = onSelectFps,
                        onSelectCodec = onSelectCodec,
                        onChangeBitrate = onChangeBitrate,
                        onChangeAudioBuffer = onChangeAudioBuffer,
                        onApplyScenarioPreset = onApplyScenarioPreset,
                        onSelectLowLatencyMode = onSelectLowLatencyMode,
                        onSelectOboeSharingMode = onSelectOboeSharingMode,
                        onChangeAudioPrefillFrames = onChangeAudioPrefillFrames,
                        onSelectBackgroundMode = onSelectBackgroundMode,
                        onToggleLogVerbose = onToggleLogVerbose,
                        onToggleSwapCrossMoon = onToggleSwapCrossMoon,
                        onToggleButtonHaptic = onToggleButtonHaptic,
                        onToggleMotion = onToggleMotion,
                        onToggleDualSenseUsb = onToggleDualSenseUsb,
                        onToggleBluetoothTriggerHaptics = onToggleBluetoothTriggerHaptics,
                        onChangeRumbleGain = onChangeRumbleGain,
                        onToggleStreamerMode = onToggleStreamerMode,
                        onToggleMenuShortcut = onToggleMenuShortcut,
                        onTogglePromptSleepOnDisconnect = onTogglePromptSleepOnDisconnect,
                        onDeleteRegisteredHost = onDeleteRegisteredHost,
                        onOpenRegister = onOpenRegister,
                        onOpenManualConsole = onOpenManualConsole,
                        onSelectProfile = onSelectProfile,
                        onCreateProfile = onCreateProfile,
                        onExportConfig = onExportConfig,
                        onImportConfig = onImportConfig,
                        onShareLogFile = onShareLogFile,
                        onOpenPsnLogin = onOpenPsnLogin,
                        onRefreshPsnToken = onRefreshPsnToken,
                        onDiscoverPsnCloudHosts = onDiscoverPsnCloudHosts,
                        onWakePsnCloudHost = onWakePsnCloudHost,
                        onSelectRefreshRatePolicy = onSelectRefreshRatePolicy,
                        onSelectVideoPreset = onSelectVideoPreset,
                        onSaveOverwriteVideoPreset = onSaveOverwriteVideoPreset,
                        onSaveAsNewVideoPreset = onSaveAsNewVideoPreset,
                        onRenameVideoPreset = onRenameVideoPreset,
                        onDuplicateVideoPreset = onDuplicateVideoPreset,
                        onDeleteVideoPreset = onDeleteVideoPreset,
                        onResetVideoPreset = onResetVideoPreset,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                if (selectedCategory == null) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            SettingsGroupCard {
                                SettingsTab.entries.forEachIndexed { idx, tab ->
                                    CategoryNavItem(
                                        tab = tab,
                                        summary = categorySummary(tab, state),
                                        selected = false,
                                        showChevron = true,
                                        onClick = { selectedCategory = tab }
                                    )
                                    if (idx < SettingsTab.entries.lastIndex) {
                                        SettingsGroupDivider()
                                    }
                                }
                            }
                        }
                    }
                } else {
                    SettingsDetailPane(
                        tab = selectedCategory!!,
                        state = state,
                        onUpdateShader = onUpdateShader,
                        onSelectResolution = onSelectResolution,
                        onSelectFps = onSelectFps,
                        onSelectCodec = onSelectCodec,
                        onChangeBitrate = onChangeBitrate,
                        onChangeAudioBuffer = onChangeAudioBuffer,
                        onApplyScenarioPreset = onApplyScenarioPreset,
                        onSelectLowLatencyMode = onSelectLowLatencyMode,
                        onSelectOboeSharingMode = onSelectOboeSharingMode,
                        onChangeAudioPrefillFrames = onChangeAudioPrefillFrames,
                        onSelectBackgroundMode = onSelectBackgroundMode,
                        onToggleLogVerbose = onToggleLogVerbose,
                        onToggleSwapCrossMoon = onToggleSwapCrossMoon,
                        onToggleButtonHaptic = onToggleButtonHaptic,
                        onToggleMotion = onToggleMotion,
                        onToggleDualSenseUsb = onToggleDualSenseUsb,
                        onToggleBluetoothTriggerHaptics = onToggleBluetoothTriggerHaptics,
                        onChangeRumbleGain = onChangeRumbleGain,
                        onToggleStreamerMode = onToggleStreamerMode,
                        onToggleMenuShortcut = onToggleMenuShortcut,
                        onTogglePromptSleepOnDisconnect = onTogglePromptSleepOnDisconnect,
                        onDeleteRegisteredHost = onDeleteRegisteredHost,
                        onOpenRegister = onOpenRegister,
                        onOpenManualConsole = onOpenManualConsole,
                        onSelectProfile = onSelectProfile,
                        onCreateProfile = onCreateProfile,
                        onExportConfig = onExportConfig,
                        onImportConfig = onImportConfig,
                        onShareLogFile = onShareLogFile,
                        onOpenPsnLogin = onOpenPsnLogin,
                        onRefreshPsnToken = onRefreshPsnToken,
                        onDiscoverPsnCloudHosts = onDiscoverPsnCloudHosts,
                        onWakePsnCloudHost = onWakePsnCloudHost,
                        onSelectRefreshRatePolicy = onSelectRefreshRatePolicy,
                        onSelectVideoPreset = onSelectVideoPreset,
                        onSaveOverwriteVideoPreset = onSaveOverwriteVideoPreset,
                        onSaveAsNewVideoPreset = onSaveAsNewVideoPreset,
                        onRenameVideoPreset = onRenameVideoPreset,
                        onDuplicateVideoPreset = onDuplicateVideoPreset,
                        onDeleteVideoPreset = onDeleteVideoPreset,
                        onResetVideoPreset = onResetVideoPreset,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun categorySummary(tab: SettingsTab, state: SettingsUiState): String = when (tab) {
    SettingsTab.GENERAL -> "${backgroundModeLabel(state.backgroundMode)} · ${if (state.streamerMode) stringResource(R.string.settings_streamer_mode) else stringResource(R.string.settings_menu_shortcut)}"
    SettingsTab.VIDEO -> "${state.shaderConfig.scaleMode.name} · ShadowBoost ${state.shaderConfig.shadowBoostPercent}% · ${state.shaderConfig.sharpeningMode.name}"
    SettingsTab.STREAM -> "${state.resolution.name.removePrefix("RES_")} · ${state.fps.value} FPS · ${codecLabel(state.codec)} · ${state.bitrateKbps} kbps"
    SettingsTab.AUDIO_WIFI -> "Oboe ${state.oboeSharingMode} · 预填充 ${state.audioPrefillFrames} 帧"
    SettingsTab.CONSOLES -> "${state.registeredHosts.size} ${stringResource(R.string.settings_tab_consoles)}"
    SettingsTab.KEYS -> if (state.swapCrossMoon) stringResource(R.string.preferences_swap_cross_moon_title) else stringResource(R.string.preferences_button_haptic_title)
    SettingsTab.CONTROLLERS -> {
        val statusLabel = state.controllerConnectionSummary
            ?: if (state.dualSenseDirectUsb) "DualSense USB HID" else stringResource(R.string.preferences_motion_enabled_title)
        "$statusLabel · ${String.format("%.1fx", state.rumbleGain)}"
    }
    SettingsTab.REMOTE -> if (state.psnAccountId.isNullOrBlank()) stringResource(R.string.settings_psn_not_signed_in) else state.psnAccountId
    SettingsTab.CONFIG -> "${stringResource(R.string.settings_active_profile)}: ${state.activeProfile}"
}

private fun codecLabel(codec: Preferences.Codec): String = when (codec) {
    Preferences.Codec.CODEC_H264 -> "H.264"
    Preferences.Codec.CODEC_H265 -> "H.265 (HEVC)"
    Preferences.Codec.CODEC_H265_HDR -> "H.265 HDR (10-bit)"
}

private fun backgroundModeLabel(mode: String): String = when (mode) {
    "keepalive_60s" -> "后台 60 秒不断流"
    "disconnect" -> "切后台即断开"
    else -> "画中画 (PiP)"
}

@Composable
private fun CategoryNavItem(
    tab: SettingsTab,
    summary: String,
    selected: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val bgColor = if (selected) ObsidianColors.Primary.copy(alpha = 0.22f) else ObsidianColors.SurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .psFocusRing(RoundedCornerShape(12.dp), interactionSource)
            .background(bgColor, RoundedCornerShape(12.dp))
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = tab.icon,
            contentDescription = null,
            tint = if (selected) ObsidianColors.FocusRing else ObsidianColors.PrimaryBright,
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(tab.titleRes),
                style = MaterialTheme.typography.titleMedium,
                color = if (selected) ObsidianColors.FocusRing else ObsidianColors.TextPrimary
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (showChevron) {
            Icon(
                imageVector = PsIcons.ChevronRight,
                contentDescription = null,
                tint = ObsidianColors.TextSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = ObsidianColors.SurfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(vertical = 4.dp),
            content = content
        )
    }
}

@Composable
private fun SettingsGroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = ObsidianColors.Outline.copy(alpha = 0.5f)
    )
}

@Composable
private fun SettingsDetailPane(
    tab: SettingsTab,
    state: SettingsUiState,
    onUpdateShader: (ShaderConfig) -> Unit,
    onSelectResolution: (Preferences.Resolution) -> Unit,
    onSelectFps: (Preferences.FPS) -> Unit,
    onSelectCodec: (Preferences.Codec) -> Unit,
    onChangeBitrate: (Int) -> Unit,
    onChangeAudioBuffer: (Int) -> Unit,
    onApplyScenarioPreset: (ConsoleQualityPreset) -> Unit,
    onSelectLowLatencyMode: (String) -> Unit,
    onSelectOboeSharingMode: (String) -> Unit,
    onChangeAudioPrefillFrames: (Int) -> Unit,
    onSelectBackgroundMode: (String) -> Unit,
    onToggleLogVerbose: (Boolean) -> Unit,
    onToggleSwapCrossMoon: (Boolean) -> Unit,
    onToggleButtonHaptic: (Boolean) -> Unit,
    onToggleMotion: (Boolean) -> Unit,
    onToggleDualSenseUsb: (Boolean) -> Unit,
    onToggleBluetoothTriggerHaptics: (Boolean) -> Unit,
    onChangeRumbleGain: (Float) -> Unit,
    onToggleStreamerMode: (Boolean) -> Unit,
    onToggleMenuShortcut: (Boolean) -> Unit,
    onTogglePromptSleepOnDisconnect: (Boolean) -> Unit,
    onDeleteRegisteredHost: (RegisteredHost) -> Unit,
    onOpenRegister: () -> Unit,
    onOpenManualConsole: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onCreateProfile: () -> Unit,
    onExportConfig: () -> Unit,
    onImportConfig: () -> Unit,
    onShareLogFile: (String) -> Unit,
    onOpenPsnLogin: () -> Unit,
    onRefreshPsnToken: () -> Unit,
    onDiscoverPsnCloudHosts: () -> Unit,
    onWakePsnCloudHost: (String) -> Unit,
    onSelectRefreshRatePolicy: (String) -> Unit,
    onSelectVideoPreset: (VideoPreset) -> Unit,
    onSaveOverwriteVideoPreset: (VideoPreset) -> Unit,
    onSaveAsNewVideoPreset: (name: String, subtitle: String, includeStreamParams: Boolean) -> Unit,
    onRenameVideoPreset: (VideoPreset, String, String) -> Unit,
    onDuplicateVideoPreset: (VideoPreset, String) -> Unit,
    onDeleteVideoPreset: (VideoPreset) -> Unit,
    onResetVideoPreset: (VideoPreset) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (tab) {
            SettingsTab.GENERAL -> {
                item { PsSectionHeader(stringResource(R.string.settings_tab_general)) }
                item {
                    val bgOptions = listOf(
                        "pip" to "画中画 (PiP)",
                        "keepalive_60s" to "后台 60 秒不断流",
                        "disconnect" to "切后台即断开"
                    )
                    SettingsGroupCard {
                        PsSettingDropdownRow(
                            title = "后台保活策略",
                            subtitle = "切换其他应用时如何保持 PlayStation 会话",
                            selectedLabel = backgroundModeLabel(state.backgroundMode),
                            options = bgOptions,
                            onSelect = onSelectBackgroundMode
                        )
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.preferences_prompt_sleep_on_disconnect_title),
                            subtitle = stringResource(R.string.preferences_prompt_sleep_on_disconnect_summary),
                            checked = state.promptSleepOnDisconnect,
                            onCheckedChange = onTogglePromptSleepOnDisconnect
                        )
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.settings_streamer_mode),
                            subtitle = stringResource(R.string.settings_streamer_mode_summary),
                            checked = state.streamerMode,
                            onCheckedChange = onToggleStreamerMode
                        )
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.settings_menu_shortcut),
                            subtitle = stringResource(R.string.settings_menu_shortcut_summary),
                            checked = state.menuShortcutEnabled,
                            onCheckedChange = onToggleMenuShortcut
                        )
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.preferences_log_verbose_title),
                            subtitle = stringResource(R.string.preferences_log_verbose_summary),
                            checked = state.logVerbose,
                            onCheckedChange = onToggleLogVerbose
                        )
                    }
                }
            }

            SettingsTab.VIDEO -> {
                val cfg = state.shaderConfig
                if (state.videoPresets.isNotEmpty()) {
                    item { PsSectionHeader("画面预设套组") }
                    item {
                        VideoPresetManagerSection(
                            presets = state.videoPresets,
                            activePresetId = state.activeVideoPresetId,
                            isDirty = state.isVideoPresetDirty,
                            onSelectPreset = onSelectVideoPreset,
                            onSaveOverwrite = onSaveOverwriteVideoPreset,
                            onSaveAsNew = onSaveAsNewVideoPreset,
                            onRenamePreset = onRenameVideoPreset,
                            onDuplicatePreset = onDuplicateVideoPreset,
                            onDeletePreset = onDeleteVideoPreset,
                            onResetBuiltIn = onResetVideoPreset
                        )
                    }
                }
                item { PsSectionHeader(stringResource(R.string.settings_video_pipeline_header)) }
                item {
                    val scaleOptions = listOf(
                        ScaleMode.FIT to stringResource(R.string.scale_mode_fit),
                        ScaleMode.ZOOM_TO_FILL to stringResource(R.string.scale_mode_zoom_to_fill),
                        ScaleMode.STRETCH to stringResource(R.string.scale_mode_stretch)
                    )
                    SettingsGroupCard {
                        PsSettingSwitchRow(
                            title = stringResource(R.string.settings_force_gl_pipeline),
                            subtitle = stringResource(R.string.settings_force_gl_pipeline_summary),
                            checked = cfg.forceGlPipeline,
                            onCheckedChange = { onUpdateShader(cfg.copy(forceGlPipeline = it)) }
                        )
                        SettingsGroupDivider()
                        PsSettingDropdownRow(
                            title = stringResource(R.string.settings_scale_mode),
                            subtitle = stringResource(R.string.settings_scale_mode_summary),
                            selectedLabel = scaleOptions.first { it.first == cfg.scaleMode }.second,
                            options = scaleOptions,
                            onSelect = { onUpdateShader(cfg.copy(scaleMode = it)) }
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = stringResource(R.string.settings_custom_zoom),
                            valueLabel = "${(cfg.customZoom * 100).roundToInt()}%",
                            value = cfg.customZoom,
                            valueRange = 1.0f..2.0f,
                            onValueChange = { onUpdateShader(cfg.copy(customZoom = it)) }
                        )
                    }
                }
                item { PsSectionHeader(stringResource(R.string.settings_shader_effects_header)) }
                item {
                    val sharpenOptions = listOf(
                        SharpeningMode.OFF to stringResource(R.string.sharpen_mode_off),
                        SharpeningMode.CAS to stringResource(R.string.sharpen_mode_cas),
                        SharpeningMode.RCAS to stringResource(R.string.sharpen_mode_rcas),
                        SharpeningMode.FSR to stringResource(R.string.sharpen_mode_fsr)
                    )
                    SettingsGroupCard {
                        PsSettingSliderRow(
                            title = stringResource(R.string.settings_shadow_boost),
                            valueLabel = "${cfg.shadowBoostPercent}%",
                            value = cfg.shadowBoostPercent.toFloat(),
                            valueRange = 0f..100f,
                            onValueChange = { onUpdateShader(cfg.copy(shadowBoostPercent = it.roundToInt())) }
                        )
                        SettingsGroupDivider()
                        PsSettingDropdownRow(
                            title = stringResource(R.string.settings_sharpening_mode),
                            selectedLabel = sharpenOptions.first { it.first == cfg.sharpeningMode }.second,
                            options = sharpenOptions,
                            onSelect = { onUpdateShader(cfg.copy(sharpeningMode = it)) }
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = stringResource(R.string.settings_sharpening_strength),
                            valueLabel = "${(cfg.sharpeningStrength * 100).roundToInt()}%",
                            value = cfg.sharpeningStrength,
                            valueRange = 0f..1f,
                            onValueChange = { onUpdateShader(cfg.copy(sharpeningStrength = it)) }
                        )
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.settings_debanding),
                            subtitle = stringResource(R.string.settings_debanding_summary),
                            checked = cfg.debandingEnabled,
                            onCheckedChange = { onUpdateShader(cfg.copy(debandingEnabled = it)) }
                        )
                        if (cfg.debandingEnabled) {
                            SettingsGroupDivider()
                            PsSettingSliderRow(
                                title = stringResource(R.string.settings_debanding_threshold),
                                valueLabel = "${(cfg.debandingThreshold * 100).roundToInt()}%",
                                value = cfg.debandingThreshold,
                                valueRange = 0.05f..1.0f,
                                onValueChange = { onUpdateShader(cfg.copy(debandingThreshold = it)) }
                            )
                        }
                    }
                }
                item { PsSectionHeader(stringResource(R.string.settings_color_adjust_header)) }
                item {
                    SettingsGroupCard {
                        PsSettingSliderRow(
                            title = stringResource(R.string.settings_brightness),
                            valueLabel = String.format("%+.2f", cfg.brightness),
                            value = cfg.brightness,
                            valueRange = -0.35f..0.35f,
                            onValueChange = { onUpdateShader(cfg.copy(brightness = it)) }
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = stringResource(R.string.settings_contrast),
                            valueLabel = String.format("%.2fx", cfg.contrast),
                            value = cfg.contrast,
                            valueRange = 0.5f..1.8f,
                            onValueChange = { onUpdateShader(cfg.copy(contrast = it)) }
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = stringResource(R.string.settings_saturation),
                            valueLabel = String.format("%.2fx", cfg.saturation),
                            value = cfg.saturation,
                            valueRange = 0.0f..2.0f,
                            onValueChange = { onUpdateShader(cfg.copy(saturation = it)) }
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = stringResource(R.string.settings_gamma),
                            valueLabel = String.format("%.2f", cfg.gamma),
                            value = cfg.gamma,
                            valueRange = 0.6f..1.8f,
                            onValueChange = { onUpdateShader(cfg.copy(gamma = it)) }
                        )
                    }
                }
                item {
                    PsSecondaryButton(
                        text = stringResource(R.string.settings_reset_video_defaults),
                        onClick = { onUpdateShader(ShaderConfig()) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            SettingsTab.STREAM -> {
                item { PsSectionHeader("一键场景预设") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            PsPrimaryButton(
                                text = "⚡ 竞技超低延迟",
                                onClick = { onApplyScenarioPreset(ConsoleQualityPreset.LOW_LATENCY) },
                                modifier = Modifier.weight(1f)
                            )
                            PsSecondaryButton(
                                text = "🌟 PS5 HDR 原画",
                                onClick = { onApplyScenarioPreset(ConsoleQualityPreset.HDR_NATIVE) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        PsSecondaryButton(
                            text = "📶 弱网稳帧（720p · 抗丢包加长重排窗口）",
                            onClick = { onApplyScenarioPreset(ConsoleQualityPreset.WEAK_NETWORK) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                item { PsSectionHeader(stringResource(R.string.settings_tab_stream)) }
                item {
                    val resOptions = Preferences.Resolution.entries.map { it to it.name.removePrefix("RES_") }
                    val fpsOptions = Preferences.FPS.entries.map { it to "${it.value} FPS" }
                    val codecOptions = Preferences.Codec.entries.map { it to codecLabel(it) }
                    val llOptions = listOf(
                        "vendor" to "厂商硬解低延迟 (MTK/QTI 优先)",
                        "standard" to "Android 标准低延迟",
                        "off" to "关闭低延迟标志"
                    )
                    val refreshOptions = RefreshRatePolicy.entries.map { it.id to it.label }
                    SettingsGroupCard {
                        PsSettingDropdownRow(
                            title = stringResource(R.string.preferences_resolution_title),
                            selectedLabel = state.resolution.name.removePrefix("RES_"),
                            options = resOptions,
                            onSelect = onSelectResolution
                        )
                        SettingsGroupDivider()
                        PsSettingDropdownRow(
                            title = stringResource(R.string.preferences_fps_title),
                            selectedLabel = "${state.fps.value} FPS",
                            options = fpsOptions,
                            onSelect = onSelectFps
                        )
                        SettingsGroupDivider()
                        PsSettingDropdownRow(
                            title = stringResource(R.string.preferences_codec_title),
                            selectedLabel = codecLabel(state.codec),
                            options = codecOptions,
                            onSelect = onSelectCodec
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = stringResource(R.string.preferences_bitrate_title),
                            valueLabel = "${state.bitrateKbps} kbps",
                            value = state.bitrateKbps.toFloat().coerceIn(2000f, 50000f),
                            valueRange = 2000f..50000f,
                            onValueChange = { onChangeBitrate((it / 500f).roundToInt() * 500) }
                        )
                        SettingsGroupDivider()
                        PsSettingDropdownRow(
                            title = "解码低延迟档位",
                            selectedLabel = llOptions.firstOrNull { it.first == state.lowLatencyMode }?.second ?: state.lowLatencyMode,
                            options = llOptions,
                            onSelect = onSelectLowLatencyMode
                        )
                        SettingsGroupDivider()
                        PsSettingDropdownRow(
                            title = "动态刷新率节流策略",
                            subtitle = "根据 PS 端有效输出帧率动态匹配屏幕刷新率",
                            selectedLabel = refreshOptions.firstOrNull { it.first == state.refreshRatePolicy }?.second ?: state.refreshRatePolicy,
                            options = refreshOptions,
                            onSelect = onSelectRefreshRatePolicy
                        )
                    }
                }
            }

            SettingsTab.AUDIO_WIFI -> {
                item { PsSectionHeader(stringResource(R.string.settings_tab_audio_wifi)) }
                item {
                    val sharingOptions = listOf(
                        "exclusive" to "Exclusive MMAP（独占超低延迟）",
                        "shared" to "Shared（通用兼容）"
                    )
                    SettingsGroupCard {
                        PsSettingDropdownRow(
                            title = "AAudio 输出共享模式",
                            selectedLabel = sharingOptions.firstOrNull { it.first == state.oboeSharingMode }?.second ?: state.oboeSharingMode,
                            options = sharingOptions,
                            onSelect = onSelectOboeSharingMode
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = "音频抖动预填充帧数",
                            valueLabel = "${state.audioPrefillFrames} 帧 (~${state.audioPrefillFrames * 10}ms)",
                            value = state.audioPrefillFrames.toFloat().coerceIn(1f, 4f),
                            valueRange = 1f..4f,
                            steps = 2,
                            onValueChange = { onChangeAudioPrefillFrames(it.roundToInt().coerceIn(1, 4)) }
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = stringResource(R.string.preferences_audio_buffer_size_title),
                            valueLabel = "${state.audioBufferSize}",
                            value = state.audioBufferSize.toFloat().coerceIn(4800f, 38400f),
                            valueRange = 4800f..38400f,
                            onValueChange = { onChangeAudioBuffer((it / 1200f).roundToInt() * 1200) }
                        )
                    }
                }
            }

            SettingsTab.CONSOLES -> {
                item { PsSectionHeader(stringResource(R.string.settings_tab_consoles)) }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        PsPrimaryButton(
                            text = stringResource(R.string.action_register_console),
                            icon = PsIcons.Add,
                            onClick = onOpenRegister,
                            modifier = Modifier.weight(1f)
                        )
                        PsSecondaryButton(
                            text = stringResource(R.string.action_add_manual),
                            icon = PsIcons.Console,
                            onClick = onOpenManualConsole,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (state.registeredHosts.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.settings_no_registered_consoles),
                            style = MaterialTheme.typography.bodyMedium,
                            color = ObsidianColors.TextSecondary,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                } else {
                    item {
                        SettingsGroupCard {
                            state.registeredHosts.forEachIndexed { idx, host ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = host.serverNickname ?: host.apSsid ?: host.serverMac.toString(),
                                            style = MaterialTheme.typography.titleMedium,
                                            color = ObsidianColors.TextPrimary
                                        )
                                        Text(
                                            text = host.serverMac.toString(),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ObsidianColors.TextSecondary
                                        )
                                    }
                                    PsIconAction(
                                        icon = PsIcons.Delete,
                                        contentDescription = stringResource(R.string.action_delete),
                                        tint = ObsidianColors.Error,
                                        onClick = { onDeleteRegisteredHost(host) }
                                    )
                                }
                                if (idx < state.registeredHosts.lastIndex) {
                                    SettingsGroupDivider()
                                }
                            }
                        }
                    }
                }
            }

            SettingsTab.KEYS -> {
                item { PsSectionHeader(stringResource(R.string.settings_tab_keys)) }
                item {
                    SettingsGroupCard {
                        PsSettingSwitchRow(
                            title = stringResource(R.string.preferences_swap_cross_moon_title),
                            subtitle = stringResource(R.string.preferences_swap_cross_moon_summary),
                            checked = state.swapCrossMoon,
                            onCheckedChange = onToggleSwapCrossMoon
                        )
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.preferences_button_haptic_title),
                            subtitle = stringResource(R.string.preferences_button_haptic_summary),
                            checked = state.buttonHapticEnabled,
                            onCheckedChange = onToggleButtonHaptic
                        )
                    }
                }
            }

            SettingsTab.CONTROLLERS -> {
                item { PsSectionHeader(stringResource(R.string.settings_tab_controllers)) }
                item {
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_controller_status_label),
                                style = MaterialTheme.typography.titleSmall,
                                color = ObsidianColors.TextPrimary
                            )
                            Text(
                                text = state.controllerConnectionSummary
                                    ?: stringResource(R.string.settings_controller_status_none),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.controllerConnectionSummary != null) {
                                    ObsidianColors.PrimaryBright
                                } else {
                                    ObsidianColors.TextSecondary
                                },
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.settings_dualsense_usb_direct),
                            subtitle = stringResource(R.string.settings_dualsense_usb_direct_summary),
                            checked = state.dualSenseDirectUsb,
                            onCheckedChange = onToggleDualSenseUsb
                        )
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.settings_bt_trigger_haptics_title),
                            subtitle = stringResource(R.string.settings_bt_trigger_haptics_summary),
                            checked = state.bluetoothTriggerHaptics,
                            onCheckedChange = onToggleBluetoothTriggerHaptics
                        )
                        SettingsGroupDivider()
                        PsSettingSliderRow(
                            title = stringResource(R.string.settings_rumble_gain_title),
                            valueLabel = if (state.rumbleGain <= 0.01f) "0.0x" else String.format("%.1fx", state.rumbleGain),
                            value = state.rumbleGain.coerceIn(0.0f, 2.0f),
                            valueRange = 0.0f..2.0f,
                            steps = 19,
                            onValueChange = { raw ->
                                val snapped = ((raw * 10f).roundToInt() / 10f).coerceIn(0.0f, 2.0f)
                                onChangeRumbleGain(snapped)
                            }
                        )
                        Text(
                            text = stringResource(R.string.settings_bluetooth_haptics_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = ObsidianColors.TextSecondary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                        SettingsGroupDivider()
                        PsSettingSwitchRow(
                            title = stringResource(R.string.preferences_motion_enabled_title),
                            subtitle = stringResource(R.string.preferences_motion_enabled_summary),
                            checked = state.motionEnabled,
                            onCheckedChange = onToggleMotion
                        )
                    }
                }
            }

            SettingsTab.REMOTE -> {
                item { PsSectionHeader(stringResource(R.string.settings_tab_remote)) }
                item {
                    SettingsGroupCard {
                        Text(
                            text = if (state.psnAccountId.isNullOrBlank()) {
                                stringResource(R.string.settings_psn_not_signed_in)
                            } else {
                                stringResource(R.string.settings_psn_signed_in_as, state.psnAccountId)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = ObsidianColors.TextSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
                item {
                    PsPrimaryButton(
                        text = stringResource(R.string.settings_psn_login_action),
                        icon = PsIcons.Cloud,
                        onClick = onOpenPsnLogin,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        PsSecondaryButton(
                            text = stringResource(R.string.settings_psn_refresh_token),
                            onClick = onRefreshPsnToken,
                            modifier = Modifier.weight(1f)
                        )
                        PsSecondaryButton(
                            text = stringResource(R.string.settings_psn_discover_cloud),
                            onClick = onDiscoverPsnCloudHosts,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (state.psnCloudHosts.isNotEmpty()) {
                    item {
                        SettingsGroupCard {
                            state.psnCloudHosts.forEachIndexed { idx, duid ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = duid,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = ObsidianColors.TextPrimary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    PsIconAction(
                                        icon = PsIcons.Power,
                                        contentDescription = stringResource(R.string.action_wakeup),
                                        tint = ObsidianColors.Warning,
                                        onClick = { onWakePsnCloudHost(duid) }
                                    )
                                }
                                if (idx < state.psnCloudHosts.lastIndex) {
                                    SettingsGroupDivider()
                                }
                            }
                        }
                    }
                }
            }

            SettingsTab.CONFIG -> {
                item { PsSectionHeader(stringResource(R.string.settings_tab_config)) }
                item {
                    val profileOptions = state.profiles.map { it to it }
                    SettingsGroupCard {
                        PsSettingDropdownRow(
                            title = stringResource(R.string.settings_active_profile),
                            selectedLabel = state.activeProfile,
                            options = profileOptions,
                            onSelect = onSelectProfile
                        )
                    }
                }
                item {
                    PsSecondaryButton(
                        text = stringResource(R.string.settings_create_profile),
                        icon = PsIcons.Add,
                        onClick = onCreateProfile,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        PsPrimaryButton(
                            text = stringResource(R.string.settings_export_config),
                            onClick = onExportConfig,
                            modifier = Modifier.weight(1f)
                        )
                        PsSecondaryButton(
                            text = stringResource(R.string.settings_import_config),
                            onClick = onImportConfig,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                item { PsSectionHeader("近期串流日志") }
                if (state.recentLogFiles.isEmpty()) {
                    item {
                        Text(
                            text = "暂无已记录的会话日志文件。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ObsidianColors.TextSecondary
                        )
                    }
                } else {
                    item {
                        SettingsGroupCard {
                            state.recentLogFiles.forEachIndexed { idx, filename ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onShareLogFile(filename) }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = filename,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ObsidianColors.TextPrimary,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "分享",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = ObsidianColors.FocusRing
                                    )
                                }
                                if (idx < state.recentLogFiles.lastIndex) {
                                    SettingsGroupDivider()
                                }
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}
