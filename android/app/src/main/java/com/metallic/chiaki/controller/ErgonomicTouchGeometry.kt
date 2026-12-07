// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import com.metallic.chiaki.lib.ControllerState
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure-Kotlin geometric hit-testing and input mapping engine for the ergonomic multi-touch
 * virtual gamepad (8-way D-pad, PS diamond face buttons with diagonal thumb-roll chords,
 * radial deadzone analog sticks, touchpad coordinate mapping, and auto-visibility state).
 */
object ErgonomicTouchGeometry {

	fun computeDpadMask(dx: Float, dy: Float, deadzone: Float = 0.24f): UInt {
		val r = hypot(dx, dy)
		if (r < deadzone) return 0U

		val deg = normalizedDegrees(dx, dy)
		return when {
			deg < 22.5 || deg >= 337.5 -> ControllerState.BUTTON_DPAD_RIGHT
			deg < 67.5 -> ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_DOWN
			deg < 112.5 -> ControllerState.BUTTON_DPAD_DOWN
			deg < 157.5 -> ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_DOWN
			deg < 202.5 -> ControllerState.BUTTON_DPAD_LEFT
			deg < 247.5 -> ControllerState.BUTTON_DPAD_LEFT or ControllerState.BUTTON_DPAD_UP
			deg < 292.5 -> ControllerState.BUTTON_DPAD_UP
			else -> ControllerState.BUTTON_DPAD_RIGHT or ControllerState.BUTTON_DPAD_UP
		}
	}

	fun computeFaceButtonsMask(
		dx: Float,
		dy: Float,
		deadzone: Float = 0.20f,
		swapCrossMoon: Boolean = false
	): UInt {
		val r = hypot(dx, dy)
		if (r < deadzone) return 0U

		val top = ControllerState.BUTTON_PYRAMID
		val left = ControllerState.BUTTON_BOX
		val right = if (swapCrossMoon) ControllerState.BUTTON_CROSS else ControllerState.BUTTON_MOON
		val bottom = if (swapCrossMoon) ControllerState.BUTTON_MOON else ControllerState.BUTTON_CROSS

		val deg = normalizedDegrees(dx, dy)
		return when {
			deg < 22.5 || deg >= 337.5 -> right
			deg < 67.5 -> right or bottom
			deg < 112.5 -> bottom
			deg < 157.5 -> left or bottom
			deg < 202.5 -> left
			deg < 247.5 -> left or top
			deg < 292.5 -> top
			else -> right or top
		}
	}

	fun packStickAxes(
		dxPx: Float,
		dyPx: Float,
		maxRadiusPx: Float,
		deadzone: Float = 0.08f
	): Int {
		if (maxRadiusPx <= 0f) return 0
		val nx = dxPx / maxRadiusPx
		val ny = dyPx / maxRadiusPx
		val r = hypot(nx, ny)
		val dz = deadzone.coerceIn(0f, 0.99f)
		if (r <= dz || r == 0f) return 0

		val clampedR = r.coerceAtMost(1f)
		val scaledMag = ((clampedR - dz) / (1f - dz)).coerceIn(0f, 1f)
		val ux = nx / r
		val uy = ny / r
		val sx = (ux * scaledMag * 32767f).roundToInt().coerceIn(-32767, 32767)
		val sy = (uy * scaledMag * 32767f).roundToInt().coerceIn(-32767, 32767)
		return (sx shl 16) or (sy and 0xFFFF)
	}

	fun computeStickAxes(
		dxPx: Float,
		dyPx: Float,
		maxRadiusPx: Float,
		deadzone: Float = 0.08f
	): Pair<Short, Short> {
		val packed = packStickAxes(dxPx, dyPx, maxRadiusPx, deadzone)
		return (packed shr 16).toShort() to packed.toShort()
	}

	fun packTouchpadPoint(nx: Float, ny: Float, ps5Touchpad: Boolean = false): Int {
		val cx = nx.coerceIn(0f, 1f)
		val cy = ny.coerceIn(0f, 1f)
		val maxW = if (ps5Touchpad) 1919 else ControllerState.TOUCHPAD_WIDTH.toInt()
		val maxH = if (ps5Touchpad) 1079 else ControllerState.TOUCHPAD_HEIGHT.toInt()
		val tx = (cx * maxW.toFloat()).roundToInt().coerceIn(0, maxW)
		val ty = (cy * maxH.toFloat()).roundToInt().coerceIn(0, maxH)
		return (tx shl 16) or (ty and 0xFFFF)
	}

	fun mapTouchpadPoint(nx: Float, ny: Float, ps5Touchpad: Boolean = false): Pair<UShort, UShort> {
		val packed = packTouchpadPoint(nx, ny, ps5Touchpad)
		return (packed ushr 16).toUShort() to (packed and 0xFFFF).toUShort()
	}

	fun resolveVirtualPadVisible(hasPhysicalGamepad: Boolean, userOverride: Boolean?): Boolean =
		userOverride ?: !hasPhysicalGamepad

	/**
	 * Returns true when the left stick is pushed upward past the outer sprint ring
	 * (distance > maxRadiusPx * sprintRadiusFactor and normalized y <= upThreshold),
	 * enabling automatic L3 sprint lock while held.
	 */
	fun isLeftStickSprintLocked(
		dxPx: Float,
		dyPx: Float,
		maxRadiusPx: Float,
		sprintRadiusFactor: Float = 1.22f,
		upThreshold: Float = -0.90f
	): Boolean {
		if (maxRadiusPx <= 0f) return false
		val r = hypot(dxPx, dyPx)
		if (r <= maxRadiusPx * sprintRadiusFactor) return false
		val uy = dyPx / r
		return uy <= upThreshold
	}

	/**
	 * Computes linear 0..255 analog trigger pressure when pressing L2/R2 and sliding downward.
	 * Pressing at origin yields [basePressure], sliding down by [maxSlidePx] reaches 255,
	 * and sliding up decreases down to 0.
	 */
	fun computeAnalogTriggerSlide(
		dyPx: Float,
		maxSlidePx: Float,
		basePressure: Int = 180
	): UByte {
		if (maxSlidePx <= 0f) return basePressure.coerceIn(0, 255).toUByte()
		val ratio = (dyPx / maxSlidePx).coerceIn(-1f, 1f)
		val value = if (ratio >= 0f) {
			basePressure + ((255 - basePressure) * ratio).roundToInt()
		} else {
			(basePressure * (1f + ratio)).roundToInt()
		}
		return value.coerceIn(0, 255).toUByte()
	}

	private fun normalizedDegrees(dx: Float, dy: Float): Double {
		val raw = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
		return if (raw < 0.0) raw + 360.0 else raw
	}
}
