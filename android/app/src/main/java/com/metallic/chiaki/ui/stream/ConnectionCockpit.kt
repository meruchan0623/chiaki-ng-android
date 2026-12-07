// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.stream

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metallic.chiaki.ui.components.PsPrimaryButton
import com.metallic.chiaki.ui.components.PsSecondaryButton
import com.metallic.chiaki.ui.icons.PsIcons
import com.metallic.chiaki.ui.theme.ObsidianColors

enum class ConnectionPhase(val stepIndex: Int, val label: String) {
    WAKING_CONSOLE(0, "正在唤醒待机主机"),
    CONNECTING_SESSION(1, "建立会话连接"),
    NEGOTIATING_CRYPTO(1, "协商加密通道"),
    WAITING_FIRST_FRAME(2, "首帧画面就绪中"),
    STREAMING(3, "串流已就绪"),
    RETRYING(1, "网络瞬断重连中"),
    DIAGNOSTIC_ERROR(0, "连接受阻")
}

data class ConsoleErrorDiagnosis(
    val title: String,
    val summary: String,
    val suggestion: String,
    val canWakeAndRetry: Boolean
)

object ConnectionErrorClassifier {
    fun classify(reasonString: String?, rawError: String? = null): ConsoleErrorDiagnosis {
        val text = "${reasonString.orEmpty()} ${rawError.orEmpty()}".lowercase()
        return when {
            "standby" in text || "sleep" in text -> ConsoleErrorDiagnosis(
                title = "主机处于待机模式",
                summary = "目标 PlayStation 仍在休眠中，尚未响应远程游玩端口。",
                suggestion = "点击「一键唤醒重连」持续发送局域网/云端唤醒包，等待约 8~15 秒主机启动。",
                canWakeAndRetry = true
            )
            "in use" in text || "busy" in text || "already" in text || "rp_in_use" in text -> ConsoleErrorDiagnosis(
                title = "主机正被其他设备占用",
                summary = "主机当前已有另一台远程游玩客户端连接，或本地正在提示会话冲突。",
                suggestion = "请先在主机或其他设备上断开当前远程游玩会话后重试。",
                canWakeAndRetry = false
            )
            "pin" in text -> ConsoleErrorDiagnosis(
                title = "登录 PIN 码错误",
                summary = "输入的 4 位主机用户解锁 PIN 未通过验证。",
                suggestion = "请确认主机锁屏 PIN 后重新连接并输入正确数字。",
                canWakeAndRetry = false
            )
            "regist" in text || "auth" in text || "credential" in text || "403" in text -> ConsoleErrorDiagnosis(
                title = "配对凭证失效或未授权",
                summary = "主机可能已重置远程游玩设备列表或当前密钥不匹配。",
                suggestion = "请返回大厅删除旧记录，并重新使用三步配对向导绑定主机。",
                canWakeAndRetry = false
            )
            "timeout" in text || "unreachable" in text || "network" in text || "refused" in text || "ctrl" in text -> ConsoleErrorDiagnosis(
                title = "局域网不可达或主机未唤醒",
                summary = "无法连接到主机控制端口（9295/9297），可能是主机仍在待机、更换了 IP 或存在 VPN 拦截。",
                suggestion = "建议关闭手机 VPN/代理后尝试「一键唤醒重连」，若仍超时请确认主机已开启「通过网络唤醒」。",
                canWakeAndRetry = true
            )
            else -> ConsoleErrorDiagnosis(
                title = "串流连接中断",
                summary = reasonString?.takeIf { it.isNotBlank() } ?: rawError?.takeIf { it.isNotBlank() } ?: "与主机通信意外终止。",
                suggestion = "可尝试唤醒重连或导出日志以便进一步排查。",
                canWakeAndRetry = true
            )
        }
    }
}

@Composable
fun NebulaConnectionCockpit(
    consoleName: String,
    hostAddress: String,
    phase: ConnectionPhase,
    elapsedSeconds: Int,
    wakeupPacketsSent: Int,
    retryAttempt: Int,
    maxRetries: Int,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "nebulaPulse")
    val pulse by infinite.animateFloat(
        initialValue = 0.72f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF0E2448).copy(alpha = 0.96f),
                        ObsidianColors.Background.copy(alpha = 0.94f)
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = ObsidianColors.Surface.copy(alpha = 0.88f),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, ObsidianColors.FocusRing.copy(alpha = 0.35f)),
            modifier = Modifier
                .padding(24.dp)
                .widthIn(min = 320.dp, max = 460.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(modifier = Modifier.size(88.dp), contentAlignment = Alignment.Center) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            color = ObsidianColors.Primary.copy(alpha = 0.25f),
                            radius = (size.minDimension / 2f) * pulse
                        )
                        drawCircle(
                            color = ObsidianColors.FocusRing.copy(alpha = 0.75f),
                            radius = (size.minDimension / 2.6f) * pulse,
                            style = Stroke(width = 3f)
                        )
                    }
                    Surface(
                        color = ObsidianColors.Primary.copy(alpha = 0.3f),
                        shape = CircleShape,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (phase == ConnectionPhase.WAKING_CONSOLE) PsIcons.Power else PsIcons.Console,
                                contentDescription = null,
                                tint = ObsidianColors.FocusRing,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                Text(
                    text = consoleName.ifBlank { hostAddress.ifBlank { "PlayStation" } },
                    style = MaterialTheme.typography.titleLarge,
                    color = ObsidianColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when (phase) {
                        ConnectionPhase.WAKING_CONSOLE ->
                            "正在唤醒主机并检测就绪状态 · 已用时 ${elapsedSeconds}s · 已发唤醒包 ${wakeupPacketsSent} 次"
                        ConnectionPhase.RETRYING ->
                            "网络瞬断，正在自动重连（第 $retryAttempt/$maxRetries 次）…"
                        else ->
                            "${phase.label} · ${elapsedSeconds}s"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianColors.FocusRing
                )

                // 3-step indicator
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CockpitStepChip("1. 唤醒主机", active = phase.stepIndex >= 0, done = phase.stepIndex > 0, modifier = Modifier.weight(1f))
                    CockpitStepChip("2. 加密握手", active = phase.stepIndex >= 1, done = phase.stepIndex > 1, modifier = Modifier.weight(1f))
                    CockpitStepChip("3. 首帧出图", active = phase.stepIndex >= 2, done = phase.stepIndex > 2, modifier = Modifier.weight(1f))
                }

                PsSecondaryButton(
                    text = "取消连接",
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun CockpitStepChip(
    label: String,
    active: Boolean,
    done: Boolean,
    modifier: Modifier = Modifier
) {
    val bg = when {
        done -> ObsidianColors.Success.copy(alpha = 0.2f)
        active -> ObsidianColors.Primary.copy(alpha = 0.25f)
        else -> ObsidianColors.SurfaceVariant
    }
    val fg = when {
        done -> ObsidianColors.Success
        active -> ObsidianColors.FocusRing
        else -> ObsidianColors.TextSecondary
    }
    Surface(color = bg, shape = RoundedCornerShape(10.dp), modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
        )
    }
}

@Composable
fun StreamDiagnosticCard(
    diagnosis: ConsoleErrorDiagnosis,
    onWakeAndReconnect: () -> Unit,
    onRetry: () -> Unit,
    onExportLog: () -> Unit,
    onBackToLobby: () -> Unit,
    modifier: Modifier = Modifier,
    telemetry: StreamTelemetryStats? = null
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = ObsidianColors.Surface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, ObsidianColors.Error.copy(alpha = 0.55f)),
            modifier = Modifier
                .padding(24.dp)
                .widthIn(min = 320.dp, max = 480.dp)
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = diagnosis.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = ObsidianColors.Error,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = diagnosis.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ObsidianColors.TextPrimary
                )
                Surface(
                    color = ObsidianColors.SurfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = diagnosis.suggestion,
                        style = MaterialTheme.typography.bodySmall,
                        color = ObsidianColors.TextSecondary,
                        modifier = Modifier.padding(12.dp)
                    )
                }

                if (telemetry != null) {
                    Text(
                        text = "有效帧率 ${String.format("%.1f", telemetry.effectiveContentFps)} fps · 目标 ${telemetry.targetRefreshHz.toInt()} Hz · 显示 ${telemetry.displayRefreshHz.toInt()} Hz · 策略 ${telemetry.refreshRatePolicy} · 切频 ${telemetry.refreshSwitchCount} 次",
                        style = MaterialTheme.typography.labelMedium,
                        color = ObsidianColors.TextSecondary
                    )
                }

                if (diagnosis.canWakeAndRetry) {
                    PsPrimaryButton(
                        text = "一键唤醒重连",
                        icon = PsIcons.Power,
                        onClick = onWakeAndReconnect,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PsSecondaryButton(
                        text = "立即重试",
                        onClick = onRetry,
                        modifier = Modifier.weight(1f)
                    )
                    PsSecondaryButton(
                        text = "导出日志",
                        onClick = onExportLog,
                        modifier = Modifier.weight(1f)
                    )
                }
                PsSecondaryButton(
                    text = "返回主机大厅",
                    onClick = onBackToLobby,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
