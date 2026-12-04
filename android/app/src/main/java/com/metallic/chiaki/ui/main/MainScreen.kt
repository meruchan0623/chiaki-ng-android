// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.metallic.chiaki.R
import com.metallic.chiaki.common.DiscoveredDisplayHost
import com.metallic.chiaki.common.DisplayHost
import com.metallic.chiaki.common.ManualDisplayHost
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.ui.components.PsIconAction
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.components.psFocusRing
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.theme.ObsidianColors

@Composable
fun MainScreen(
    hosts: List<DisplayHost>,
    discoveryActive: Boolean,
    onToggleDiscovery: () -> Unit,
    onOpenSettings: () -> Unit,
    onAddManual: () -> Unit,
    onRegisterConsole: () -> Unit,
    onConnectHost: (DisplayHost) -> Unit,
    onWakeHost: (DisplayHost) -> Unit,
    onEditHost: (ManualDisplayHost) -> Unit,
    onDeleteHost: (ManualDisplayHost) -> Unit
) {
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
                columns = GridCells.Adaptive(minSize = 300.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(
                    hosts,
                    key = { index, host ->
                        "${index}_${host.host}_${host.registeredHost?.id}_${host is ManualDisplayHost}"
                    }
                ) { _, host ->
                    ConsoleHostCard(
                        host = host,
                        onConnect = { onConnectHost(host) },
                        onWake = { onWakeHost(host) },
                        onEdit = if (host is ManualDisplayHost) ({ onEditHost(host) }) else null,
                        onDelete = if (host is ManualDisplayHost) ({ onDeleteHost(host) }) else null
                    )
                }
            }
        }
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

@Composable
private fun ConsoleHostCard(
    host: DisplayHost,
    onConnect: () -> Unit,
    onWake: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    val interactionSource = remember { MutableInteractionSource() }
    val discovered = host as? DiscoveredDisplayHost
    val isReady = discovered?.discoveredHost?.state == DiscoveryHost.State.READY
    val isStandby = discovered?.discoveredHost?.state == DiscoveryHost.State.STANDBY
    val statusColor = when {
        isReady -> ObsidianColors.Success
        isStandby -> ObsidianColors.Warning
        else -> ObsidianColors.TextSecondary
    }
    val statusLabel = when {
        isReady -> stringResource(R.string.host_state_ready)
        isStandby -> stringResource(R.string.host_state_standby)
        else -> stringResource(R.string.host_state_manual)
    }

    Surface(
        color = ObsidianColors.SurfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 148.dp)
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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = host.name ?: host.host,
                        style = MaterialTheme.typography.titleMedium,
                        color = ObsidianColors.TextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = host.host,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ObsidianColors.TextSecondary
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

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PsPrimaryButton(
                    text = if (host.registeredHost != null) {
                        stringResource(R.string.action_connect)
                    } else {
                        stringResource(R.string.action_register_console)
                    },
                    icon = PsIcons.Play,
                    onClick = onConnect,
                    modifier = Modifier.weight(1f)
                )
                if (host.registeredHost != null) {
                    PsIconAction(
                        icon = PsIcons.Power,
                        contentDescription = stringResource(R.string.action_wakeup),
                        tint = ObsidianColors.Warning,
                        onClick = onWake
                    )
                }
                if (onEdit != null) {
                    PsIconAction(
                        icon = PsIcons.Edit,
                        contentDescription = stringResource(R.string.action_edit),
                        onClick = onEdit
                    )
                }
                if (onDelete != null) {
                    PsIconAction(
                        icon = PsIcons.Delete,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = ObsidianColors.Error,
                        onClick = onDelete
                    )
                }
            }
        }
    }
}
