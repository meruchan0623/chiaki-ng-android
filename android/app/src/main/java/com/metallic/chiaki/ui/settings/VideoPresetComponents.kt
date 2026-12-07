// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metallic.chiaki.render.VideoPreset
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.components.psFocusRing
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.theme.ObsidianColors

@Composable
fun VideoPresetManagerSection(
    presets: List<VideoPreset>,
    activePresetId: String,
    isDirty: Boolean,
    onSelectPreset: (VideoPreset) -> Unit,
    onSaveOverwrite: (VideoPreset) -> Unit,
    onSaveAsNew: (name: String, subtitle: String, includeStreamParams: Boolean) -> Unit,
    onRenamePreset: (VideoPreset, String, String) -> Unit,
    onDuplicatePreset: (VideoPreset, String) -> Unit,
    onDeletePreset: (VideoPreset) -> Unit,
    onResetBuiltIn: (VideoPreset) -> Unit,
    modifier: Modifier = Modifier
) {
    val activePreset = presets.firstOrNull { it.id == activePresetId }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    var renamingTarget by remember { mutableStateOf<VideoPreset?>(null) }
    var duplicatingTarget by remember { mutableStateOf<VideoPreset?>(null) }
    var deletingTarget by remember { mutableStateOf<VideoPreset?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            color = ObsidianColors.SurfaceVariant,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, ObsidianColors.Outline.copy(alpha = 0.7f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = activePreset?.name ?: "未选择预设",
                            style = MaterialTheme.typography.titleMedium,
                            color = ObsidianColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (isDirty) "当前画质参数已微调（尚未保存到预设）" else "当前画质参数与预设一致",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isDirty) ObsidianColors.Warning else ObsidianColors.TextSecondary
                        )
                    }
                    PresetBadge(
                        text = if (isDirty) "已修改" else "已同步",
                        color = if (isDirty) ObsidianColors.Warning else ObsidianColors.Success
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PsPrimaryButton(
                        text = "另存为新预设",
                        icon = PsIcons.Add,
                        onClick = { showSaveAsDialog = true },
                        modifier = Modifier.weight(1f)
                    )
                    if (activePreset != null && isDirty) {
                        if (activePreset.isBuiltIn) {
                            PsSecondaryButton(
                                text = "还原当前预设",
                                onClick = { onResetBuiltIn(activePreset) },
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            PsSecondaryButton(
                                text = "覆盖保存",
                                onClick = { onSaveOverwrite(activePreset) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        presets.forEach { preset ->
            val isActive = preset.id == activePresetId
            VideoPresetCard(
                preset = preset,
                isActive = isActive,
                isDirty = isActive && isDirty,
                onSelect = { onSelectPreset(preset) },
                onSaveOverwrite = { onSaveOverwrite(preset) },
                onResetBuiltIn = { onResetBuiltIn(preset) },
                onRename = { renamingTarget = preset },
                onDuplicate = { duplicatingTarget = preset },
                onDelete = { deletingTarget = preset }
            )
        }
    }

    if (showSaveAsDialog) {
        VideoPresetSaveAsDialog(
            title = "另存为画质预设",
            initialName = "",
            initialSubtitle = "",
            showExtendedFields = true,
            confirmLabel = "保存预设",
            onDismiss = { showSaveAsDialog = false },
            onConfirm = { name, subtitle, includeStreamParams ->
                showSaveAsDialog = false
                onSaveAsNew(name, subtitle, includeStreamParams)
            }
        )
    }

    renamingTarget?.let { target ->
        VideoPresetSaveAsDialog(
            title = "重命名画质预设",
            initialName = target.name,
            initialSubtitle = target.subtitle,
            showExtendedFields = true,
            showStreamParamsOption = false,
            confirmLabel = "保存",
            onDismiss = { renamingTarget = null },
            onConfirm = { newName, newSubtitle, _ ->
                renamingTarget = null
                onRenamePreset(target, newName, newSubtitle)
            }
        )
    }

    duplicatingTarget?.let { target ->
        VideoPresetSaveAsDialog(
            title = "复制画质预设",
            initialName = "${target.name} 副本",
            initialSubtitle = "",
            showExtendedFields = false,
            confirmLabel = "创建副本",
            onDismiss = { duplicatingTarget = null },
            onConfirm = { newName, _, _ ->
                duplicatingTarget = null
                onDuplicatePreset(target, newName)
            }
        )
    }

    deletingTarget?.let { target ->
        VideoPresetDeleteConfirmDialog(
            presetName = target.name,
            onDismiss = { deletingTarget = null },
            onConfirm = {
                deletingTarget = null
                onDeletePreset(target)
            }
        )
    }
}

@Composable
fun HudVideoPresetStrip(
    presets: List<VideoPreset>,
    activePresetId: String,
    isDirty: Boolean,
    onSelectPreset: (VideoPreset) -> Unit,
    onSaveAsNew: (name: String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showSaveDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = PsIcons.Shader,
                    contentDescription = null,
                    tint = ObsidianColors.PrimaryBright,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "画质预设",
                    style = MaterialTheme.typography.labelLarge,
                    color = ObsidianColors.TextPrimary
                )
                if (isDirty) {
                    PresetBadge(text = "已微调", color = ObsidianColors.Warning)
                }
            }

            PresetActionChip(
                label = "+ 存为新预设",
                highlighted = isDirty,
                onClick = { showSaveDialog = true }
            )
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(presets, key = { it.id }) { preset ->
                val selected = preset.id == activePresetId
                val interactionSource = remember { MutableInteractionSource() }
                Surface(
                    color = if (selected) {
                        ObsidianColors.Primary.copy(alpha = 0.28f)
                    } else {
                        ObsidianColors.SurfaceVariant
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) ObsidianColors.FocusRing else ObsidianColors.Outline
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .psFocusRing(RoundedCornerShape(10.dp), interactionSource)
                        .clickable(interactionSource = interactionSource, indication = null) {
                            onSelectPreset(preset)
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (selected && isDirty) "${preset.name} *" else preset.name,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) ObsidianColors.FocusRing else ObsidianColors.TextPrimary,
                            maxLines = 1
                        )
                        PresetBadge(
                            text = if (preset.usesGlPipeline) "GL" else "HWC",
                            color = if (preset.usesGlPipeline) ObsidianColors.PrimaryBright else ObsidianColors.Success
                        )
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        VideoPresetSaveAsDialog(
            title = "保存当前画质为预设",
            initialName = "",
            initialSubtitle = "",
            showExtendedFields = false,
            confirmLabel = "保存",
            onDismiss = { showSaveDialog = false },
            onConfirm = { name, _, _ ->
                showSaveDialog = false
                onSaveAsNew(name)
            }
        )
    }
}

@Composable
private fun VideoPresetCard(
    preset: VideoPreset,
    isActive: Boolean,
    isDirty: Boolean,
    onSelect: () -> Unit,
    onSaveOverwrite: () -> Unit,
    onResetBuiltIn: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        color = if (isActive) ObsidianColors.SurfaceElevated else ObsidianColors.SurfaceVariant,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) ObsidianColors.FocusRing else ObsidianColors.Outline.copy(alpha = 0.7f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .psFocusRing(RoundedCornerShape(14.dp), interactionSource)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onSelect)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = preset.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isActive) ObsidianColors.FocusRing else ObsidianColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PresetBadge(
                        text = if (preset.isBuiltIn) "内置" else "自定义",
                        color = if (preset.isBuiltIn) ObsidianColors.TextSecondary else ObsidianColors.PrimaryBright
                    )
                    PresetBadge(
                        text = if (preset.usesGlPipeline) "GL" else "零拷贝",
                        color = if (preset.usesGlPipeline) ObsidianColors.PrimaryBright else ObsidianColors.Success
                    )
                    if (preset.streamParams != null) {
                        PresetBadge(text = "含串流策略", color = ObsidianColors.FocusRing)
                    }
                    if (isDirty) {
                        PresetBadge(text = "已修改", color = ObsidianColors.Warning)
                    }
                }
            }

            if (preset.subtitle.isNotBlank()) {
                Text(
                    text = preset.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianColors.TextSecondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PresetActionChip(
                    label = if (isActive) "当前使用" else "应用",
                    highlighted = isActive,
                    onClick = onSelect
                )
                if (isDirty) {
                    if (preset.isBuiltIn) {
                        PresetActionChip(label = "还原默认", highlighted = true, onClick = onResetBuiltIn)
                    } else {
                        PresetActionChip(label = "覆盖保存", highlighted = true, onClick = onSaveOverwrite)
                    }
                }
                PresetActionChip(label = "复制", onClick = onDuplicate)
                if (!preset.isBuiltIn) {
                    PresetActionChip(label = "重命名", onClick = onRename)
                    PresetActionChip(
                        label = "删除",
                        contentColor = ObsidianColors.Error,
                        onClick = onDelete
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetBadge(
    text: String,
    color: Color
) {
    Surface(
        color = color.copy(alpha = 0.16f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun PresetActionChip(
    label: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
    contentColor: Color = ObsidianColors.TextPrimary
) {
    val interactionSource = remember { MutableInteractionSource() }
    val resolvedColor = if (highlighted) ObsidianColors.FocusRing else contentColor
    Surface(
        color = if (highlighted) ObsidianColors.Primary.copy(alpha = 0.22f) else ObsidianColors.Surface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (highlighted) ObsidianColors.FocusRing else ObsidianColors.Outline),
        modifier = Modifier
            .defaultMinSize(minHeight = 34.dp)
            .psFocusRing(RoundedCornerShape(8.dp), interactionSource)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = resolvedColor
            )
        }
    }
}

@Composable
private fun VideoPresetSaveAsDialog(
    title: String,
    initialName: String,
    initialSubtitle: String,
    showExtendedFields: Boolean,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, subtitle: String, includeStreamParams: Boolean) -> Unit,
    showStreamParamsOption: Boolean = showExtendedFields
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var subtitle by remember(initialSubtitle) { mutableStateOf(initialSubtitle) }
    var includeStreamParams by remember { mutableStateOf(false) }

    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = ObsidianColors.TextPrimary,
        unfocusedTextColor = ObsidianColors.TextPrimary,
        focusedBorderColor = ObsidianColors.FocusRing,
        unfocusedBorderColor = ObsidianColors.Outline,
        cursorColor = ObsidianColors.FocusRing
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.Surface,
        title = {
            Text(text = title, color = ObsidianColors.TextPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("预设名称", color = ObsidianColors.TextSecondary) },
                    placeholder = { Text("例如：我的高对比锐化", color = ObsidianColors.TextSecondary) },
                    colors = textFieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                if (showExtendedFields) {
                    OutlinedTextField(
                        value = subtitle,
                        onValueChange = { subtitle = it },
                        singleLine = true,
                        label = { Text("备注说明（可选）", color = ObsidianColors.TextSecondary) },
                        placeholder = { Text("适用场景或参数备注", color = ObsidianColors.TextSecondary) },
                        colors = textFieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (showStreamParamsOption) {
                    val rowInteraction = remember { MutableInteractionSource() }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .psFocusRing(RoundedCornerShape(8.dp), rowInteraction)
                            .clickable(interactionSource = rowInteraction, indication = null) {
                                includeStreamParams = !includeStreamParams
                            }
                            .padding(vertical = 4.dp)
                    ) {
                        Checkbox(
                            checked = includeStreamParams,
                            onCheckedChange = { includeStreamParams = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = ObsidianColors.Primary,
                                uncheckedColor = ObsidianColors.TextSecondary,
                                checkmarkColor = Color.White
                            )
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "同时保存当前串流画质与刷新率策略",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ObsidianColors.TextPrimary
                        )
                    }
                }
            }
        },
        confirmButton = {
            PsPrimaryButton(
                text = confirmLabel,
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name.trim(), subtitle.trim(), includeStreamParams) }
            )
        },
        dismissButton = {
            PsSecondaryButton(
                text = "取消",
                onClick = onDismiss
            )
        }
    )
}

@Composable
private fun VideoPresetDeleteConfirmDialog(
    presetName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.Surface,
        title = {
            Text(text = "删除画质预设", color = ObsidianColors.TextPrimary)
        },
        text = {
            Text(
                text = "确定删除自定义预设「$presetName」吗？此操作无法撤销。",
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianColors.TextSecondary
            )
        },
        confirmButton = {
            PsPrimaryButton(
                text = "确认删除",
                onClick = onConfirm
            )
        },
        dismissButton = {
            PsSecondaryButton(
                text = "取消",
                onClick = onDismiss
            )
        }
    )
}
