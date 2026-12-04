// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.ui.stream

import android.graphics.Paint
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metallic.chiaki.R
import com.metallic.chiaki.controller.ErgonomicTouchGeometry
import com.metallic.chiaki.lib.ControllerState
import com.metallic.chiaki.lib.ControllerTouch
import com.metallic.chiaki.ui.theme.ObsidianColors
import kotlinx.coroutines.delay
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private enum class TouchZoneKind {
    L2, L1, R1, R2,
    DPAD, FACE,
    LEFT_STICK, RIGHT_STICK,
    L3, R3,
    SHARE, PS, MENU, OPTIONS, TP_CLICK,
    TOUCHPAD
}

private fun TouchZoneKind.toControlId(): ControlId? = when (this) {
    TouchZoneKind.L2 -> ControlId.L2
    TouchZoneKind.L1 -> ControlId.L1
    TouchZoneKind.R1 -> ControlId.R1
    TouchZoneKind.R2 -> ControlId.R2
    TouchZoneKind.DPAD -> ControlId.DPAD
    TouchZoneKind.FACE -> ControlId.FACE
    TouchZoneKind.LEFT_STICK -> ControlId.LS
    TouchZoneKind.RIGHT_STICK -> ControlId.RS
    TouchZoneKind.L3 -> ControlId.L3
    TouchZoneKind.R3 -> ControlId.R3
    else -> null
}

private data class ActivePointer(
    val zone: TouchZoneKind,
    val origin: Offset,
    val current: Offset,
    val touchSlotId: UByte = 0u
)

private data class PadLayout(
    val width: Float,
    val height: Float,
    val l2Rect: Rect,
    val l1Rect: Rect,
    val r1Rect: Rect,
    val r2Rect: Rect,
    val dpadCenter: Offset,
    val dpadRadius: Float,
    val faceCenter: Offset,
    val faceRadius: Float,
    val leftStickCenter: Offset,
    val leftStickRadius: Float,
    val rightStickCenter: Offset,
    val rightStickRadius: Float,
    val l3Rect: Rect,
    val r3Rect: Rect,
    val shareRect: Rect,
    val psRect: Rect,
    val menuRect: Rect,
    val optionsRect: Rect,
    val tpClickRect: Rect,
    val touchpadRect: Rect
)

private fun centeredRect(cx: Float, cy: Float, w: Float, h: Float, maxW: Float, maxH: Float): Rect {
    val halfW = w / 2f
    val halfH = h / 2f
    val clampedX = cx.coerceIn(halfW + 4f, (maxW - halfW - 4f).coerceAtLeast(halfW + 4f))
    val clampedY = cy.coerceIn(halfH + 4f, (maxH - halfH - 4f).coerceAtLeast(halfH + 4f))
    return Rect(clampedX - halfW, clampedY - halfH, clampedX + halfW, clampedY + halfH)
}

private fun clampedCenter(cx: Float, cy: Float, radius: Float, maxW: Float, maxH: Float): Offset =
    Offset(
        x = cx.coerceIn(radius + 4f, (maxW - radius - 4f).coerceAtLeast(radius + 4f)),
        y = cy.coerceIn(radius + 4f, (maxH - radius - 4f).coerceAtLeast(radius + 4f))
    )

private fun computePadLayout(w: Float, h: Float, density: Float, config: TouchLayoutConfig): PadLayout {
    fun rectFor(id: ControlId, baseW: Float, baseH: Float): Rect {
        val p = config.placement(id)
        return centeredRect(p.xPct * w, p.yPct * h, baseW * p.scale, baseH * p.scale, w, h)
    }

    val l2Rect = rectFor(ControlId.L2, 74f * density, 38f * density)
    val l1Rect = rectFor(ControlId.L1, 60f * density, 34f * density)
    val r1Rect = rectFor(ControlId.R1, 60f * density, 34f * density)
    val r2Rect = rectFor(ControlId.R2, 74f * density, 38f * density)

    val l3Rect = rectFor(ControlId.L3, 46f * density, 26f * density)
    val r3Rect = rectFor(ControlId.R3, 46f * density, 26f * density)

    val lsP = config.placement(ControlId.LS)
    val lsRadius = min(h * 0.175f, 84f * density) * lsP.scale
    val leftStickCenter = clampedCenter(lsP.xPct * w, lsP.yPct * h, lsRadius, w, h)

    val rsP = config.placement(ControlId.RS)
    val rsRadius = min(h * 0.175f, 84f * density) * rsP.scale
    val rightStickCenter = clampedCenter(rsP.xPct * w, rsP.yPct * h, rsRadius, w, h)

    val dpadP = config.placement(ControlId.DPAD)
    val dpadRadius = min(h * 0.12f, 58f * density) * dpadP.scale
    val dpadCenter = clampedCenter(dpadP.xPct * w, dpadP.yPct * h, dpadRadius, w, h)

    val faceP = config.placement(ControlId.FACE)
    val faceRadius = min(h * 0.215f, 96f * density) * faceP.scale
    val faceCenter = clampedCenter(faceP.xPct * w, faceP.yPct * h, faceRadius, w, h)

    // Top-center micro-pill bar: SHARE · PS · ⋯ · OPT · TP
    val pillW = 46f * density
    val pillH = 26f * density
    val pillGap = 8f * density
    val totalBarW = pillW * 5f + pillGap * 4f
    val barStartX = (w - totalBarW) / 2f
    val barY = 12f * density

    val shareRect = Rect(barStartX, barY, barStartX + pillW, barY + pillH)
    val psRect = Rect(shareRect.right + pillGap, barY, shareRect.right + pillGap + pillW, barY + pillH)
    val menuRect = Rect(psRect.right + pillGap, barY, psRect.right + pillGap + pillW, barY + pillH)
    val optionsRect = Rect(menuRect.right + pillGap, barY, menuRect.right + pillGap + pillW, barY + pillH)
    val tpClickRect = Rect(optionsRect.right + pillGap, barY, optionsRect.right + pillGap + pillW, barY + pillH)

    val touchpadRect = Rect(
        left = w * 0.28f,
        top = barY + pillH + 10f * density,
        right = w * 0.72f,
        bottom = h * 0.78f
    )

    return PadLayout(
        width = w,
        height = h,
        l2Rect = l2Rect,
        l1Rect = l1Rect,
        r1Rect = r1Rect,
        r2Rect = r2Rect,
        dpadCenter = dpadCenter,
        dpadRadius = dpadRadius,
        faceCenter = faceCenter,
        faceRadius = faceRadius,
        leftStickCenter = leftStickCenter,
        leftStickRadius = lsRadius,
        rightStickCenter = rightStickCenter,
        rightStickRadius = rsRadius,
        l3Rect = l3Rect,
        r3Rect = r3Rect,
        shareRect = shareRect,
        psRect = psRect,
        menuRect = menuRect,
        optionsRect = optionsRect,
        tpClickRect = tpClickRect,
        touchpadRect = touchpadRect
    )
}

private fun hitTestZone(pos: Offset, layout: PadLayout, touchpadOnly: Boolean, editMode: Boolean): TouchZoneKind? {
    if (!editMode) {
        if (layout.menuRect.contains(pos)) return TouchZoneKind.MENU
        if (layout.shareRect.contains(pos)) return TouchZoneKind.SHARE
        if (layout.psRect.contains(pos)) return TouchZoneKind.PS
        if (layout.optionsRect.contains(pos)) return TouchZoneKind.OPTIONS
        if (layout.tpClickRect.contains(pos)) return TouchZoneKind.TP_CLICK
    }

    if (!touchpadOnly || editMode) {
        if (layout.l2Rect.contains(pos)) return TouchZoneKind.L2
        if (layout.l1Rect.contains(pos)) return TouchZoneKind.L1
        if (layout.r2Rect.contains(pos)) return TouchZoneKind.R2
        if (layout.r1Rect.contains(pos)) return TouchZoneKind.R1
        if (layout.l3Rect.contains(pos)) return TouchZoneKind.L3
        if (layout.r3Rect.contains(pos)) return TouchZoneKind.R3

        if (hypot(pos.x - layout.dpadCenter.x, pos.y - layout.dpadCenter.y) <= layout.dpadRadius * 1.15f) {
            return TouchZoneKind.DPAD
        }
        if (hypot(pos.x - layout.faceCenter.x, pos.y - layout.faceCenter.y) <= layout.faceRadius * 1.15f) {
            return TouchZoneKind.FACE
        }
        if (hypot(pos.x - layout.leftStickCenter.x, pos.y - layout.leftStickCenter.y) <= layout.leftStickRadius * 1.2f) {
            return TouchZoneKind.LEFT_STICK
        }
        if (hypot(pos.x - layout.rightStickCenter.x, pos.y - layout.rightStickCenter.y) <= layout.rightStickRadius * 1.2f) {
            return TouchZoneKind.RIGHT_STICK
        }
    }

    if (!editMode && layout.touchpadRect.contains(pos)) return TouchZoneKind.TOUCHPAD
    return null
}

@Composable
fun ErgonomicTouchGamepad(
    layoutConfig: TouchLayoutConfig,
    isEditMode: Boolean,
    touchpadOnly: Boolean,
    swapCrossMoon: Boolean,
    buttonHapticEnabled: Boolean,
    onControllerStateChange: (ControllerState) -> Unit,
    onToggleMenu: () -> Unit,
    onUpdateLayout: (TouchLayoutConfig) -> Unit,
    onResetLayout: () -> Unit,
    onFinishEdit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val density = LocalDensity.current.density

    var activePointers by remember { mutableStateOf<Map<PointerId, ActivePointer>>(emptyMap()) }
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isIdle by remember { mutableStateOf(false) }
    var selectedControlId by remember { mutableStateOf(ControlId.LS) }

    LaunchedEffect(lastInteractionMs, activePointers.isEmpty(), isEditMode) {
        if (isEditMode || activePointers.isNotEmpty()) {
            isIdle = false
        } else {
            delay(3000L)
            isIdle = true
        }
    }

    val baseOpacity = layoutConfig.opacity.coerceIn(0.25f, 1.0f)
    val targetAlpha by animateFloatAsState(
        targetValue = when {
            isEditMode -> 0.92f
            isIdle && activePointers.isEmpty() -> (baseOpacity * 0.54f).coerceIn(0.22f, 0.55f)
            else -> baseOpacity
        },
        animationSpec = tween(durationMillis = 220),
        label = "gamepadAlpha"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .displayCutoutPadding()
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val layout = remember(widthPx, heightPx, density, layoutConfig) {
            computePadLayout(widthPx, heightPx, density, layoutConfig)
        }

        fun synthesizeAndEmit(pointers: Map<PointerId, ActivePointer>) {
            var buttons = 0u
            var l2: UByte = 0u
            var r2: UByte = 0u
            var leftX: Short = 0
            var leftY: Short = 0
            var rightX: Short = 0
            var rightY: Short = 0
            val touches = mutableListOf<ControllerTouch>()

            pointers.values.forEach { ptr ->
                when (ptr.zone) {
                    TouchZoneKind.L2 -> l2 = 255u
                    TouchZoneKind.L1 -> buttons = buttons or ControllerState.BUTTON_L1
                    TouchZoneKind.R1 -> buttons = buttons or ControllerState.BUTTON_R1
                    TouchZoneKind.R2 -> r2 = 255u
                    TouchZoneKind.L3 -> buttons = buttons or ControllerState.BUTTON_L3
                    TouchZoneKind.R3 -> buttons = buttons or ControllerState.BUTTON_R3
                    TouchZoneKind.SHARE -> buttons = buttons or ControllerState.BUTTON_SHARE
                    TouchZoneKind.PS -> buttons = buttons or ControllerState.BUTTON_PS
                    TouchZoneKind.OPTIONS -> buttons = buttons or ControllerState.BUTTON_OPTIONS
                    TouchZoneKind.TP_CLICK -> buttons = buttons or ControllerState.BUTTON_TOUCHPAD
                    TouchZoneKind.DPAD -> {
                        val dx = (ptr.current.x - layout.dpadCenter.x) / layout.dpadRadius
                        val dy = (ptr.current.y - layout.dpadCenter.y) / layout.dpadRadius
                        buttons = buttons or ErgonomicTouchGeometry.computeDpadMask(dx, dy)
                    }
                    TouchZoneKind.FACE -> {
                        val dx = (ptr.current.x - layout.faceCenter.x) / layout.faceRadius
                        val dy = (ptr.current.y - layout.faceCenter.y) / layout.faceRadius
                        buttons = buttons or ErgonomicTouchGeometry.computeFaceButtonsMask(
                            dx = dx,
                            dy = dy,
                            swapCrossMoon = swapCrossMoon
                        )
                    }
                    TouchZoneKind.LEFT_STICK -> {
                        val dynamicCenter = Offset(
                            layout.leftStickCenter.x * 0.6f + ptr.origin.x * 0.4f,
                            layout.leftStickCenter.y * 0.6f + ptr.origin.y * 0.4f
                        )
                        val dxPx = ptr.current.x - dynamicCenter.x
                        val dyPx = ptr.current.y - dynamicCenter.y
                        val (ax, ay) = ErgonomicTouchGeometry.computeStickAxes(
                            dxPx = dxPx,
                            dyPx = dyPx,
                            maxRadiusPx = layout.leftStickRadius
                        )
                        leftX = ax
                        leftY = ay
                        if (ErgonomicTouchGeometry.isLeftStickSprintLocked(dxPx, dyPx, layout.leftStickRadius)) {
                            buttons = buttons or ControllerState.BUTTON_L3
                        }
                    }
                    TouchZoneKind.RIGHT_STICK -> {
                        val dynamicCenter = Offset(
                            layout.rightStickCenter.x * 0.6f + ptr.origin.x * 0.4f,
                            layout.rightStickCenter.y * 0.6f + ptr.origin.y * 0.4f
                        )
                        val (ax, ay) = ErgonomicTouchGeometry.computeStickAxes(
                            dxPx = ptr.current.x - dynamicCenter.x,
                            dyPx = ptr.current.y - dynamicCenter.y,
                            maxRadiusPx = layout.rightStickRadius
                        )
                        rightX = ax
                        rightY = ay
                    }
                    TouchZoneKind.TOUCHPAD -> {
                        val nx = (ptr.current.x - layout.touchpadRect.left) / layout.touchpadRect.width.coerceAtLeast(1f)
                        val ny = (ptr.current.y - layout.touchpadRect.top) / layout.touchpadRect.height.coerceAtLeast(1f)
                        val (tx, ty) = ErgonomicTouchGeometry.mapTouchpadPoint(nx, ny)
                        touches.add(ControllerTouch(tx, ty, ptr.touchSlotId.toByte()))
                    }
                    TouchZoneKind.MENU -> Unit
                }
            }

            val state = ControllerState(
                buttons = buttons,
                l2State = l2,
                r2State = r2,
                leftX = leftX,
                leftY = leftY,
                rightX = rightX,
                rightY = rightY
            )
            touches.take(2).forEachIndexed { idx, t ->
                state.touches[idx] = t
            }
            onControllerStateChange(state)
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(layout, isEditMode, touchpadOnly, swapCrossMoon, buttonHapticEnabled, layoutConfig) {
                    var nextTouchSlot = 0
                    var draggingControl: ControlId? = null
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (isEditMode) {
                                val change = event.changes.firstOrNull() ?: continue
                                if (change.pressed) {
                                    if (draggingControl == null) {
                                        val hit = hitTestZone(change.position, layout, touchpadOnly = false, editMode = true)
                                            ?.toControlId()
                                        if (hit != null) {
                                            draggingControl = hit
                                            selectedControlId = hit
                                            change.consume()
                                        }
                                    } else {
                                        val id = draggingControl!!
                                        val cur = layoutConfig.placement(id)
                                        val nx = (change.position.x / widthPx).coerceIn(0.04f, 0.96f)
                                        val ny = (change.position.y / heightPx).coerceIn(0.06f, 0.92f)
                                        onUpdateLayout(layoutConfig.withPlacement(id, cur.copy(xPct = nx, yPct = ny)))
                                        change.consume()
                                    }
                                } else {
                                    draggingControl = null
                                }
                                continue
                            }

                            val updated = activePointers.toMutableMap()
                            var changed = false

                            event.changes.forEach { change ->
                                val id = change.id
                                if (change.pressed) {
                                    val existing = updated[id]
                                    if (existing == null) {
                                        val zone = hitTestZone(change.position, layout, touchpadOnly, editMode = false)
                                        if (zone != null) {
                                            change.consume()
                                            changed = true
                                            lastInteractionMs = System.currentTimeMillis()
                                            if (buttonHapticEnabled) {
                                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                            }
                                            if (zone == TouchZoneKind.MENU) {
                                                onToggleMenu()
                                            } else {
                                                val slot = if (zone == TouchZoneKind.TOUCHPAD) {
                                                    (nextTouchSlot++ and 0x7F).toUByte()
                                                } else 0u
                                                updated[id] = ActivePointer(zone, change.position, change.position, slot)
                                            }
                                        }
                                    } else {
                                        change.consume()
                                        updated[id] = existing.copy(current = change.position)
                                        changed = true
                                    }
                                } else if (updated.containsKey(id)) {
                                    change.consume()
                                    updated.remove(id)
                                    changed = true
                                }
                            }

                            if (changed) {
                                activePointers = updated
                                synthesizeAndEmit(updated)
                            }
                        }
                    }
                }
        ) {
            val activeZones = activePointers.values.map { it.zone }.toSet()
            val strokeColor = ObsidianColors.TextPrimary.copy(alpha = targetAlpha * 0.72f)
            val accentColor = ObsidianColors.FocusRing.copy(alpha = targetAlpha)
            val fillIdle = ObsidianColors.Surface.copy(alpha = targetAlpha * 0.44f)
            val fillActive = ObsidianColors.Primary.copy(alpha = targetAlpha * 0.58f)

            fun isHighlighted(id: ControlId, zone: TouchZoneKind): Boolean =
                (isEditMode && selectedControlId == id) || (zone in activeZones)

            // Top-center micro-pills: SHARE · PS · ⋯ · OPT · TP
            if (!isEditMode) {
                drawPillZone(layout.shareRect, "SHARE", TouchZoneKind.SHARE in activeZones, fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 9.5f)
                drawPillZone(layout.psRect, "PS", TouchZoneKind.PS in activeZones, fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 10.5f)
                drawPillZone(layout.menuRect, "", TouchZoneKind.MENU in activeZones, fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 10f)
                drawPillZone(layout.optionsRect, "OPT", TouchZoneKind.OPTIONS in activeZones, fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 10f)
                drawPillZone(layout.tpClickRect, "TP", TouchZoneKind.TP_CLICK in activeZones, fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 10f)

                val menuY = layout.menuRect.center.y
                val menuX = layout.menuRect.center.x
                for (dx in listOf(-7f, 0f, 7f)) {
                    drawCircle(color = strokeColor, radius = 2f * density, center = Offset(menuX + dx * density, menuY))
                }
            }

            if (!touchpadOnly || isEditMode) {
                // Top staggered shoulder triggers L2/L1 & R1/R2
                drawPillZone(layout.l2Rect, "L2", isHighlighted(ControlId.L2, TouchZoneKind.L2), fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 11.5f)
                drawPillZone(layout.l1Rect, "L1", isHighlighted(ControlId.L1, TouchZoneKind.L1), fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 11f)
                drawPillZone(layout.r1Rect, "R1", isHighlighted(ControlId.R1, TouchZoneKind.R1), fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 11f)
                drawPillZone(layout.r2Rect, "R2", isHighlighted(ControlId.R2, TouchZoneKind.R2), fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 11.5f)

                // L3 / R3 micro pills
                drawPillZone(layout.l3Rect, "L3", isHighlighted(ControlId.L3, TouchZoneKind.L3), fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 10f)
                drawPillZone(layout.r3Rect, "R3", isHighlighted(ControlId.R3, TouchZoneKind.R3), fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density, 10f)

                // Compact 8-way D-Pad with 4 crisp directional arrows
                val dpadActive = isHighlighted(ControlId.DPAD, TouchZoneKind.DPAD)
                drawCircle(color = if (dpadActive) fillActive else fillIdle, radius = layout.dpadRadius, center = layout.dpadCenter)
                drawCircle(
                    color = if (dpadActive) accentColor else strokeColor,
                    radius = layout.dpadRadius,
                    center = layout.dpadCenter,
                    style = Stroke(width = (if (dpadActive) 2.2f else 1.5f) * density)
                )
                drawDpadArrows(layout.dpadCenter, layout.dpadRadius, strokeColor, density)

                // Larger PS Classic Diamond Face Buttons (△ ○ × □ pure vector geometry)
                val faceActive = isHighlighted(ControlId.FACE, TouchZoneKind.FACE)
                drawCircle(color = if (faceActive) fillActive else fillIdle, radius = layout.faceRadius, center = layout.faceCenter)
                drawCircle(
                    color = if (faceActive) accentColor else strokeColor,
                    radius = layout.faceRadius,
                    center = layout.faceCenter,
                    style = Stroke(width = (if (faceActive) 2.2f else 1.5f) * density)
                )
                val btnOffset = layout.faceRadius * 0.56f
                val symSize = layout.faceRadius * 0.24f
                drawTriangleSymbol(Offset(layout.faceCenter.x, layout.faceCenter.y - btnOffset), symSize, Color(0xFF4ADE80).copy(alpha = targetAlpha), density)
                drawCircle(color = Color(0xFFF87171).copy(alpha = targetAlpha), radius = symSize * 0.68f, center = Offset(layout.faceCenter.x + btnOffset, layout.faceCenter.y), style = Stroke(width = 2.0f * density))
                drawCrossSymbol(Offset(layout.faceCenter.x, layout.faceCenter.y + btnOffset), symSize * 0.62f, Color(0xFF60A5FA).copy(alpha = targetAlpha), density)
                drawSquareSymbol(Offset(layout.faceCenter.x - btnOffset, layout.faceCenter.y), symSize * 0.62f, Color(0xFFF472B6).copy(alpha = targetAlpha), density)

                // Larger Left & Right Analog Sticks with subtle L / R labels + L3 Sprint Lock indicator
                val lsPtr = activePointers.values.firstOrNull { it.zone == TouchZoneKind.LEFT_STICK }
                drawAnalogStick(layout.leftStickCenter, layout.leftStickRadius, "L", lsPtr, isEditMode && selectedControlId == ControlId.LS, fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density)
                if (lsPtr != null) {
                    val dynCenter = Offset(
                        layout.leftStickCenter.x * 0.6f + lsPtr.origin.x * 0.4f,
                        layout.leftStickCenter.y * 0.6f + lsPtr.origin.y * 0.4f
                    )
                    val sprintLocked = ErgonomicTouchGeometry.isLeftStickSprintLocked(
                        lsPtr.current.x - dynCenter.x,
                        lsPtr.current.y - dynCenter.y,
                        layout.leftStickRadius
                    )
                    val lockCenter = Offset(layout.leftStickCenter.x, layout.leftStickCenter.y - layout.leftStickRadius * 1.28f)
                    val lockRadius = 14f * density
                    drawCircle(
                        color = if (sprintLocked) ObsidianColors.Primary.copy(alpha = 0.75f) else ObsidianColors.Surface.copy(alpha = 0.42f),
                        radius = lockRadius,
                        center = lockCenter
                    )
                    drawCircle(
                        color = if (sprintLocked) ObsidianColors.FocusRing else strokeColor,
                        radius = lockRadius,
                        center = lockCenter,
                        style = Stroke(width = (if (sprintLocked) 2.0f else 1.2f) * density)
                    )
                    val lockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textAlign = Paint.Align.CENTER
                        textSize = 9.5f * density
                        typeface = Typeface.DEFAULT_BOLD
                        color = if (sprintLocked) android.graphics.Color.WHITE else android.graphics.Color.argb(190, 238, 244, 252)
                    }
                    val lockBaseline = lockCenter.y - (lockPaint.descent() + lockPaint.ascent()) / 2f
                    drawContext.canvas.nativeCanvas.drawText("L3", lockCenter.x, lockBaseline, lockPaint)
                }

                val rsPtr = activePointers.values.firstOrNull { it.zone == TouchZoneKind.RIGHT_STICK }
                drawAnalogStick(layout.rightStickCenter, layout.rightStickRadius, "R", rsPtr, isEditMode && selectedControlId == ControlId.RS, fillIdle, fillActive, strokeColor, accentColor, targetAlpha, density)
            }
        }

        // Compact Top-Center Layout Editor Floating Bar
        if (isEditMode) {
            val selectedPlacement = layoutConfig.placement(selectedControlId)
            Surface(
                color = ObsidianColors.Surface.copy(alpha = 0.94f),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, ObsidianColors.FocusRing.copy(alpha = 0.7f)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp, start = 16.dp, end = 16.dp)
                    .widthIn(min = 320.dp, max = 460.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${stringResource(R.string.stream_action_edit_layout)}: ${selectedControlId.label}",
                            style = MaterialTheme.typography.labelLarge,
                            color = ObsidianColors.FocusRing
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EditorActionChip(
                                label = stringResource(R.string.stream_edit_reset),
                                primary = false,
                                onClick = onResetLayout
                            )
                            EditorActionChip(
                                label = stringResource(R.string.stream_edit_done),
                                primary = true,
                                onClick = onFinishEdit
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "${stringResource(R.string.stream_edit_scale)} ${String.format("%.1fx", selectedPlacement.scale)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = ObsidianColors.TextPrimary,
                            modifier = Modifier.widthIn(min = 76.dp)
                        )
                        Slider(
                            value = selectedPlacement.scale,
                            onValueChange = { s ->
                                onUpdateLayout(layoutConfig.withPlacement(selectedControlId, selectedPlacement.copy(scale = s)))
                            },
                            valueRange = 0.6f..1.6f,
                            colors = SliderDefaults.colors(
                                thumbColor = ObsidianColors.FocusRing,
                                activeTrackColor = ObsidianColors.Primary
                            ),
                            modifier = Modifier.weight(1f).height(28.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "${stringResource(R.string.stream_edit_opacity)} ${(layoutConfig.opacity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = ObsidianColors.TextPrimary,
                            modifier = Modifier.widthIn(min = 76.dp)
                        )
                        Slider(
                            value = layoutConfig.opacity,
                            onValueChange = { op ->
                                onUpdateLayout(layoutConfig.copy(opacity = op.coerceIn(0.25f, 1.0f)))
                            },
                            valueRange = 0.25f..1.0f,
                            colors = SliderDefaults.colors(
                                thumbColor = ObsidianColors.FocusRing,
                                activeTrackColor = ObsidianColors.Primary
                            ),
                            modifier = Modifier.weight(1f).height(28.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorActionChip(
    label: String,
    primary: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = if (primary) ObsidianColors.Primary else ObsidianColors.SurfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .height(30.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                color = Color.White
            )
        }
    }
}

private fun DrawScope.drawPillZone(
    rect: Rect,
    label: String,
    active: Boolean,
    fillIdle: Color,
    fillActive: Color,
    strokeColor: Color,
    accentColor: Color,
    alpha: Float,
    density: Float,
    textSp: Float
) {
    val radius = CornerRadius(rect.height / 2f, rect.height / 2f)
    drawRoundRect(
        color = if (active) fillActive else fillIdle,
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = radius
    )
    drawRoundRect(
        color = if (active) accentColor else strokeColor,
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = radius,
        style = Stroke(width = (if (active) 2.0f else 1.4f) * density)
    )
    if (label.isNotEmpty()) {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = textSp * density
            typeface = Typeface.DEFAULT_BOLD
            val a = (alpha.coerceIn(0.35f, 1f) * 255f).toInt()
            color = if (active) {
                android.graphics.Color.argb(a, 86, 204, 242)
            } else {
                android.graphics.Color.argb(a, 238, 244, 252)
            }
        }
        val baseline = rect.center.y - (textPaint.descent() + textPaint.ascent()) / 2f
        drawContext.canvas.nativeCanvas.drawText(label, rect.center.x, baseline, textPaint)
    }
}

private fun DrawScope.drawDpadArrows(center: Offset, radius: Float, color: Color, density: Float) {
    val offset = radius * 0.52f
    val s = radius * 0.22f
    // Up
    drawPath(Path().apply {
        moveTo(center.x, center.y - offset - s)
        lineTo(center.x + s * 0.8f, center.y - offset + s * 0.4f)
        lineTo(center.x - s * 0.8f, center.y - offset + s * 0.4f)
        close()
    }, color = color)
    // Down
    drawPath(Path().apply {
        moveTo(center.x, center.y + offset + s)
        lineTo(center.x + s * 0.8f, center.y + offset - s * 0.4f)
        lineTo(center.x - s * 0.8f, center.y + offset - s * 0.4f)
        close()
    }, color = color)
    // Left
    drawPath(Path().apply {
        moveTo(center.x - offset - s, center.y)
        lineTo(center.x - offset + s * 0.4f, center.y - s * 0.8f)
        lineTo(center.x - offset + s * 0.4f, center.y + s * 0.8f)
        close()
    }, color = color)
    // Right
    drawPath(Path().apply {
        moveTo(center.x + offset + s, center.y)
        lineTo(center.x + offset - s * 0.4f, center.y - s * 0.8f)
        lineTo(center.x + offset - s * 0.4f, center.y + s * 0.8f)
        close()
    }, color = color)
}

private fun DrawScope.drawAnalogStick(
    center: Offset,
    radius: Float,
    label: String,
    ptr: ActivePointer?,
    selectedInEdit: Boolean,
    fillIdle: Color,
    fillActive: Color,
    strokeColor: Color,
    accentColor: Color,
    alpha: Float,
    density: Float
) {
    val active = ptr != null || selectedInEdit
    drawCircle(color = if (active) fillActive else fillIdle, radius = radius, center = center)
    drawCircle(
        color = if (active) accentColor else strokeColor,
        radius = radius,
        center = center,
        style = Stroke(width = (if (active) 2.2f else 1.5f) * density)
    )

    val thumbCenter = if (ptr != null) {
        val dx = ptr.current.x - center.x
        val dy = ptr.current.y - center.y
        val dist = hypot(dx, dy)
        val maxDist = radius * 0.62f
        if (dist > maxDist && dist > 1e-4f) {
            Offset(center.x + dx / dist * maxDist, center.y + dy / dist * maxDist)
        } else {
            ptr.current
        }
    } else center

    drawCircle(
        color = if (active) accentColor.copy(alpha = alpha * 0.85f) else strokeColor.copy(alpha = alpha * 0.55f),
        radius = radius * 0.38f,
        center = thumbCenter
    )

    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
        typeface = Typeface.DEFAULT_BOLD
        val a = (alpha.coerceIn(0.35f, 1f) * 235f).toInt()
        color = android.graphics.Color.argb(a, 238, 244, 252)
    }
    val baseline = thumbCenter.y - (textPaint.descent() + textPaint.ascent()) / 2f
    drawContext.canvas.nativeCanvas.drawText(label, thumbCenter.x, baseline, textPaint)
}

private fun DrawScope.drawTriangleSymbol(center: Offset, size: Float, color: Color, density: Float) {
    val path = Path().apply {
        moveTo(center.x, center.y - size * 0.72f)
        lineTo(center.x + size * 0.72f, center.y + size * 0.58f)
        lineTo(center.x - size * 0.72f, center.y + size * 0.58f)
        close()
    }
    drawPath(path, color = color, style = Stroke(width = 2.0f * density, join = StrokeJoin.Round))
}

private fun DrawScope.drawCrossSymbol(center: Offset, r: Float, color: Color, density: Float) {
    drawLine(color, Offset(center.x - r, center.y - r), Offset(center.x + r, center.y + r), strokeWidth = 2.0f * density, cap = StrokeCap.Round)
    drawLine(color, Offset(center.x + r, center.y - r), Offset(center.x - r, center.y + r), strokeWidth = 2.0f * density, cap = StrokeCap.Round)
}

private fun DrawScope.drawSquareSymbol(center: Offset, r: Float, color: Color, density: Float) {
    drawRect(color = color, topLeft = Offset(center.x - r, center.y - r), size = Size(r * 2f, r * 2f), style = Stroke(width = 2.0f * density))
}
