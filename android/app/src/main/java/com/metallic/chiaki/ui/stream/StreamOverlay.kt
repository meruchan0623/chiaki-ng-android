// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.stream

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metallic.chiaki.R
import com.metallic.chiaki.render.ScaleMode
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.SharpeningMode
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.components.PsSettingDropdownRow
import com.metallic.chiaki.ui.components.PsSettingSliderRow
import com.metallic.chiaki.ui.components.PsSettingSwitchRow
import com.metallic.chiaki.ui.components.psFocusRing
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.theme.ObsidianColors
import kotlin.math.roundToInt

data class StreamTelemetryStats(
    val rttMs: Int = 0,
    val packetLossPercent: Double = 0.0,
    val packetsLost: Long = 0L,
    val bitrateMbps: Double = 15.0,
    val resolutionHeight: Int = 1080,
    val fps: Int = 60,
    val codecLabel: String = "H265"
)

@Composable
fun StreamHudOverlay(
    visible: Boolean,
    hasPhysicalGamepad: Boolean,
    virtualPadEnabled: Boolean,
    touchpadOnlyEnabled: Boolean,
    shaderConfig: ShaderConfig,
    telemetry: StreamTelemetryStats,
    showDebugHud: Boolean,
    onDismiss: () -> Unit,
    onToggleVirtualPad: () -> Unit,
    onToggleTouchpadOnly: () -> Unit,
    onEnterEditLayout: () -> Unit,
    onSendPsPulse: () -> Unit,
    onUpdateShader: (ShaderConfig) -> Unit,
    onToggleDebugHud: (Boolean) -> Unit,
    onRequestQuit: () -> Unit
) {
    var visualAdjustExpanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        // Ultra-compact borderless desktop-grade telemetry strip in top-right black bar (default ON)
        if (showDebugHud) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .displayCutoutPadding()
                    .padding(top = if (virtualPadEnabled) 84.dp else 28.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                horizontalAlignment = Alignment.End
            ) {
                TelemetryBadgeRow(
                    icon = PsIcons.Latency,
                    value = "${telemetry.rttMs}ms",
                    tint = (if (telemetry.rttMs <= 30) ObsidianColors.FocusRing else ObsidianColors.Warning).copy(alpha = 0.85f)
                )
                TelemetryBadgeRow(
                    icon = PsIcons.PacketLoss,
                    value = String.format("%.1f%%", telemetry.packetLossPercent),
                    tint = (if (telemetry.packetLossPercent < 1.0) ObsidianColors.Success else ObsidianColors.Error).copy(alpha = 0.85f)
                )
                TelemetryBadgeRow(
                    icon = PsIcons.Close,
                    value = "${telemetry.packetsLost} drop",
                    tint = (if (telemetry.packetsLost == 0L) ObsidianColors.TextSecondary else ObsidianColors.Warning).copy(alpha = 0.82f)
                )
                TelemetryBadgeRow(
                    icon = PsIcons.Bitrate,
                    value = String.format("%.1fM", telemetry.bitrateMbps),
                    tint = ObsidianColors.TextPrimary.copy(alpha = 0.82f)
                )
                TelemetryBadgeRow(
                    icon = PsIcons.Display,
                    value = "${telemetry.resolutionHeight}p·${telemetry.fps}",
                    tint = ObsidianColors.TextSecondary.copy(alpha = 0.82f)
                )
                TelemetryBadgeRow(
                    icon = PsIcons.Shader,
                    value = telemetry.codecLabel,
                    tint = ObsidianColors.PrimaryBright.copy(alpha = 0.82f)
                )
            }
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
                    .widthIn(min = 320.dp, max = 560.dp)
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
                    Text(
                        text = stringResource(
                            if (hasPhysicalGamepad) {
                                R.string.stream_status_gamepad_auto_mic
                            } else {
                                R.string.stream_status_touch_auto_mic
                            }
                        ),
                        style = TextStyle(fontSize = 10.sp, lineHeight = 13.sp),
                        color = ObsidianColors.TextSecondary
                    )

                    Spacer(Modifier.height(8.dp))

                    // Compact horizontal main action bar
                    Row(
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
                                SharpeningMode.RCAS to stringResource(R.string.sharpen_mode_rcas)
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
private fun TelemetryBadgeRow(
    icon: ImageVector,
    value: String,
    tint: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.End)
    ) {
        Text(
            text = value,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                lineHeight = 10.5.sp,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.85f),
                    offset = Offset(1f, 1f),
                    blurRadius = 2f
                )
            ),
            color = tint
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(10.dp)
        )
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
