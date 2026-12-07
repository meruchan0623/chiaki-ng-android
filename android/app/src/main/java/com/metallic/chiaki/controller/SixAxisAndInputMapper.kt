// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.controller

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import com.metallic.chiaki.lib.ControllerState
import kotlin.math.abs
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

	fun applyAccelerometerInto(
		state: ControllerState,
		rawX: Float,
		rawY: Float,
		rawZ: Float,
		rotation: Int = Surface.ROTATION_0
	) {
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
		}
		state.accelX = ax
		state.accelY = ay
		state.accelZ = az
	}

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

	fun applyGyroscopeInto(
		state: ControllerState,
		rawX: Float,
		rawY: Float,
		rawZ: Float,
		rotation: Int = Surface.ROTATION_0
	) {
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
		state.gyroX = gx
		state.gyroY = gy
		state.gyroZ = gz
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

	fun effectiveRotation(displayRotation: Int, usingExternalGamepadSensor: Boolean): Int =
		if (usingExternalGamepadSensor) Surface.ROTATION_0 else displayRotation
}

/**
 * Normalizes analog stick and trigger axes with safe clamping, flat deadzone handling,
 * and digital-vs-analog trigger arbitration so L2/R2 never spike to 255 on release.
 */
object GamepadAxisMapper {
	fun normalizeSignedAxis(raw: Float, flatDeadzone: Float = 0.0f): Short {
		if (!raw.isFinite()) return 0
		val clamped = raw.coerceIn(-1.0f, 1.0f)
		val dz = flatDeadzone.coerceIn(0.0f, 0.45f)
		if (abs(clamped) <= dz) return 0
		return (clamped * Short.MAX_VALUE.toFloat())
			.roundToInt()
			.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
			.toShort()
	}

	fun normalizeTriggerAxis(raw: Float): UByte {
		if (!raw.isFinite()) return 0U
		val clamped = raw.coerceIn(0.0f, 1.0f)
		return (clamped * 255.0f).roundToInt().coerceIn(0, 255).toUByte()
	}

	fun resolveTriggerValue(primaryAxis: Float, fallbackAxis: Float): UByte =
		normalizeTriggerAxis(maxOf(primaryAxis, fallbackAxis))

	fun resolveMergedTrigger(
		analogValue: UByte,
		keyValue: UByte,
		deviceHasAnalogTrigger: Boolean
	): UByte {
		if (deviceHasAnalogTrigger) {
			return analogValue
		}
		return if (analogValue > 0U) analogValue else keyValue
	}
}

/**
 * Resolves PlayStation face button masks with coherent interaction between user
 * [swapCrossMoonPreference] and per-device [ControllerProfile.swapFaceButtonsByDefault]
 * (e.g. Nintendo Switch Pro / Joy-Con) without double-negation.
 */
object GamepadFaceButtonMapper {
	fun resolveEffectiveSwap(
		swapCrossMoonPreference: Boolean,
		profile: ControllerProfile?
	): Boolean = swapCrossMoonPreference || (profile?.swapFaceButtonsByDefault == true)

	fun resolveFaceButtonMask(
		keyCode: Int,
		swapCrossMoonPreference: Boolean,
		profile: ControllerProfile?
	): UInt {
		val effectiveSwap = resolveEffectiveSwap(swapCrossMoonPreference, profile)
		return when (keyCode) {
			KeyEvent.KEYCODE_BUTTON_A -> if (effectiveSwap) ControllerState.BUTTON_MOON else ControllerState.BUTTON_CROSS
			KeyEvent.KEYCODE_BUTTON_B -> if (effectiveSwap) ControllerState.BUTTON_CROSS else ControllerState.BUTTON_MOON
			KeyEvent.KEYCODE_BUTTON_X -> if (effectiveSwap) ControllerState.BUTTON_PYRAMID else ControllerState.BUTTON_BOX
			KeyEvent.KEYCODE_BUTTON_Y -> if (effectiveSwap) ControllerState.BUTTON_BOX else ControllerState.BUTTON_PYRAMID
			else -> 0U
		}
	}
}

/**
 * Pure key-event routing policy between gameplay input, HUD overlay dismissal, and modal UI dialogs.
 */
object StreamInputRoutingPolicy {
	enum class KeyRoute {
		SEND_TO_GAMEPLAY,
		DISMISS_OVERLAY,
		PASS_TO_UI
	}

	fun resolveKeyRoute(
		isGameplayActive: Boolean,
		overlayVisible: Boolean,
		hasModalDialog: Boolean,
		keyCode: Int
	): KeyRoute {
		if (isGameplayActive) {
			return KeyRoute.SEND_TO_GAMEPLAY
		}
		if (overlayVisible && !hasModalDialog && keyCode == KeyEvent.KEYCODE_BUTTON_B) {
			return KeyRoute.DISMISS_OVERLAY
		}
		return KeyRoute.PASS_TO_UI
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
	var ps5Touchpad: Boolean = true
) {
	val maxX: Int get() = if (ps5Touchpad) 1919 else 1920
	val maxY: Int get() = if (ps5Touchpad) 1079 else 942

	fun directionToPackedTouchPoint(buttons: UInt): Int {
		val left = (buttons and ControllerState.BUTTON_DPAD_LEFT) != 0U
		val right = (buttons and ControllerState.BUTTON_DPAD_RIGHT) != 0U
		val up = (buttons and ControllerState.BUTTON_DPAD_UP) != 0U
		val down = (buttons and ControllerState.BUTTON_DPAD_DOWN) != 0U
		if (!left && !right && !up && !down) return -1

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

		return (x shl 16) or (y and 0xFFFF)
	}

	fun directionToTouchPoint(buttons: UInt): Pair<UShort, UShort>? {
		val packed = directionToPackedTouchPoint(buttons)
		if (packed < 0) return null
		return (packed ushr 16).toUShort() to (packed and 0xFFFF).toUShort()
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

	fun hasActiveMouseDelta(): Boolean =
		rightStickX != 0.toShort() || rightStickY != 0.toShort()

	fun onMouseButton(left: Boolean? = null, right: Boolean? = null, middle: Boolean? = null) {
		if (left != null) mouseLeftDown = left
		if (right != null) mouseRightDown = right
		if (middle != null) mouseMiddleDown = middle
	}

	fun reset() {
		pressedKeys.clear()
		mouseLeftDown = false
		mouseRightDown = false
		mouseMiddleDown = false
		rightStickX = 0
		rightStickY = 0
	}

	fun buildControllerStateInto(dst: ControllerState) {
		var buttons = 0U
		if (KeyEvent.KEYCODE_SPACE in pressedKeys) buttons = buttons or ControllerState.BUTTON_CROSS
		if (KeyEvent.KEYCODE_C in pressedKeys) buttons = buttons or ControllerState.BUTTON_MOON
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

		dst.buttons = buttons
		dst.l2State = if (mouseRightDown) UByte.MAX_VALUE else 0U
		dst.r2State = if (mouseLeftDown) UByte.MAX_VALUE else 0U
		dst.leftX = lx
		dst.leftY = ly
		dst.rightX = rightStickX
		dst.rightY = rightStickY
	}

	fun buildControllerState(): ControllerState =
		ControllerState().also { buildControllerStateInto(it) }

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
 * Identifies physical/Bluetooth controller touchpads (e.g. Sony DualSense / DualShock 4 composite
 * `hid-playstation` & `hid-sony` touchpad nodes, Steam Deck / Legion Go trackpads) and resolves
 * both capacitive touch events and physical clickpad presses across captured (`SOURCE_TOUCHPAD`)
 * and uncaptured (`SOURCE_MOUSE` / `KeyEvent`) Android input paths.
 */
object ControllerTouchpadHelper {
	/** Linux `BTN_LEFT` (0x110) emitted by `hid-playstation` / `hid-sony` for touchpad click. */
	const val SCAN_BTN_LEFT = 272

	/** Legacy `hid-generic` clickpad scancode (0x13d) on DualShock 4 / DualSense raw HID descriptors. */
	const val SCAN_LEGACY_CLICKPAD = 317

	private val CONTROLLER_NAME_TOKENS = listOf(
		"controller",
		"dualsense",
		"dualshock",
		"wireless",
		"playstation",
		"ps5",
		"ps4",
		"gamepad"
	)

	fun isControllerTouchpadDevice(
		vendorId: Int,
		productId: Int,
		deviceSources: Int,
		deviceName: String?
	): Boolean {
		val hasTouchpadSource = (deviceSources and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
		val hasTouchscreenSource = (deviceSources and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN
		if (hasTouchscreenSource && !hasTouchpadSource) {
			return false
		}
		if (hasTouchpadSource) {
			return true
		}

		val isGamepadOrJoystickNode =
			(deviceSources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
			(deviceSources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
		val profile = ControllerMappingTable.lookup(vendorId, productId)
		if (profile?.supportsTouchpad == true && !isGamepadOrJoystickNode) {
			return true
		}
		if (vendorId == ControllerMappingTable.VENDOR_SONY && !isGamepadOrJoystickNode) {
			val hasPointerSource =
				(deviceSources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
				(deviceSources and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE ||
				(deviceSources and InputDevice.SOURCE_CLASS_POINTER) == InputDevice.SOURCE_CLASS_POINTER
			if (hasPointerSource) return true
		}

		val lowerName = deviceName?.lowercase()?.trim().orEmpty()
		if (lowerName.contains("touchpad") || lowerName.contains("trackpad")) {
			if (CONTROLLER_NAME_TOKENS.any { lowerName.contains(it) }) {
				return true
			}
		}
		return false
	}

	fun isControllerTouchpadDevice(device: InputDevice?): Boolean {
		if (device == null || device.isVirtual) return false
		return isControllerTouchpadDevice(
			vendorId = device.vendorId,
			productId = device.productId,
			deviceSources = device.sources,
			deviceName = device.name
		)
	}

	fun isControllerTouchpadMotion(
		eventSource: Int,
		vendorId: Int,
		productId: Int,
		deviceSources: Int,
		deviceName: String?
	): Boolean {
		if ((eventSource and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN ||
			(eventSource and InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS
		) {
			return false
		}
		if ((eventSource and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD) {
			return true
		}
		val isMouseLike =
			(eventSource and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
			(eventSource and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
		if (isMouseLike) {
			val profile = ControllerMappingTable.lookup(vendorId, productId)
			if (profile?.supportsTouchpad == true || vendorId == ControllerMappingTable.VENDOR_SONY) {
				return true
			}
			return isControllerTouchpadDevice(vendorId, productId, deviceSources, deviceName)
		}
		return false
	}

	fun isControllerTouchpadMotion(event: MotionEvent): Boolean {
		val dev = event.device
		return isControllerTouchpadMotion(
			eventSource = event.source,
			vendorId = dev?.vendorId ?: 0,
			productId = dev?.productId ?: 0,
			deviceSources = dev?.sources ?: 0,
			deviceName = dev?.name
		)
	}

	fun isTouchpadClickKeyEvent(
		keyCode: Int,
		scanCode: Int,
		eventSource: Int,
		vendorId: Int,
		productId: Int,
		deviceSources: Int,
		deviceName: String?
	): Boolean {
		if (keyCode == KeyEvent.KEYCODE_BUTTON_1) {
			return true
		}
		if (scanCode == SCAN_BTN_LEFT && (
				(eventSource and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD ||
				vendorId == ControllerMappingTable.VENDOR_SONY ||
				ControllerMappingTable.lookup(vendorId, productId)?.supportsTouchpad == true ||
				isControllerTouchpadDevice(vendorId, productId, deviceSources, deviceName)
			)
		) {
			return true
		}

		val isGamepadNode =
			(deviceSources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
			(deviceSources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
		val fromStandaloneTouchpad =
			(eventSource and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD ||
			(!isGamepadNode && isControllerTouchpadDevice(vendorId, productId, deviceSources, deviceName))
		if (fromStandaloneTouchpad) {
			return when (keyCode) {
				KeyEvent.KEYCODE_BUTTON_1,
				KeyEvent.KEYCODE_BUTTON_SELECT,
				KeyEvent.KEYCODE_DPAD_CENTER,
				KeyEvent.KEYCODE_ENTER,
				KeyEvent.KEYCODE_NUMPAD_ENTER -> true
				KeyEvent.KEYCODE_UNKNOWN -> scanCode == SCAN_BTN_LEFT || scanCode == SCAN_LEGACY_CLICKPAD
				else -> false
			}
		}

		val supportsTouchpad = vendorId == ControllerMappingTable.VENDOR_SONY ||
			ControllerMappingTable.lookup(vendorId, productId)?.supportsTouchpad == true
		if (supportsTouchpad && scanCode == SCAN_LEGACY_CLICKPAD) {
			// Legacy Android / Shield keylayouts sometimes map 0x13d clickpad to BUTTON_SELECT or leave it UNKNOWN.
			// Never intercept KEYCODE_BUTTON_THUMBL (L3 on modern hid-playstation / hid-sony).
			if (keyCode == KeyEvent.KEYCODE_BUTTON_SELECT || keyCode == KeyEvent.KEYCODE_UNKNOWN) {
				return true
			}
		}
		return false
	}

	fun isTouchpadClickKeyEvent(event: KeyEvent): Boolean {
		val dev = event.device
		return isTouchpadClickKeyEvent(
			keyCode = event.keyCode,
			scanCode = event.scanCode,
			eventSource = event.source,
			vendorId = dev?.vendorId ?: 0,
			productId = dev?.productId ?: 0,
			deviceSources = dev?.sources ?: 0,
			deviceName = dev?.name
		)
	}

	fun resolveTouchpadButtonState(
		actionMasked: Int,
		actionButton: Int,
		buttonState: Int,
		currentPressed: Boolean
	): Boolean {
		val primaryDownInMask = (buttonState and MotionEvent.BUTTON_PRIMARY) != 0
		return when (actionMasked) {
			MotionEvent.ACTION_CANCEL -> false
			MotionEvent.ACTION_BUTTON_PRESS ->
				if (actionButton == MotionEvent.BUTTON_PRIMARY || primaryDownInMask) true else currentPressed
			MotionEvent.ACTION_BUTTON_RELEASE ->
				if (actionButton == MotionEvent.BUTTON_PRIMARY || !primaryDownInMask) false else currentPressed
			MotionEvent.ACTION_DOWN,
			MotionEvent.ACTION_POINTER_DOWN,
			MotionEvent.ACTION_MOVE,
			MotionEvent.ACTION_POINTER_UP,
			MotionEvent.ACTION_UP,
			MotionEvent.ACTION_HOVER_ENTER,
			MotionEvent.ACTION_HOVER_MOVE,
			MotionEvent.ACTION_HOVER_EXIT -> primaryDownInMask
			else -> currentPressed
		}
	}
}

/**
 * Suppresses Android's Tap-to-Click synthetic `BUTTON_PRIMARY` pulse when the controller touchpad
 * falls back to uncaptured `SOURCE_MOUSE` mode (`Tap Enable: true` in `TouchpadInputMapper`).
 *
 * Captured `SOURCE_TOUCHPAD` mode bypasses this filter (0ms latency) because Android's
 * `CapturedTouchpadEventConverter` does not synthesize Tap-to-Click.
 */
class UncapturedTouchpadTapFilter(
	val holdThresholdMs: Long = 45L
) {
	private var pendingPressStartMs: Long? = null
	private var promotedPressed: Boolean = false

	val isPending: Boolean get() = pendingPressStartMs != null && !promotedPressed
	val isPressed: Boolean get() = promotedPressed

	fun onPrimaryDown(nowMs: Long) {
		if (!promotedPressed && pendingPressStartMs == null) {
			pendingPressStartMs = nowMs
		}
	}

	fun evaluateHold(nowMs: Long): Boolean {
		val start = pendingPressStartMs ?: return false
		if (promotedPressed) return false
		if ((nowMs - start) >= holdThresholdMs) {
			promotedPressed = true
			pendingPressStartMs = null
			return true
		}
		return false
	}

	fun onPrimaryUp(): Boolean {
		pendingPressStartMs = null
		if (promotedPressed) {
			promotedPressed = false
			return true
		}
		return false
	}

	fun reset(): Boolean {
		pendingPressStartMs = null
		if (promotedPressed) {
			promotedPressed = false
			return true
		}
		return false
	}
}

/**
 * Multi-finger touchpad mapper supporting up to 2 simultaneous touches (CHIAKI_CONTROLLER_TOUCHES_MAX = 2)
 * with PS4 (1920x942) and PS5 (1919x1079) coordinate scaling and physical clickpad button state.
 */
class MultiTouchPadMapper(
	var ps5Touchpad: Boolean = true
) {
	companion object {
		private const val RELATIVE_POINTER_ID = -99
		private const val HOVER_POINTER_ID = -98
	}

	val touchpadWidth: Int get() = if (ps5Touchpad) 1919 else 1920
	val touchpadHeight: Int get() = if (ps5Touchpad) 1079 else 942

	private val pointerToTouchId = mutableMapOf<Int, UByte>()
	private var relativeCursorX: Float = touchpadWidth / 2f
	private var relativeCursorY: Float = touchpadHeight / 2f
	private var lastRelativeMoveMs: Long = 0L
	private var lastHoverMoveMs: Long = 0L

	var buttonPressed: Boolean = false
		private set

	val state = ControllerState()

	fun setButtonPressed(pressed: Boolean): Boolean {
		if (buttonPressed == pressed) return false
		buttonPressed = pressed
		state.buttons = if (pressed) {
			state.buttons or ControllerState.BUTTON_TOUCHPAD
		} else {
			state.buttons and ControllerState.BUTTON_TOUCHPAD.inv()
		}
		return true
	}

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

	fun onAxisRangePointerDown(
		pointerId: Int,
		rawX: Float,
		rawY: Float,
		minX: Float,
		maxX: Float,
		minY: Float,
		maxY: Float
	): UByte? {
		val spanX = (maxX - minX).takeIf { it > 0f } ?: touchpadWidth.toFloat()
		val spanY = (maxY - minY).takeIf { it > 0f } ?: touchpadHeight.toFloat()
		return onPointerDown(pointerId, rawX - minX, rawY - minY, spanX, spanY)
	}

	fun onAxisRangePointerMove(
		pointerId: Int,
		rawX: Float,
		rawY: Float,
		minX: Float,
		maxX: Float,
		minY: Float,
		maxY: Float,
		startIfAbsent: Boolean = false
	): Boolean {
		if (!pointerToTouchId.containsKey(pointerId)) {
			if (!startIfAbsent) return false
			return onAxisRangePointerDown(pointerId, rawX, rawY, minX, maxX, minY, maxY) != null
		}
		val spanX = (maxX - minX).takeIf { it > 0f } ?: touchpadWidth.toFloat()
		val spanY = (maxY - minY).takeIf { it > 0f } ?: touchpadHeight.toFloat()
		return onPointerMove(pointerId, rawX - minX, rawY - minY, spanX, spanY)
	}

	fun onRelativeSwipeDelta(dx: Float, dy: Float, nowMs: Long, scale: Float = 2.2f): Boolean {
		if (dx == 0f && dy == 0f) return false
		val maxW = touchpadWidth.toFloat()
		val maxH = touchpadHeight.toFloat()
		if (!pointerToTouchId.containsKey(RELATIVE_POINTER_ID)) {
			relativeCursorX = maxW / 2f
			relativeCursorY = maxH / 2f
		}
		relativeCursorX = (relativeCursorX + dx * scale).coerceIn(0f, maxW)
		relativeCursorY = (relativeCursorY + dy * scale).coerceIn(0f, maxH)
		lastRelativeMoveMs = nowMs
		return onPointerDown(RELATIVE_POINTER_ID, relativeCursorX, relativeCursorY, maxW, maxH) != null
	}

	fun expireRelativeSwipeIfIdle(nowMs: Long, idleTimeoutMs: Long = 120L): Boolean {
		if (!pointerToTouchId.containsKey(RELATIVE_POINTER_ID)) return false
		if (buttonPressed) return false
		if ((nowMs - lastRelativeMoveMs) < idleTimeoutMs) return false
		onPointerUp(RELATIVE_POINTER_ID)
		return true
	}

	fun onHoverTouchPoint(x: Float, y: Float, viewWidth: Float, viewHeight: Float, nowMs: Long): Boolean {
		lastHoverMoveMs = nowMs
		return onPointerDown(HOVER_POINTER_ID, x, y, viewWidth, viewHeight) != null
	}

	fun expireHoverTouchIfIdle(nowMs: Long, idleTimeoutMs: Long = 120L): Boolean {
		if (!pointerToTouchId.containsKey(HOVER_POINTER_ID)) return false
		if (buttonPressed) return false
		if ((nowMs - lastHoverMoveMs) < idleTimeoutMs) return false
		onPointerUp(HOVER_POINTER_ID)
		return true
	}

	fun endHoverTouch(): Boolean {
		if (!pointerToTouchId.containsKey(HOVER_POINTER_ID)) return false
		onPointerUp(HOVER_POINTER_ID)
		return true
	}

	fun hasHoverOrRelativeTouch(): Boolean =
		pointerToTouchId.containsKey(HOVER_POINTER_ID) || pointerToTouchId.containsKey(RELATIVE_POINTER_ID)

	fun onPointerUp(pointerId: Int) {
		val touchId = pointerToTouchId.remove(pointerId) ?: return
		state.stopTouch(touchId)
	}

	fun clearAll() {
		pointerToTouchId.values.forEach { state.stopTouch(it) }
		pointerToTouchId.clear()
	}

	fun resetAll() {
		clearAll()
		setButtonPressed(false)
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
