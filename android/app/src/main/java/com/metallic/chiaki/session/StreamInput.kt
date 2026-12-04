package com.metallic.chiaki.session

import android.content.Context
import android.hardware.*
import android.os.SystemClock
import android.view.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.OnLifecycleEvent
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.controller.ComboMenuDetector
import com.metallic.chiaki.controller.ControllerMappingTable
import com.metallic.chiaki.controller.ControllerProfile
import com.metallic.chiaki.controller.DPadTouchMapper
import com.metallic.chiaki.controller.KeyboardMouseMapper
import com.metallic.chiaki.controller.MultiTouchPadMapper
import com.metallic.chiaki.controller.SixAxisMapper
import com.metallic.chiaki.lib.ControllerState

class StreamInput(val context: Context, val preferences: Preferences)
{
	var controllerStateChangedCallback: ((ControllerState) -> Unit)? = null
	var comboMenuTriggeredCallback: (() -> Unit)? = null
	var activeControllerProfile: ControllerProfile? = null
		private set

	var dpadTouchModeEnabled: Boolean = false
	var ps5TouchpadMode: Boolean = true

	private val comboMenuDetector = ComboMenuDetector()
	private val keyboardMouseMapper = KeyboardMouseMapper()
	private val multiTouchPadMapper = MultiTouchPadMapper(ps5Touchpad = true)
	private val dpadTouchMapper = DPadTouchMapper(ps5Touchpad = true)

	val controllerState: ControllerState get()
	{
		val kbMouseState = keyboardMouseMapper.buildControllerState()
		val controllerState = sensorControllerState or keyControllerState or motionControllerState or kbMouseState

		// prioritize motion controller's l2 and r2 over key
		// (some controllers send only key, others both but key earlier than full press)
		if(motionControllerState.l2State > 0U)
			controllerState.l2State = motionControllerState.l2State
		if(motionControllerState.r2State > 0U)
			controllerState.r2State = motionControllerState.r2State

		val merged = controllerState or touchControllerState or multiTouchPadMapper.state
		if(dpadTouchModeEnabled)
		{
			dpadTouchMapper.directionToTouchPoint(merged.buttons)?.let { (tx, ty) ->
				merged.startTouch(tx, ty)
			}
		}
		return merged
	}

	private val sensorControllerState = ControllerState() // from Motion Sensors (6-axis IMU / gyro fallback)
	private val keyControllerState = ControllerState() // from KeyEvents
	private val motionControllerState = ControllerState() // from MotionEvents
	var touchControllerState = ControllerState()
		set(value)
		{
			field = value
			controllerStateUpdated()
		}

	private val swapCrossMoon = preferences.swapCrossMoon

	private fun currentDisplayRotation(): Int {
		val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return Surface.ROTATION_0
		@Suppress("DEPRECATION")
		return windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_0
	}

	private val sensorEventListener = object: SensorEventListener {
		override fun onSensorChanged(event: SensorEvent)
		{
			val rotation = currentDisplayRotation()
			when(event.sensor.type)
			{
				Sensor.TYPE_ACCELEROMETER -> {
					val (ax, ay, az) = SixAxisMapper.mapAccelerometer(
						event.values[0], event.values[1], event.values[2], rotation
					)
					sensorControllerState.accelX = ax
					sensorControllerState.accelY = ay
					sensorControllerState.accelZ = az
				}
				Sensor.TYPE_GYROSCOPE -> {
					val (gx, gy, gz) = SixAxisMapper.mapGyroscope(
						event.values[0], event.values[1], event.values[2], rotation
					)
					sensorControllerState.gyroX = gx
					sensorControllerState.gyroY = gy
					sensorControllerState.gyroZ = gz
				}
				Sensor.TYPE_ROTATION_VECTOR -> {
					val q = floatArrayOf(0f, 0f, 0f, 0f)
					SensorManager.getQuaternionFromVector(q, event.values)
					sensorControllerState.orientX = if(rotation == Surface.ROTATION_90) -q[2] else q[2]
					sensorControllerState.orientY = q[3]
					sensorControllerState.orientZ = if(rotation == Surface.ROTATION_90) -q[1] else q[1]
					sensorControllerState.orientW = q[0]
				}
				else -> return
			}
			controllerStateUpdated()
		}

		override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
	}

	private val motionLifecycleObserver = object: LifecycleObserver {
		@OnLifecycleEvent(Lifecycle.Event.ON_RESUME)
		fun onResume()
		{
			val samplingPeriodUs = 4000
			val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
			listOfNotNull(
				sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER),
				sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE),
				sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
			).forEach {
				sensorManager.registerListener(sensorEventListener, it, samplingPeriodUs)
			}
		}

		@OnLifecycleEvent(Lifecycle.Event.ON_PAUSE)
		fun onPause()
		{
			val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
			sensorManager.unregisterListener(sensorEventListener)
		}
	}

	fun observe(lifecycleOwner: LifecycleOwner)
	{
		if(preferences.motionEnabled)
			lifecycleOwner.lifecycle.addObserver(motionLifecycleObserver)
	}

	private fun controllerStateUpdated()
	{
		val state = controllerState
		if(comboMenuDetector.update(state.buttons, SystemClock.elapsedRealtime()))
		{
			comboMenuTriggeredCallback?.invoke()
		}
		controllerStateChangedCallback?.let { it(state) }
	}

	fun dispatchKeyEvent(event: KeyEvent): Boolean
	{
		if(event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP)
			return false

		event.device?.let { device ->
			if((device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
				(device.sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)
			{
				activeControllerProfile = ControllerMappingTable.resolve(device)
			}
		}

		when(event.keyCode)
		{
			KeyEvent.KEYCODE_BUTTON_L2 -> {
				keyControllerState.l2State = if(event.action == KeyEvent.ACTION_DOWN) UByte.MAX_VALUE else 0U
				controllerStateUpdated()
				return true
			}
			KeyEvent.KEYCODE_BUTTON_R2 -> {
				keyControllerState.r2State = if(event.action == KeyEvent.ACTION_DOWN) UByte.MAX_VALUE else 0U
				controllerStateUpdated()
				return true
			}
		}

		val effectiveSwap = swapCrossMoon || (activeControllerProfile?.swapFaceButtonsByDefault == true)
		val buttonMask: UInt = when(event.keyCode)
		{
			KeyEvent.KEYCODE_BUTTON_A -> if(effectiveSwap) ControllerState.BUTTON_MOON else ControllerState.BUTTON_CROSS
			KeyEvent.KEYCODE_BUTTON_B -> if(effectiveSwap) ControllerState.BUTTON_CROSS else ControllerState.BUTTON_MOON
			KeyEvent.KEYCODE_BUTTON_X -> if(effectiveSwap) ControllerState.BUTTON_PYRAMID else ControllerState.BUTTON_BOX
			KeyEvent.KEYCODE_BUTTON_Y -> if(effectiveSwap) ControllerState.BUTTON_BOX else ControllerState.BUTTON_PYRAMID
			KeyEvent.KEYCODE_BUTTON_L1 -> ControllerState.BUTTON_L1
			KeyEvent.KEYCODE_BUTTON_R1 -> ControllerState.BUTTON_R1
			KeyEvent.KEYCODE_BUTTON_THUMBL -> ControllerState.BUTTON_L3
			KeyEvent.KEYCODE_BUTTON_THUMBR -> ControllerState.BUTTON_R3
			KeyEvent.KEYCODE_BUTTON_SELECT -> ControllerState.BUTTON_SHARE
			KeyEvent.KEYCODE_BUTTON_START -> ControllerState.BUTTON_OPTIONS
			KeyEvent.KEYCODE_BUTTON_C -> ControllerState.BUTTON_PS
			KeyEvent.KEYCODE_BUTTON_MODE -> ControllerState.BUTTON_PS
			else -> {
				if(keyboardMouseMapper.onKey(event.keyCode, event.action == KeyEvent.ACTION_DOWN))
				{
					controllerStateUpdated()
					return true
				}
				return false
			}
		}

		keyControllerState.buttons = keyControllerState.buttons.run {
			when(event.action)
			{
				KeyEvent.ACTION_DOWN -> this or buttonMask
				KeyEvent.ACTION_UP -> this and buttonMask.inv()
				else -> this
			}
		}

		controllerStateUpdated()
		return true
	}

	fun onGenericMotionEvent(event: MotionEvent): Boolean
	{
		if(event.source and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE)
		{
			val dx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
			val dy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
			if(dx != 0f || dy != 0f)
			{
				keyboardMouseMapper.onMouseMove(dx, dy)
				controllerStateUpdated()
				return true
			}
		}

		if(event.source and InputDevice.SOURCE_CLASS_JOYSTICK != InputDevice.SOURCE_CLASS_JOYSTICK)
			return false

		event.device?.let { device ->
			activeControllerProfile = ControllerMappingTable.resolve(device)
		}

		fun Float.signedAxis() = (this * Short.MAX_VALUE).toInt().toShort()
		fun Float.unsignedAxis() = (this * UByte.MAX_VALUE.toFloat()).toUInt().toUByte()
		motionControllerState.leftX = event.getAxisValue(MotionEvent.AXIS_X).signedAxis()
		motionControllerState.leftY = event.getAxisValue(MotionEvent.AXIS_Y).signedAxis()
		motionControllerState.rightX = event.getAxisValue(MotionEvent.AXIS_Z).signedAxis()
		motionControllerState.rightY = event.getAxisValue(MotionEvent.AXIS_RZ).signedAxis()
		motionControllerState.l2State = event.getAxisValue(MotionEvent.AXIS_LTRIGGER).unsignedAxis()
		motionControllerState.r2State = event.getAxisValue(MotionEvent.AXIS_RTRIGGER).unsignedAxis()
		motionControllerState.buttons = motionControllerState.buttons.let {
			val dpadX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
			val dpadY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
			val dpadButtons =
				(if(dpadX > 0.5f) ControllerState.BUTTON_DPAD_RIGHT else 0U) or
						(if(dpadX < -0.5f) ControllerState.BUTTON_DPAD_LEFT else 0U) or
						(if(dpadY > 0.5f) ControllerState.BUTTON_DPAD_DOWN else 0U) or
						(if(dpadY < -0.5f) ControllerState.BUTTON_DPAD_UP else 0U)
			it and (ControllerState.BUTTON_DPAD_RIGHT or
					ControllerState.BUTTON_DPAD_LEFT or
					ControllerState.BUTTON_DPAD_DOWN or
					ControllerState.BUTTON_DPAD_UP).inv() or
					dpadButtons
		}
		controllerStateUpdated()
		return true
	}

	fun onMultiTouchPadEvent(event: MotionEvent, viewWidth: Float, viewHeight: Float): Boolean
	{
		when(event.actionMasked)
		{
			MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
				val idx = event.actionIndex
				multiTouchPadMapper.onPointerDown(
					event.getPointerId(idx), event.getX(idx), event.getY(idx), viewWidth, viewHeight
				)
			}
			MotionEvent.ACTION_MOVE -> {
				for(i in 0 until event.pointerCount)
				{
					multiTouchPadMapper.onPointerMove(
						event.getPointerId(i), event.getX(i), event.getY(i), viewWidth, viewHeight
					)
				}
			}
			MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
				val idx = event.actionIndex
				multiTouchPadMapper.onPointerUp(event.getPointerId(idx))
			}
			MotionEvent.ACTION_CANCEL -> {
				multiTouchPadMapper.clearAll()
			}
			else -> return false
		}
		controllerStateUpdated()
		return true
	}
}
