// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.stream

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import com.metallic.chiaki.R
import com.metallic.chiaki.render.ScaleMode
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.SharpeningMode
import com.metallic.chiaki.render.VideoPreset
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.components.PsSettingDropdownRow
import com.metallic.chiaki.ui.components.PsSettingSliderRow
import com.metallic.chiaki.ui.components.PsSettingSwitchRow
import com.metallic.chiaki.ui.components.psFocusRing
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.settings.HudVideoPresetStrip
import com.metallic.chiaki.ui.theme.ObsidianColors
import kotlin.math.roundToInt

data class StreamTelemetryStats(
    val rttMs: Int = 0,
    val packetLossPercent: Double = 0.0,
    val packetsLost: Long = 0L,
    val bitrateMbps: Double = 0.0,
    val measuredFps: Double = 0.0,
    val resolutionHeight: Int = 1080,
    val fps: Int = 60,
    val codecLabel: String = "H265",
    val zeroCopyHwc: Boolean = true,
    val videoDecodedFrames: Long = 0L,
    val audioXruns: Long = 0L,
    val elapsedSeconds: Long = 0L,
    val frameTimeMs: Double = 0.0,
    val effectiveContentFps: Double = -1.0,
    val targetRefreshHz: Float = 0f,
    val displayRefreshHz: Float = 60f,
    val refreshRatePolicy: String = "adaptive_throttle",
    val refreshSwitchCount: Int = 0,
    val videoStatsValid: Boolean = false,
    val targetBitrateMbps: Double = -1.0,
    val inputSubmitMs: Double = -1.0,
    val localFrameWaitMs: Double = -1.0,
    val frameArrivalFps: Double = -1.0,
    val recentPipelineDropped: Long = 0L
)

object StreamTelemetryFormatter {
    fun formatDuration(elapsedSeconds: Long): String {
        val safeSeconds = elapsedSeconds.coerceAtLeast(0L)
        val hours = safeSeconds / 3600L
        val minutes = (safeSeconds % 3600L) / 60L
        val seconds = safeSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun formatFps(fps: Double): String =
        if (fps < 0.0) "— fps" else "${fps.roundToInt()} fps"

    fun formatEffectiveContentFps(fps: Double): String =
        if (fps < 0.0) "— fps" else "≈ ${fps.roundToInt()} fps"

    fun formatBitrate(bitrateMbps: Double): String {
        if (bitrateMbps < 0.0) return "—"
        return if (bitrateMbps < 1.0) {
            String.format(Locale.US, "%.1f Kbps", bitrateMbps * 1000.0)
        } else {
            String.format(Locale.US, "%.1f Mbps", bitrateMbps)
        }
    }

    fun formatRtt(rttMs: Int): String =
        if (rttMs < 0) "— ms" else "$rttMs ms"

    fun formatFrameTime(frameTimeMs: Double): String =
        if (frameTimeMs < 0.0) "— ms frm." else "${frameTimeMs.roundToInt()} ms frm."

    fun formatLoss(packetLossPercent: Double): String =
        if (packetLossPercent < 0.0) "—% loss"
        else String.format(Locale.US, "%.1f%% loss", packetLossPercent.coerceIn(0.0, 100.0))

    fun formatResolution(resolutionHeight: Int): String =
        "${resolutionHeight.coerceAtLeast(0)}P"

    fun formatInputSubmit(ms: Double): String =
        if (ms < 0.0) "in —" else String.format(Locale.US, "in %.1fms", ms)

    fun buildLines(telemetry: StreamTelemetryStats): List<String> = listOf(
        formatDuration(telemetry.elapsedSeconds),
        formatFps(telemetry.measuredFps),
        formatBitrate(telemetry.bitrateMbps),
        formatRtt(telemetry.rttMs),
        formatFrameTime(telemetry.frameTimeMs),
        formatLoss(telemetry.packetLossPercent),
        formatResolution(telemetry.resolutionHeight)
    )

    fun buildDetailedLines(telemetry: StreamTelemetryStats): List<String> {
        val fpsLine = if (telemetry.effectiveContentFps >= 0.0) {
            "${formatFps(telemetry.measuredFps)} (${formatEffectiveContentFps(telemetry.effectiveContentFps)})"
        } else {
            formatFps(telemetry.measuredFps)
        }
        val bitrateLine = if (telemetry.targetBitrateMbps >= 0.0 && telemetry.bitrateMbps >= 0.0) {
            "${formatBitrate(telemetry.bitrateMbps)} / ${formatBitrate(telemetry.targetBitrateMbps)}"
        } else {
            formatBitrate(telemetry.bitrateMbps)
        }
        val rttLine = if (telemetry.inputSubmitMs >= 0.0) {
            "${formatRtt(telemetry.rttMs)} · ${formatInputSubmit(telemetry.inputSubmitMs)}"
        } else {
            formatRtt(telemetry.rttMs)
        }
        val frameLine = if (telemetry.localFrameWaitMs >= 0.0) {
            String.format(Locale.US, "%s · wait %.1fms", formatFrameTime(telemetry.frameTimeMs), telemetry.localFrameWaitMs)
        } else {
            formatFrameTime(telemetry.frameTimeMs)
        }
        val lossLine = if (telemetry.recentPipelineDropped > 0L) {
            "${formatLoss(telemetry.packetLossPercent)} · drop ${telemetry.recentPipelineDropped}"
        } else {
            formatLoss(telemetry.packetLossPercent)
        }
        return listOf(
            formatDuration(telemetry.elapsedSeconds),
            fpsLine,
            bitrateLine,
            rttLine,
            frameLine,
            lossLine,
            formatResolution(telemetry.resolutionHeight)
        )
    }
}

@Composable
fun StreamHudOverlay(
    visible: Boolean,
    hasPhysicalGamepad: Boolean,
    virtualPadEnabled: Boolean,
    touchpadOnlyEnabled: Boolean,
    micMuted: Boolean,
    shaderConfig: ShaderConfig,
    telemetry: StreamTelemetryStats = StreamTelemetryStats(),
    showDebugHud: Boolean,
    onDismiss: () -> Unit,
    onToggleVirtualPad: () -> Unit,
    onToggleTouchpadOnly: () -> Unit,
    onEnterEditLayout: () -> Unit,
    onSendPsPulse: () -> Unit,
    onToggleMic: () -> Unit,
    onRefreshIdr: () -> Unit,
    onEnterPip: () -> Unit,
    onUpdateShader: (ShaderConfig) -> Unit,
    onToggleDebugHud: (Boolean) -> Unit,
    onRequestQuit: () -> Unit,
    videoPresets: List<VideoPreset> = emptyList(),
    activeVideoPresetId: String = "",
    isVideoPresetDirty: Boolean = false,
    onSelectVideoPreset: (VideoPreset) -> Unit = {},
    onSaveNewVideoPreset: (String) -> Unit = {},
    telemetryProvider: (() -> StreamTelemetryStats)? = null,
    controllerStatusLabel: String? = null
) {
    var visualAdjustExpanded by remember { mutableStateOf(false) }
    val readTelemetry: () -> StreamTelemetryStats = { telemetryProvider?.invoke() ?: telemetry }

    Box(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        // Compact UU Remote-style translucent monospace telemetry card in top-right (default ON)
        if (showDebugHud) {
            UuStyleTelemetryCard(
                readTelemetry = readTelemetry,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .displayCutoutPadding()
                    .padding(top = if (virtualPadEnabled) 84.dp else 28.dp, end = 12.dp)
            )
        }

        // Tap outside the floating card to dismiss the quick menu
        if (visible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        visualAdjustExpanded = false
                        onDismiss()
                    }
            )
        }

        // Compact top-center frosted floating quick menu card
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
        ) {
            Surface(
                color = ObsidianColors.Surface.copy(alpha = 0.92f),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, ObsidianColors.Outline.copy(alpha = 0.75f)),
                modifier = Modifier
                    .widthIn(min = 320.dp, max = 720.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { /* consume clicks inside card */ }
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Subtle 10.sp auto status line
                    val statusText = if (hasPhysicalGamepad && !controllerStatusLabel.isNullOrBlank()) {
                        stringResource(R.string.stream_status_named_gamepad_auto_mic, controllerStatusLabel)
                    } else {
                        stringResource(
                            if (hasPhysicalGamepad) {
                                R.string.stream_status_gamepad_auto_mic
                            } else {
                                R.string.stream_status_touch_auto_mic
                            }
                        )
                    }
                    Text(
                        text = statusText,
                        style = TextStyle(fontSize = 10.sp, lineHeight = 13.sp),
                        color = ObsidianColors.TextSecondary
                    )

                    Spacer(Modifier.height(8.dp))

                    // Compact horizontal main action bar
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        QuickMenuPill(
                            icon = PsIcons.Controller,
                            label = stringResource(R.string.stream_action_virtual_pad),
                            active = virtualPadEnabled,
                            onClick = onToggleVirtualPad
                        )

                        if (virtualPadEnabled) {
                            QuickMenuPill(
                                icon = null,
                                label = stringResource(R.string.stream_touchpad_only),
                                active = touchpadOnlyEnabled,
                                onClick = onToggleTouchpadOnly
                            )
                        }

                        QuickMenuPill(
                            icon = PsIcons.Edit,
                            label = stringResource(R.string.stream_action_edit_layout),
                            active = false,
                            onClick = {
                                visualAdjustExpanded = false
                                onEnterEditLayout()
                            }
                        )

                        QuickMenuPill(
                            icon = PsIcons.Shader,
                            label = stringResource(R.string.stream_action_visual_adjust),
                            active = visualAdjustExpanded || shaderConfig.needsGlPipeline(),
                            onClick = { visualAdjustExpanded = !visualAdjustExpanded }
                        )

                        QuickMenuPill(
                            icon = null,
                            label = "PS",
                            active = false,
                            onClick = onSendPsPulse
                        )

                        QuickMenuPill(
                            icon = PsIcons.Mic,
                            label = if (micMuted) "静音" else "麦克风",
                            active = !micMuted,
                            onClick = onToggleMic
                        )

                        QuickMenuPill(
                            icon = null,
                            label = "IDR",
                            active = false,
                            onClick = onRefreshIdr
                        )

                        QuickMenuPill(
                            icon = null,
                            label = "小窗",
                            active = false,
                            onClick = onEnterPip
                        )

                        // Compact 32.dp dark-red outlined Disconnect pill
                        val disconnectSource = remember { MutableInteractionSource() }
                        Surface(
                            color = ObsidianColors.Error.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, ObsidianColors.Error.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .height(32.dp)
                                .psFocusRing(RoundedCornerShape(16.dp), disconnectSource)
                                .clickable(interactionSource = disconnectSource, indication = null) {
                                    visualAdjustExpanded = false
                                    onRequestQuit()
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = PsIcons.Close,
                                    contentDescription = stringResource(R.string.action_disconnect),
                                    tint = ObsidianColors.Error,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = stringResource(R.string.action_disconnect),
                                    style = TextStyle(fontSize = 12.sp, lineHeight = 14.sp),
                                    color = ObsidianColors.Error
                                )
                            }
                        }
                    }

                    // In-place expandable Visual Adjust section
                    AnimatedVisibility(
                        visible = visualAdjustExpanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp)
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = ObsidianColors.Outline.copy(alpha = 0.55f)
                            )

                            if (videoPresets.isNotEmpty()) {
                                HudVideoPresetStrip(
                                    presets = videoPresets,
                                    activePresetId = activeVideoPresetId,
                                    isDirty = isVideoPresetDirty,
                                    onSelectPreset = onSelectVideoPreset,
                                    onSaveAsNew = onSaveNewVideoPreset
                                )
                            }

                            val currentTelemetry = readTelemetry()
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "动态刷新率：%s · 内容 %s · 目标 %.0f Hz · 屏幕 %.0f Hz · 切频 %d 次",
                                    currentTelemetry.refreshRatePolicy,
                                    StreamTelemetryFormatter.formatEffectiveContentFps(currentTelemetry.effectiveContentFps),
                                    if (currentTelemetry.targetRefreshHz > 0f) currentTelemetry.targetRefreshHz else currentTelemetry.displayRefreshHz,
                                    currentTelemetry.displayRefreshHz,
                                    currentTelemetry.refreshSwitchCount
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = ObsidianColors.TextSecondary
                            )

                            val scaleOptions = listOf(
                                ScaleMode.FIT to stringResource(R.string.scale_mode_fit),
                                ScaleMode.ZOOM_TO_FILL to stringResource(R.string.scale_mode_zoom_to_fill),
                                ScaleMode.STRETCH to stringResource(R.string.scale_mode_stretch)
                            )
                            PsSettingDropdownRow(
                                title = stringResource(R.string.settings_scale_mode),
                                selectedLabel = scaleOptions.first { it.first == shaderConfig.scaleMode }.second,
                                options = scaleOptions,
                                onSelect = { onUpdateShader(shaderConfig.copy(scaleMode = it)) }
                            )

                            PsSettingSliderRow(
                                title = stringResource(R.string.settings_shadow_boost),
                                valueLabel = "${shaderConfig.shadowBoostPercent}%",
                                value = shaderConfig.shadowBoostPercent.toFloat(),
                                valueRange = 0f..100f,
                                onValueChange = {
                                    onUpdateShader(shaderConfig.copy(shadowBoostPercent = it.roundToInt()))
                                }
                            )

                            val sharpenOptions = listOf(
                                SharpeningMode.OFF to stringResource(R.string.sharpen_mode_off),
                                SharpeningMode.CAS to stringResource(R.string.sharpen_mode_cas),
                                SharpeningMode.RCAS to stringResource(R.string.sharpen_mode_rcas),
                                SharpeningMode.FSR to stringResource(R.string.sharpen_mode_fsr)
                            )
                            PsSettingDropdownRow(
                                title = stringResource(R.string.settings_sharpening_mode),
                                selectedLabel = sharpenOptions.first { it.first == shaderConfig.sharpeningMode }.second,
                                options = sharpenOptions,
                                onSelect = { onUpdateShader(shaderConfig.copy(sharpeningMode = it)) }
                            )

                            if (shaderConfig.sharpeningMode != SharpeningMode.OFF) {
                                PsSettingSliderRow(
                                    title = stringResource(R.string.settings_sharpening_strength),
                                    valueLabel = "${(shaderConfig.sharpeningStrength * 100).roundToInt()}%",
                                    value = shaderConfig.sharpeningStrength,
                                    valueRange = 0f..1f,
                                    onValueChange = { onUpdateShader(shaderConfig.copy(sharpeningStrength = it)) }
                                )
                            }

                            PsSettingSwitchRow(
                                title = stringResource(R.string.settings_debanding),
                                checked = shaderConfig.debandingEnabled,
                                onCheckedChange = { onUpdateShader(shaderConfig.copy(debandingEnabled = it)) }
                            )

                            PsSettingSwitchRow(
                                title = stringResource(R.string.stream_debug_hud),
                                checked = showDebugHud,
                                onCheckedChange = onToggleDebugHud
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickMenuPill(
    icon: ImageVector?,
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val bgColor = if (active) ObsidianColors.Primary.copy(alpha = 0.28f) else ObsidianColors.SurfaceVariant
    val fgColor = if (active) ObsidianColors.FocusRing else ObsidianColors.TextPrimary
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .defaultMinSize(minHeight = 36.dp)
            .psFocusRing(RoundedCornerShape(18.dp), source)
            .clickable(interactionSource = source, indication = null, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = fgColor,
                    modifier = Modifier.size(15.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = fgColor
            )
        }
    }
}

@Composable
private fun UuStyleTelemetryCard(
    readTelemetry: () -> StreamTelemetryStats,
    modifier: Modifier = Modifier
) {
    val telemetry = readTelemetry()
    val lines = remember(
        telemetry.elapsedSeconds,
        telemetry.measuredFps,
        telemetry.effectiveContentFps,
        telemetry.bitrateMbps,
        telemetry.targetBitrateMbps,
        telemetry.rttMs,
        telemetry.inputSubmitMs,
        telemetry.frameTimeMs,
        telemetry.localFrameWaitMs,
        telemetry.packetLossPercent,
        telemetry.recentPipelineDropped,
        telemetry.resolutionHeight
    ) {
        StreamTelemetryFormatter.buildDetailedLines(telemetry)
    }

    Surface(
        modifier = modifier,
        color = Color.Black.copy(alpha = 0.68f),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(1.5.dp),
            horizontalAlignment = Alignment.Start
        ) {
            lines.forEach { line ->
                Text(
                    text = line,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp,
                        lineHeight = 12.5.sp,
                        fontFeatureSettings = "tnum"
                    ),
                    color = Color(0xFFE0E0E0)
                )
            }
        }
    }
}

@Composable
fun StreamQuitDialog(
    onDismiss: () -> Unit,
    onDisconnectOnly: () -> Unit,
    onDisconnectAndSleep: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.Surface,
        title = {
            Text(
                text = stringResource(R.string.stream_quit_title),
                color = ObsidianColors.TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.stream_quit_message),
                    color = ObsidianColors.TextSecondary
                )
                PsPrimaryButton(
                    text = stringResource(R.string.action_disconnect_and_sleep),
                    icon = PsIcons.Power,
                    onClick = onDisconnectAndSleep,
                    modifier = Modifier.fillMaxWidth()
                )
                PsSecondaryButton(
                    text = stringResource(R.string.action_disconnect_only),
                    onClick = onDisconnectOnly,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            PsSecondaryButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss
            )
        }
    )
}

@Composable
fun RemoteKeyboardDialog(
    initialText: String,
    onDismiss: () -> Unit,
    onTextChanged: (String) -> Unit,
    onAccept: (String) -> Unit
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.Surface,
        title = {
            Text(
                text = "主机键盘输入",
                color = ObsidianColors.TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "输入文本将实时同步至 PlayStation 文本框",
                    style = MaterialTheme.typography.bodySmall,
                    color = ObsidianColors.TextSecondary
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        onTextChanged(it)
                    },
                    singleLine = false,
                    placeholder = { Text("输入内容…", color = Color.Gray) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            PsPrimaryButton(
                text = "确认发送",
                onClick = { onAccept(text) }
            )
        },
        dismissButton = {
            PsSecondaryButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss
            )
        }
    )
}

@Composable
fun ConsolePinEntryDialog(
    onDismiss: () -> Unit,
    onSubmitPin: (String) -> Unit
) {
    var pin by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.Surface,
        title = {
            Text(
                text = stringResource(R.string.stream_pin_title),
                color = ObsidianColors.TextPrimary
            )
        },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.stream_pin_message),
                    color = ObsidianColors.TextSecondary
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) pin = it },
                    singleLine = true,
                    placeholder = { Text("0000", color = Color.Gray) }
                )
            }
        },
        confirmButton = {
            PsPrimaryButton(
                text = stringResource(R.string.action_confirm),
                enabled = pin.length == 4,
                onClick = { onSubmitPin(pin) }
            )
        },
        dismissButton = {
            PsSecondaryButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss
            )
        }
    )
}
