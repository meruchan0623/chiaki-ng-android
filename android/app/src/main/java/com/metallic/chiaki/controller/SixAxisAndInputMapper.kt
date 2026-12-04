// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.view.KeyEvent
import android.view.Surface
import com.metallic.chiaki.lib.ControllerState
import kotlin.math.roundToInt

/**
 * Six-axis IMU (accelerometer + gyroscope) mapper with display rotation compensation
 * and gyroscope fallback support.
 */
data class SixAxisSample(
	val accelX: Float = 0f,
	val accelY: Float = 1f,
	val accelZ: Float = 0f,
	val gyroX: Float = 0f,
	val gyroY: Float = 0f,
	val gyroZ: Float = 0f,
	val orientX: Float = 0f,
	val orientY: Float = 0f,
	val orientZ: Float = 0f,
	val orientW: Float = 1f
)

object SixAxisMapper {
	const val GRAVITY_EARTH = 9.80665f

	fun mapAccelerometer(rawX: Float, rawY: Float, rawZ: Float, rotation: Int = Surface.ROTATION_0): Triple<Float, Float, Float> {
		var ax = rawY / GRAVITY_EARTH
		val ay = rawZ / GRAVITY_EARTH
		var az = rawX / GRAVITY_EARTH
		when (rotation) {
			Surface.ROTATION_90 -> {
				ax = -ax
				az = -az
			}
			Surface.ROTATION_180 -> {
				ax = -ax
			}
			Surface.ROTATION_270 -> {
				// Standard landscape-right orientation: no inversion needed
			}
		}
		return Triple(ax, ay, az)
	}

	fun mapGyroscope(rawX: Float, rawY: Float, rawZ: Float, rotation: Int = Surface.ROTATION_0): Triple<Float, Float, Float> {
		var gx = rawY
		val gy = rawZ
		var gz = rawX
		when (rotation) {
			Surface.ROTATION_90 -> {
				gx = -gx
				gz = -gz
			}
			Surface.ROTATION_180 -> {
				gx = -gx
			}
		}
		return Triple(gx, gy, gz)
	}

	fun applyToControllerState(state: ControllerState, sample: SixAxisSample) {
		state.accelX = sample.accelX
		state.accelY = sample.accelY
		state.accelZ = sample.accelZ
		state.gyroX = sample.gyroX
		state.gyroY = sample.gyroY
		state.gyroZ = sample.gyroZ
		state.orientX = sample.orientX
		state.orientY = sample.orientY
		state.orientZ = sample.orientZ
		state.orientW = sample.orientW
	}
}

/**
 * 4-button combo menu detector (default: L1 + R1 + L3 + R3 held for holdThresholdMs).
 */
class ComboMenuDetector(
	val comboMask: UInt = DEFAULT_COMBO_MASK,
	val holdThresholdMs: Long = 350L
) {
	companion object {
		val DEFAULT_COMBO_MASK: UInt =
			ControllerState.BUTTON_L1 or
			ControllerState.BUTTON_R1 or
			ControllerState.BUTTON_L3 or
			ControllerState.BUTTON_R3
	}

	private var holdStartMs: Long? = null
	private var firedForCurrentHold: Boolean = false

	/**
	 * Returns true exactly once when all 4 buttons in [comboMask] have been held for >= [holdThresholdMs].
	 */
	fun update(buttons: UInt, nowMs: Long): Boolean {
		val allPressed = (buttons and comboMask) == comboMask
		if (!allPressed) {
			holdStartMs = null
			firedForCurrentHold = false
			return false
		}
		val start = holdStartMs
		if (start == null) {
			holdStartMs = nowMs
			return false
		}
		if (!firedForCurrentHold && (nowMs - start) >= holdThresholdMs) {
			firedForCurrentHold = true
			return true
		}
		return false
	}

	fun reset() {
		holdStartMs = null
		firedForCurrentHold = false
	}
}

/**
 * D-Pad touch mode mapper: maps D-pad directions to virtual touchpad swipe coordinates
 * (ported from gui/src/streamsession.cpp D-pad touch logic).
 */
class DPadTouchMapper(
	private val ps5Touchpad: Boolean = true
) {
	val maxX: Int get() = if (ps5Touchpad) 1919 else 1920
	val maxY: Int get() = if (ps5Touchpad) 1079 else 942

	fun directionToTouchPoint(buttons: UInt): Pair<UShort, UShort>? {
		val left = (buttons and ControllerState.BUTTON_DPAD_LEFT) != 0U
		val right = (buttons and ControllerState.BUTTON_DPAD_RIGHT) != 0U
		val up = (buttons and ControllerState.BUTTON_DPAD_UP) != 0U
		val down = (buttons and ControllerState.BUTTON_DPAD_DOWN) != 0U
		if (!left && !right && !up && !down) return null

		val cx = maxX / 2
		val cy = maxY / 2
		val dx = (maxX * 0.35f).roundToInt()
		val dy = (maxY * 0.35f).roundToInt()

		val x = when {
			left && !right -> cx - dx
			right && !left -> cx + dx
			else -> cx
		}.coerceIn(0, maxX)

		val y = when {
			up && !down -> cy - dy
			down && !up -> cy + dy
			else -> cy
		}.coerceIn(0, maxY)

		return x.toUShort() to y.toUShort()
	}
}

/**
 * Keyboard & Mouse to PlayStation ControllerState mapper.
 */
class KeyboardMouseMapper(
	var mouseSensitivity: Float = 24.0f
) {
	private val pressedKeys = mutableSetOf<Int>()
	private var mouseLeftDown = false
	private var mouseRightDown = false
	private var mouseMiddleDown = false
	private var rightStickX: Short = 0
	private var rightStickY: Short = 0

	fun onKey(keyCode: Int, isDown: Boolean): Boolean {
		if (!isMappedKey(keyCode)) return false
		if (isDown) pressedKeys.add(keyCode) else pressedKeys.remove(keyCode)
		return true
	}

	fun onMouseMove(deltaX: Float, deltaY: Float) {
		val scaledX = (deltaX * mouseSensitivity * 32.0f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
		val scaledY = (deltaY * mouseSensitivity * 32.0f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
		rightStickX = scaledX.toShort()
		rightStickY = scaledY.toShort()
	}

	fun decayMouseDelta() {
		rightStickX = 0
		rightStickY = 0
	}

	fun onMouseButton(left: Boolean? = null, right: Boolean? = null, middle: Boolean? = null) {
		if (left != null) mouseLeftDown = left
		if (right != null) mouseRightDown = right
		if (middle != null) mouseMiddleDown = middle
	}

	fun buildControllerState(): ControllerState {
		var buttons = 0U
		if (KeyEvent.KEYCODE_SPACE in pressedKeys) buttons = buttons or ControllerState.BUTTON_CROSS
		if (KeyEvent.KEYCODE_C in pressedKeys || KeyEvent.KEYCODE_BACK in pressedKeys) buttons = buttons or ControllerState.BUTTON_MOON
		if (KeyEvent.KEYCODE_R in pressedKeys) buttons = buttons or ControllerState.BUTTON_BOX
		if (KeyEvent.KEYCODE_F in pressedKeys) buttons = buttons or ControllerState.BUTTON_PYRAMID
		if (KeyEvent.KEYCODE_Q in pressedKeys) buttons = buttons or ControllerState.BUTTON_L1
		if (KeyEvent.KEYCODE_E in pressedKeys) buttons = buttons or ControllerState.BUTTON_R1
		if (KeyEvent.KEYCODE_SHIFT_LEFT in pressedKeys) buttons = buttons or ControllerState.BUTTON_L3
		if (KeyEvent.KEYCODE_V in pressedKeys || mouseMiddleDown) buttons = buttons or ControllerState.BUTTON_R3
		if (KeyEvent.KEYCODE_ENTER in pressedKeys) buttons = buttons or ControllerState.BUTTON_OPTIONS
		if (KeyEvent.KEYCODE_TAB in pressedKeys) buttons = buttons or ControllerState.BUTTON_TOUCHPAD
		if (KeyEvent.KEYCODE_ESCAPE in pressedKeys) buttons = buttons or ControllerState.BUTTON_PS
		if (KeyEvent.KEYCODE_DPAD_UP in pressedKeys) buttons = buttons or ControllerState.BUTTON_DPAD_UP
		if (KeyEvent.KEYCODE_DPAD_DOWN in pressedKeys) buttons = buttons or ControllerState.BUTTON_DPAD_DOWN
		if (KeyEvent.KEYCODE_DPAD_LEFT in pressedKeys) buttons = buttons or ControllerState.BUTTON_DPAD_LEFT
		if (KeyEvent.KEYCODE_DPAD_RIGHT in pressedKeys) buttons = buttons or ControllerState.BUTTON_DPAD_RIGHT

		val lx = when {
			KeyEvent.KEYCODE_A in pressedKeys && KeyEvent.KEYCODE_D !in pressedKeys -> Short.MIN_VALUE
			KeyEvent.KEYCODE_D in pressedKeys && KeyEvent.KEYCODE_A !in pressedKeys -> Short.MAX_VALUE
			else -> 0
		}
		val ly = when {
			KeyEvent.KEYCODE_W in pressedKeys && KeyEvent.KEYCODE_S !in pressedKeys -> Short.MIN_VALUE
			KeyEvent.KEYCODE_S in pressedKeys && KeyEvent.KEYCODE_W !in pressedKeys -> Short.MAX_VALUE
			else -> 0
		}

		return ControllerState(
			buttons = buttons,
			l2State = if (mouseRightDown) UByte.MAX_VALUE else 0U,
			r2State = if (mouseLeftDown) UByte.MAX_VALUE else 0U,
			leftX = lx,
			leftY = ly,
			rightX = rightStickX,
			rightY = rightStickY
		)
	}

	private fun isMappedKey(keyCode: Int): Boolean = when (keyCode) {
		KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_D,
		KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_F,
		KeyEvent.KEYCODE_Q, KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_V,
		KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_ESCAPE,
		KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
		else -> false
	}
}

/**
 * Multi-finger touchpad mapper supporting up to 2 simultaneous touches (CHIAKI_CONTROLLER_TOUCHES_MAX = 2)
 * with PS4 (1920x942) and PS5 (1919x1079) coordinate scaling.
 */
class MultiTouchPadMapper(
	private val ps5Touchpad: Boolean = true
) {
	val touchpadWidth: Int get() = if (ps5Touchpad) 1919 else 1920
	val touchpadHeight: Int get() = if (ps5Touchpad) 1079 else 942

	private val pointerToTouchId = mutableMapOf<Int, UByte>()
	val state = ControllerState()

	fun onPointerDown(pointerId: Int, x: Float, y: Float, viewWidth: Float, viewHeight: Float): UByte? {
		if (pointerToTouchId.containsKey(pointerId)) {
			onPointerMove(pointerId, x, y, viewWidth, viewHeight)
			return pointerToTouchId[pointerId]
		}
		val (tx, ty) = toTouchpadCoords(x, y, viewWidth, viewHeight)
		val touchId = state.startTouch(tx, ty) ?: return null
		pointerToTouchId[pointerId] = touchId
		return touchId
	}

	fun onPointerMove(pointerId: Int, x: Float, y: Float, viewWidth: Float, viewHeight: Float): Boolean {
		val touchId = pointerToTouchId[pointerId] ?: return false
		val (tx, ty) = toTouchpadCoords(x, y, viewWidth, viewHeight)
		return state.setTouchPos(touchId, tx, ty)
	}

	fun onPointerUp(pointerId: Int) {
		val touchId = pointerToTouchId.remove(pointerId) ?: return
		state.stopTouch(touchId)
	}

	fun clearAll() {
		pointerToTouchId.values.forEach { state.stopTouch(it) }
		pointerToTouchId.clear()
	}

	fun activeTouchCount(): Int = pointerToTouchId.size

	fun toTouchpadCoords(x: Float, y: Float, viewWidth: Float, viewHeight: Float): Pair<UShort, UShort> {
		val safeW = if (viewWidth > 0f) viewWidth else 1f
		val safeH = if (viewHeight > 0f) viewHeight else 1f
		val nx = (x / safeW).coerceIn(0f, 1f)
		val ny = (y / safeH).coerceIn(0f, 1f)
		val tx = (nx * touchpadWidth).roundToInt().coerceIn(0, touchpadWidth).toUShort()
		val ty = (ny * touchpadHeight).roundToInt().coerceIn(0, touchpadHeight).toUShort()
		return tx to ty
	}
}
