// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metallic.chiaki.R
import com.metallic.chiaki.common.ConsoleChannelState
import com.metallic.chiaki.common.ConsoleQualityPreset
import com.metallic.chiaki.common.UnifiedDisplayHost
import com.metallic.chiaki.main.LobbyHostPowerState
import com.metallic.chiaki.main.LobbyPinPrompt
import com.metallic.chiaki.main.LobbyPowerAction
import com.metallic.chiaki.main.LobbyPowerPolicy
import com.metallic.chiaki.main.LobbyPowerStatus
import com.metallic.chiaki.ui.components.PsIconAction
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.components.psFocusRing
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.theme.ObsidianColors

@Composable
fun MainScreen(
    hosts: List<UnifiedDisplayHost>,
    discoveryActive: Boolean,
    streamerMode: Boolean,
    powerStates: Map<String, LobbyHostPowerState> = emptyMap(),
    pinPrompt: LobbyPinPrompt? = null,
    onToggleDiscovery: () -> Unit,
    onOpenSettings: () -> Unit,
    onAddManual: () -> Unit,
    onRegisterConsole: () -> Unit,
    onConnectHost: (UnifiedDisplayHost) -> Unit,
    onWakeHost: (UnifiedDisplayHost) -> Unit,
    onSleepHost: (UnifiedDisplayHost) -> Unit = {},
    onPowerButtonClick: (UnifiedDisplayHost) -> Unit = onWakeHost,
    onCancelPowerOp: (UnifiedDisplayHost) -> Unit = {},
    onSubmitPowerPin: (String, String) -> Unit = { _, _ -> },
    onDismissPowerPin: (String) -> Unit = {},
    onEditManualHost: (UnifiedDisplayHost) -> Unit,
    onDeleteHost: (UnifiedDisplayHost) -> Unit,
    onRenameHost: (UnifiedDisplayHost, String?) -> Unit,
    onSelectQualityPreset: (UnifiedDisplayHost, ConsoleQualityPreset) -> Unit,
    onPinShortcut: (UnifiedDisplayHost) -> Unit
) {
    var renamingHost by remember { mutableStateOf<UnifiedDisplayHost?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.Background)
            .navigationBarsPadding()
    ) {
        // Obsidian Blue Top Bar
        Surface(color = ObsidianColors.Surface, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = PsIcons.Console,
                        contentDescription = null,
                        tint = ObsidianColors.PrimaryBright,
                        modifier = Modifier.size(28.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            color = ObsidianColors.TextPrimary
                        )
                        Text(
                            text = if (discoveryActive) {
                                stringResource(R.string.main_discovery_active)
                            } else {
                                stringResource(R.string.main_discovery_paused)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (discoveryActive) ObsidianColors.FocusRing else ObsidianColors.TextSecondary
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TopBarPillButton(
                        icon = PsIcons.Discovery,
                        label = stringResource(R.string.action_discovery),
                        highlighted = discoveryActive,
                        onClick = onToggleDiscovery
                    )
                    TopBarPillButton(
                        icon = PsIcons.Settings,
                        label = stringResource(R.string.title_settings),
                        highlighted = false,
                        onClick = onOpenSettings
                    )
                }
            }
        }

        // Action strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PsPrimaryButton(
                text = stringResource(R.string.action_register_console),
                icon = PsIcons.Add,
                onClick = onRegisterConsole
            )
            PsSecondaryButton(
                text = stringResource(R.string.action_add_manual),
                icon = PsIcons.Console,
                onClick = onAddManual
            )
        }

        if (hosts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = PsIcons.Discovery,
                        contentDescription = null,
                        tint = ObsidianColors.PrimaryBright,
                        modifier = Modifier.size(48.dp)
                    )
                    Text(
                        text = stringResource(
                            if (discoveryActive) {
                                R.string.display_hosts_empty_discovery_on_info
                            } else {
                                R.string.display_hosts_empty_discovery_off_info
                            }
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = ObsidianColors.TextSecondary
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 310.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(hosts, key = { it.uniqueKey }) { host ->
                    ConsoleHostCard(
                        host = host,
                        streamerMode = streamerMode,
                        powerState = powerStates[host.uniqueKey] ?: LobbyHostPowerState(),
                        onConnect = { onConnectHost(host) },
                        onWake = { onWakeHost(host) },
                        onSleep = { onSleepHost(host) },
                        onPowerButtonClick = { onPowerButtonClick(host) },
                        onCancelPowerOp = { onCancelPowerOp(host) },
                        onRename = {
                            renameDraft = host.metadata?.customAlias ?: host.name.orEmpty()
                            renamingHost = host
                        },
                        onSelectPreset = { preset -> onSelectQualityPreset(host, preset) },
                        onPinShortcut = { onPinShortcut(host) },
                        onEditManual = if (host.manualHost != null) ({ onEditManualHost(host) }) else null,
                        onDelete = if (host.manualHost != null || host.registeredHost != null) ({ onDeleteHost(host) }) else null
                    )
                }
            }
        }
    }

    val targetHost = renamingHost
    if (targetHost != null) {
        AlertDialog(
            onDismissRequest = { renamingHost = null },
            containerColor = ObsidianColors.SurfaceElevated,
            title = { Text("主机快捷改名", color = ObsidianColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "留空则恢复默认名称（${targetHost.discoveredHost?.hostName ?: targetHost.registeredHost?.serverNickname ?: "PlayStation"}）",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ObsidianColors.TextSecondary
                    )
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        singleLine = true,
                        label = { Text("自定义备注名") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onRenameHost(targetHost, renameDraft.trim().takeIf { it.isNotEmpty() })
                    renamingHost = null
                }) {
                    Text("保存", color = ObsidianColors.FocusRing)
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingHost = null }) {
                    Text("取消", color = ObsidianColors.TextSecondary)
                }
            }
        )
    }

    if (pinPrompt != null) {
        var pinDraft by remember(pinPrompt.hostKey, pinPrompt.pinIncorrect) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onDismissPowerPin(pinPrompt.hostKey) },
            containerColor = ObsidianColors.SurfaceElevated,
            title = {
                Text(
                    text = "输入主机登录 PIN",
                    color = ObsidianColors.TextPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (pinPrompt.pinIncorrect) {
                            "${pinPrompt.hostLabel} 的 PIN 码不正确，请重新输入 4 位数字"
                        } else {
                            "将 ${pinPrompt.hostLabel} 切换到待机需要验证 4 位 PlayStation 登录 PIN 码"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (pinPrompt.pinIncorrect) ObsidianColors.Error else ObsidianColors.TextSecondary
                    )
                    OutlinedTextField(
                        value = pinDraft,
                        onValueChange = { value ->
                            if (value.length <= 4 && value.all(Char::isDigit)) {
                                pinDraft = value
                            }
                        },
                        singleLine = true,
                        placeholder = { Text("0000") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pinDraft.length == 4,
                    onClick = { onSubmitPowerPin(pinPrompt.hostKey, pinDraft) }
                ) {
                    Text("确认", color = ObsidianColors.FocusRing)
                }
            },
            dismissButton = {
                TextButton(onClick = { onDismissPowerPin(pinPrompt.hostKey) }) {
                    Text("取消", color = ObsidianColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun TopBarPillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val bgColor = if (highlighted) ObsidianColors.Primary.copy(alpha = 0.28f) else ObsidianColors.SurfaceVariant
    val fgColor = if (highlighted) ObsidianColors.FocusRing else ObsidianColors.TextPrimary
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .psFocusRing(RoundedCornerShape(24.dp), interactionSource)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = fgColor,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = fgColor
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConsoleHostCard(
    host: UnifiedDisplayHost,
    streamerMode: Boolean,
    powerState: LobbyHostPowerState,
    onConnect: () -> Unit,
    onWake: () -> Unit,
    onSleep: () -> Unit,
    onPowerButtonClick: () -> Unit,
    onCancelPowerOp: () -> Unit,
    onRename: () -> Unit,
    onSelectPreset: (ConsoleQualityPreset) -> Unit,
    onPinShortcut: () -> Unit,
    onEditManual: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    val interactionSource = remember { MutableInteractionSource() }
    var menuExpanded by remember { mutableStateOf(false) }
    var presetMenuExpanded by remember { mutableStateOf(false) }
    val powerAction = LobbyPowerPolicy.resolvePrimaryPowerAction(host)

    val (statusLabel, statusColor) = when {
        powerState.status == LobbyPowerStatus.WAKING -> "正在唤醒 (${powerState.elapsedSec}s)" to ObsidianColors.Warning
        powerState.status == LobbyPowerStatus.SLEEPING -> (powerState.message ?: "正在切换待机…") to ObsidianColors.PrimaryBright
        host.channelState == ConsoleChannelState.LAN_READY -> "局域网在线" to ObsidianColors.Success
        host.channelState == ConsoleChannelState.LAN_STANDBY -> "待机可唤醒" to ObsidianColors.Warning
        host.channelState == ConsoleChannelState.CLOUD_REMOTE -> "云端远程" to ObsidianColors.PrimaryBright
        host.channelState == ConsoleChannelState.OFFLINE_MEMORY -> "离线记忆" to ObsidianColors.TextSecondary
        else -> "手动未配对" to ObsidianColors.TextSecondary
    }

    val addressLine = when {
        streamerMode -> "•••.•••.•••.•••"
        host.host.isNotBlank() -> host.host
        !host.effectiveCloudDuid.isNullOrBlank() -> "PSN Cloud · ${host.effectiveCloudDuid?.takeLast(8)}"
        else -> host.registeredHost?.serverMac?.toString() ?: "未知地址"
    }

    val connectButtonText = when {
        host.registeredHost == null -> stringResource(R.string.action_register_console)
        host.channelState == ConsoleChannelState.LAN_STANDBY || host.channelState == ConsoleChannelState.OFFLINE_MEMORY -> "唤醒并连接"
        else -> stringResource(R.string.action_connect)
    }

    Surface(
        color = ObsidianColors.SurfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 160.dp)
            .psFocusRing(RoundedCornerShape(16.dp), interactionSource)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onConnect)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = ObsidianColors.Primary.copy(alpha = 0.22f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = if (host.isPS5) "PS5" else "PS4",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = ObsidianColors.PrimaryBright,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = host.name ?: host.host.ifBlank { "PlayStation" },
                            style = MaterialTheme.typography.titleMedium,
                            color = ObsidianColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = addressLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ObsidianColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    color = statusColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (!host.runningAppName.isNullOrBlank() || host.qualityPreset != ConsoleQualityPreset.GLOBAL) {
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    host.runningAppName?.let { app ->
                        Surface(
                            color = Color(0xFF14382A),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "正在游玩：$app",
                                style = MaterialTheme.typography.labelMedium,
                                color = ObsidianColors.Success,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (host.qualityPreset != ConsoleQualityPreset.GLOBAL) {
                        Surface(
                            color = ObsidianColors.SurfaceElevated,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = presetDisplayName(host.qualityPreset),
                                style = MaterialTheme.typography.labelMedium,
                                color = ObsidianColors.FocusRing,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PsPrimaryButton(
                    text = connectButtonText,
                    icon = PsIcons.Play,
                    onClick = onConnect,
                    modifier = Modifier.weight(1f)
                )
                if (powerAction != null || powerState.status != LobbyPowerStatus.IDLE) {
                    if (powerState.status != LobbyPowerStatus.IDLE) {
                        val progressInteraction = remember { MutableInteractionSource() }
                        val progressTint = if (powerState.status == LobbyPowerStatus.WAKING) {
                            ObsidianColors.Warning
                        } else {
                            ObsidianColors.PrimaryBright
                        }
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .psFocusRing(RoundedCornerShape(12.dp), progressInteraction)
                                .background(ObsidianColors.SurfaceVariant, RoundedCornerShape(12.dp))
                                .clickable(
                                    interactionSource = progressInteraction,
                                    indication = null,
                                    enabled = powerState.status == LobbyPowerStatus.WAKING,
                                    onClick = onCancelPowerOp
                                )
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = progressTint
                            )
                        }
                    } else {
                        PsIconAction(
                            icon = PsIcons.Power,
                            contentDescription = if (powerAction == LobbyPowerAction.SLEEP) "切换到待机" else "从待机恢复",
                            tint = if (powerAction == LobbyPowerAction.SLEEP) ObsidianColors.PrimaryBright else ObsidianColors.Warning,
                            onClick = onPowerButtonClick
                        )
                    }
                }
                Box {
                    PsIconAction(
                        icon = PsIcons.Tune,
                        contentDescription = "主机选项",
                        onClick = { menuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        if (powerAction == LobbyPowerAction.SLEEP) {
                            DropdownMenuItem(
                                text = { Text("切换到待机") },
                                onClick = {
                                    menuExpanded = false
                                    onSleep()
                                }
                            )
                        } else if (powerAction == LobbyPowerAction.WAKE) {
                            DropdownMenuItem(
                                text = { Text("从待机恢复") },
                                onClick = {
                                    menuExpanded = false
                                    onWake()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("快捷重命名") },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("画质预设：${presetDisplayName(host.qualityPreset)}") },
                            onClick = {
                                menuExpanded = false
                                presetMenuExpanded = true
                            }
                        )
                        if (host.registeredHost != null) {
                            DropdownMenuItem(
                                text = { Text("添加桌面直连快捷方式") },
                                onClick = {
                                    menuExpanded = false
                                    onPinShortcut()
                                }
                            )
                        }
                        if (onEditManual != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_edit)) },
                                onClick = {
                                    menuExpanded = false
                                    onEditManual()
                                }
                            )
                        }
                        if (onDelete != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_delete), color = ObsidianColors.Error) },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                }
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = presetMenuExpanded,
                        onDismissRequest = { presetMenuExpanded = false }
                    ) {
                        ConsoleQualityPreset.entries.forEach { preset ->
                            DropdownMenuItem(
                                text = { Text(presetDisplayName(preset)) },
                                onClick = {
                                    presetMenuExpanded = false
                                    onSelectPreset(preset)
                                }
                            )
                        }
                    }
                }
            }

            if (powerAction != null || powerState.status != LobbyPowerStatus.IDLE) {
                Spacer(Modifier.height(8.dp))
                val (secondaryText, secondaryEnabled, secondaryClick) = when {
                    powerState.status == LobbyPowerStatus.WAKING -> Triple(
                        "正在从待机恢复 (${powerState.elapsedSec}s) · 点击取消",
                        true,
                        onCancelPowerOp
                    )
                    powerState.status == LobbyPowerStatus.SLEEPING -> Triple(
                        powerState.message ?: "正在切换到待机…",
                        false,
                        {}
                    )
                    powerAction == LobbyPowerAction.SLEEP -> Triple(
                        "切换到待机",
                        true,
                        onSleep
                    )
                    else -> Triple(
                        "从待机恢复",
                        true,
                        onWake
                    )
                }
                PsSecondaryButton(
                    text = secondaryText,
                    icon = PsIcons.Power,
                    enabled = secondaryEnabled,
                    onClick = secondaryClick,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

private fun presetDisplayName(preset: ConsoleQualityPreset): String = when (preset) {
    ConsoleQualityPreset.GLOBAL -> "跟随全局默认"
    ConsoleQualityPreset.LOW_LATENCY -> "⚡ 竞技超低延迟"
    ConsoleQualityPreset.HDR_NATIVE -> "🌟 PS5 HDR 原画"
    ConsoleQualityPreset.WEAK_NETWORK -> "📶 弱网稳帧"
}
