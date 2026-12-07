package com.metallic.chiaki.session

import android.content.Context
import android.hardware.*
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.OnLifecycleEvent
import com.metallic.chiaki.BuildConfig
import com.metallic.chiaki.common.Preferences
import com.metallic.chiaki.controller.ComboMenuDetector
import com.metallic.chiaki.controller.ControllerMappingTable
import com.metallic.chiaki.controller.ControllerProfile
import com.metallic.chiaki.controller.ControllerTouchpadHelper
import com.metallic.chiaki.controller.DPadTouchMapper
import com.metallic.chiaki.controller.GamepadAxisMapper
import com.metallic.chiaki.controller.GamepadDeviceClassifier
import com.metallic.chiaki.controller.GamepadFaceButtonMapper
import com.metallic.chiaki.controller.KeyboardMouseMapper
import com.metallic.chiaki.controller.MultiTouchPadMapper
import com.metallic.chiaki.controller.SixAxisMapper
import com.metallic.chiaki.controller.UncapturedTouchpadTapFilter
import com.metallic.chiaki.lib.ControllerState

class StreamInput(val context: Context, val preferences: Preferences)
{
	var controllerStateChangedCallback: ((ControllerState) -> Unit)? = null
	var comboMenuTriggeredCallback: (() -> Unit)? = null
	var activeControllerProfile: ControllerProfile? = null
		private set

	var dpadTouchModeEnabled: Boolean = false
	var ps5TouchpadMode: Boolean = true
		set(value)
		{
			field = value
			multiTouchPadMapper.ps5Touchpad = value
			dpadTouchMapper.ps5Touchpad = value
		}

	private data class DeviceInputInfo(
		val profile: ControllerProfile,
		val useRxRyForRightStick: Boolean,
		val hasAnalogL2: Boolean,
		val hasAnalogR2: Boolean,
		val stickFlat: Float
	)

	private val stateLock = Any()
	private val mergedControllerState = ControllerState()
	private val cachedKbMouseState = ControllerState()
	private val quatScratch = FloatArray(4)
	private val deviceProfileCache = HashMap<Int, DeviceInputInfo>(8)
	@Volatile private var activeDeviceHasAnalogL2: Boolean = false
	@Volatile private var activeDeviceHasAnalogR2: Boolean = false
	@Volatile private var cachedDisplayRotation: Int = Surface.ROTATION_0
	@Volatile private var isMotionResumed: Boolean = false
	@Volatile private var activeSensorDeviceId: Int = -1
	@Volatile private var usingExternalGamepadSensor: Boolean = false
	val isUsingExternalGamepadImu: Boolean get() = usingExternalGamepadSensor
	private var sensorHandler: Handler? = null
	private var lastImuFlushNs: Long = 0L
	private var imuPendingFlush: Boolean = false
	private val imuFlushRunnable = Runnable {
		imuPendingFlush = false
		lastImuFlushNs = SystemClock.elapsedRealtimeNanos()
		controllerStateUpdated()
	}

	private val comboMenuDetector = ComboMenuDetector()
	private val keyboardMouseMapper = KeyboardMouseMapper()
	private val multiTouchPadMapper = MultiTouchPadMapper(ps5Touchpad = true)
	private val dpadTouchMapper = DPadTouchMapper(ps5Touchpad = true)
	private val uncapturedTapFilter = UncapturedTouchpadTapFilter(holdThresholdMs = UNCAPTURED_CLICK_HOLD_MS)
	private val mainHandler = Handler(Looper.getMainLooper())
	private val uncapturedClickPromoteRunnable = Runnable {
		if(uncapturedTapFilter.evaluateHold(SystemClock.elapsedRealtime()))
		{
			val changed = synchronized(stateLock) {
				multiTouchPadMapper.setButtonPressed(true)
			}
			if(changed)
			{
				controllerStateUpdated()
			}
		}
	}
	private val relativeTouchpadExpireRunnable = object: Runnable {
		override fun run()
		{
			val nowMs = SystemClock.elapsedRealtime()
			var expired = false
			var reschedule = false
			synchronized(stateLock) {
				val relExpired = multiTouchPadMapper.expireRelativeSwipeIfIdle(nowMs, RELATIVE_TOUCHPAD_IDLE_MS)
				val hoverExpired = multiTouchPadMapper.expireHoverTouchIfIdle(nowMs, RELATIVE_TOUCHPAD_IDLE_MS)
				expired = relExpired || hoverExpired
				reschedule = multiTouchPadMapper.activeTouchCount() > 0 && !multiTouchPadMapper.buttonPressed &&
					multiTouchPadMapper.hasHoverOrRelativeTouch()
			}
			if(expired)
			{
				controllerStateUpdated()
			}
			if(reschedule)
			{
				mainHandler.postDelayed(this, RELATIVE_TOUCHPAD_IDLE_MS)
			}
		}
	}
	private val mouseDecayRunnable = Runnable {
		val changed = synchronized(stateLock) {
			if(keyboardMouseMapper.hasActiveMouseDelta())
			{
				keyboardMouseMapper.decayMouseDelta()
				keyboardMouseMapper.buildControllerStateInto(cachedKbMouseState)
				true
			}
			else false
		}
		if(changed)
		{
			controllerStateUpdated()
		}
	}

	companion object
	{
		private const val RELATIVE_TOUCHPAD_IDLE_MS = 120L
		private const val UNCAPTURED_CLICK_HOLD_MS = 45L
		private const val MOUSE_DECAY_DELAY_MS = 12L
		private const val IMU_FLUSH_INTERVAL_NS = 4_000_000L
		private const val IMU_FLUSH_DELAY_MS = 4L

		private fun maxAbs(a: Short, b: Short): Short =
			if(kotlin.math.abs(a.toInt()) > kotlin.math.abs(b.toInt())) a else b
	}

	init
	{
		runCatching { cachedDisplayRotation = currentDisplayRotation() }
	}

	fun updateDisplayRotation(rotation: Int = currentDisplayRotation())
	{
		cachedDisplayRotation = rotation
	}

	fun clearDeviceProfileCache()
	{
		synchronized(stateLock) {
			deviceProfileCache.clear()
		}
	}

	private fun resolveCachedInputInfo(device: InputDevice): DeviceInputInfo
	{
		val id = device.id
		synchronized(stateLock) {
			deviceProfileCache[id]?.let { return it }
		}
		val profile = ControllerMappingTable.resolve(device)
		val hasZ = device.getMotionRange(MotionEvent.AXIS_Z) != null
		val hasRz = device.getMotionRange(MotionEvent.AXIS_RZ) != null
		val hasRx = device.getMotionRange(MotionEvent.AXIS_RX) != null
		val hasRy = device.getMotionRange(MotionEvent.AXIS_RY) != null
		val useRxRy = (!hasZ || !hasRz) && hasRx && hasRy
		val hasAnalogL2 = device.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null ||
			device.getMotionRange(MotionEvent.AXIS_BRAKE) != null
		val hasAnalogR2 = device.getMotionRange(MotionEvent.AXIS_RTRIGGER) != null ||
			device.getMotionRange(MotionEvent.AXIS_GAS) != null
		val stickFlat = (device.getMotionRange(MotionEvent.AXIS_X)?.flat ?: 0f).coerceIn(0f, 0.2f)
		val info = DeviceInputInfo(
			profile = profile,
			useRxRyForRightStick = useRxRy,
			hasAnalogL2 = hasAnalogL2,
			hasAnalogR2 = hasAnalogR2,
			stickFlat = stickFlat
		)
		synchronized(stateLock) {
			deviceProfileCache[id] = info
		}
		return info
	}

	private fun resolveCachedProfile(device: InputDevice): ControllerProfile =
		resolveCachedInputInfo(device).profile

	private fun mergeSourceIntoLocked(dst: ControllerState, src: ControllerState)
	{
		dst.buttons = dst.buttons or src.buttons
		if(src.l2State > dst.l2State) dst.l2State = src.l2State
		if(src.r2State > dst.r2State) dst.r2State = src.r2State
		dst.leftX = maxAbs(dst.leftX, src.leftX)
		dst.leftY = maxAbs(dst.leftY, src.leftY)
		dst.rightX = maxAbs(dst.rightX, src.rightX)
		dst.rightY = maxAbs(dst.rightY, src.rightY)
		for(i in 0 until 2)
		{
			if(dst.touches[i].id < 0 && src.touches[i].id >= 0)
			{
				dst.touches[i].id = src.touches[i].id
				dst.touches[i].x = src.touches[i].x
				dst.touches[i].y = src.touches[i].y
			}
		}
	}

	private fun mergeIntoLocked(dst: ControllerState)
	{
		// Start from sensorControllerState (carries IMU accel/gyro/orient)
		dst.buttons = sensorControllerState.buttons
		dst.l2State = sensorControllerState.l2State
		dst.r2State = sensorControllerState.r2State
		dst.leftX = sensorControllerState.leftX
		dst.leftY = sensorControllerState.leftY
		dst.rightX = sensorControllerState.rightX
		dst.rightY = sensorControllerState.rightY
		for(i in 0 until 2)
		{
			dst.touches[i].id = sensorControllerState.touches[i].id
			dst.touches[i].x = sensorControllerState.touches[i].x
			dst.touches[i].y = sensorControllerState.touches[i].y
		}
		dst.gyroX = sensorControllerState.gyroX
		dst.gyroY = sensorControllerState.gyroY
		dst.gyroZ = sensorControllerState.gyroZ
		dst.accelX = sensorControllerState.accelX
		dst.accelY = sensorControllerState.accelY
		dst.accelZ = sensorControllerState.accelZ
		dst.orientX = sensorControllerState.orientX
		dst.orientY = sensorControllerState.orientY
		dst.orientZ = sensorControllerState.orientZ
		dst.orientW = sensorControllerState.orientW

		mergeSourceIntoLocked(dst, keyControllerState)
		mergeSourceIntoLocked(dst, motionControllerState)
		mergeSourceIntoLocked(dst, _usbDualSenseControllerState)
		mergeSourceIntoLocked(dst, cachedKbMouseState)

		val nonMotionL2 = maxOf(keyControllerState.l2State, _usbDualSenseControllerState.l2State, cachedKbMouseState.l2State)
		val nonMotionR2 = maxOf(keyControllerState.r2State, _usbDualSenseControllerState.r2State, cachedKbMouseState.r2State)
		dst.l2State = if(_usbDualSenseControllerState.l2State > 0U || cachedKbMouseState.l2State > 0U) {
			maxOf(motionControllerState.l2State, nonMotionL2)
		} else {
			GamepadAxisMapper.resolveMergedTrigger(
				analogValue = motionControllerState.l2State,
				keyValue = keyControllerState.l2State,
				deviceHasAnalogTrigger = activeDeviceHasAnalogL2
			)
		}
		dst.r2State = if(_usbDualSenseControllerState.r2State > 0U || cachedKbMouseState.r2State > 0U) {
			maxOf(motionControllerState.r2State, nonMotionR2)
		} else {
			GamepadAxisMapper.resolveMergedTrigger(
				analogValue = motionControllerState.r2State,
				keyValue = keyControllerState.r2State,
				deviceHasAnalogTrigger = activeDeviceHasAnalogR2
			)
		}

		mergeSourceIntoLocked(dst, _touchControllerState)
		mergeSourceIntoLocked(dst, multiTouchPadMapper.state)

		if(dpadTouchModeEnabled)
		{
			val packed = dpadTouchMapper.directionToPackedTouchPoint(dst.buttons)
			if(packed >= 0)
			{
				dst.startTouch((packed ushr 16).toUShort(), (packed and 0xFFFF).toUShort())
			}
		}
	}

	val controllerState: ControllerState get() = synchronized(stateLock) {
		ControllerState().also { mergeIntoLocked(it) }
	}

	private val emptyControllerState = ControllerState()
	private val sensorControllerState = ControllerState() // from Motion Sensors (6-axis IMU / gyro fallback)
	private val keyControllerState = ControllerState() // from KeyEvents
	private val motionControllerState = ControllerState() // from MotionEvents
	private var sensorThread: HandlerThread? = null
	private var activeSensorManager: SensorManager? = null
	private var _touchControllerState = emptyControllerState
	var touchControllerState: ControllerState
		get() = synchronized(stateLock) { _touchControllerState }
		set(value)
		{
			synchronized(stateLock) {
				_touchControllerState = value
			}
			controllerStateUpdated()
		}
	private var _usbDualSenseControllerState = emptyControllerState
	var usbDualSenseControllerState: ControllerState
		get() = synchronized(stateLock) { _usbDualSenseControllerState }
		set(value)
		{
			synchronized(stateLock) {
				_usbDualSenseControllerState = value
			}
			controllerStateUpdated()
		}

	private val swapCrossMoon: Boolean get() = preferences.swapCrossMoon

	private fun currentDisplayRotation(): Int {
		val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return Surface.ROTATION_0
		@Suppress("DEPRECATION")
		return windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_0
	}

	private val sensorEventListener = object: SensorEventListener {
		override fun onSensorChanged(event: SensorEvent)
		{
			val rotation = SixAxisMapper.effectiveRotation(cachedDisplayRotation, usingExternalGamepadSensor)
			synchronized(stateLock) {
				when(event.sensor.type)
				{
					Sensor.TYPE_ACCELEROMETER -> {
						SixAxisMapper.applyAccelerometerInto(
							sensorControllerState,
							event.values[0],
							event.values[1],
							event.values[2],
							rotation
						)
					}
					Sensor.TYPE_GYROSCOPE -> {
						SixAxisMapper.applyGyroscopeInto(
							sensorControllerState,
							event.values[0],
							event.values[1],
							event.values[2],
							rotation
						)
					}
					Sensor.TYPE_GAME_ROTATION_VECTOR,
					Sensor.TYPE_ROTATION_VECTOR -> {
						SensorManager.getQuaternionFromVector(quatScratch, event.values)
						sensorControllerState.orientX = if(rotation == Surface.ROTATION_90) -quatScratch[2] else quatScratch[2]
						sensorControllerState.orientY = quatScratch[3]
						sensorControllerState.orientZ = if(rotation == Surface.ROTATION_90) -quatScratch[1] else quatScratch[1]
						sensorControllerState.orientW = quatScratch[0]
					}
					else -> return
				}
			}
			val nowNs = SystemClock.elapsedRealtimeNanos()
			if(nowNs - lastImuFlushNs >= IMU_FLUSH_INTERVAL_NS)
			{
				sensorHandler?.removeCallbacks(imuFlushRunnable)
				imuPendingFlush = false
				lastImuFlushNs = nowNs
				controllerStateUpdated()
			}
			else if(!imuPendingFlush)
			{
				imuPendingFlush = true
				sensorHandler?.postDelayed(imuFlushRunnable, IMU_FLUSH_DELAY_MS)
			}
		}

		override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
	}

	private fun resolvePreferredSensorTarget(): Pair<SensorManager, Int> {
		if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			for(id in InputDevice.getDeviceIds()) {
				val dev = InputDevice.getDevice(id) ?: continue
				if(!GamepadDeviceClassifier.isPhysicalGamepad(dev)) continue
				val devMgr = dev.sensorManager
				if(devMgr.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null) {
					return devMgr to id
				}
			}
		}
		return (context.getSystemService(Context.SENSOR_SERVICE) as SensorManager) to -1
	}

	private fun registerMotionSensorsForTargetLocked(sensorManager: SensorManager, deviceId: Int, handler: Handler) {
		activeSensorManager = sensorManager
		activeSensorDeviceId = deviceId
		usingExternalGamepadSensor = deviceId != -1
		val samplingPeriodUs = 4000
		val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
			?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
		listOfNotNull(
			sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER),
			sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE),
			rotSensor
		).forEach {
			sensorManager.registerListener(sensorEventListener, it, samplingPeriodUs, handler)
		}
	}

	private fun resetImuStateLocked() {
		sensorControllerState.gyroX = 0f
		sensorControllerState.gyroY = 0f
		sensorControllerState.gyroZ = 0f
		sensorControllerState.accelX = 0f
		sensorControllerState.accelY = 1f
		sensorControllerState.accelZ = 0f
		sensorControllerState.orientX = 0f
		sensorControllerState.orientY = 0f
		sensorControllerState.orientZ = 0f
		sensorControllerState.orientW = 1f
	}

	fun refreshMotionSensors() {
		if(!preferences.motionEnabled || !isMotionResumed) return
		val handler = sensorHandler ?: return
		val (preferredManager, preferredId) = resolvePreferredSensorTarget()
		if(preferredId == activeSensorDeviceId && preferredManager === activeSensorManager) {
			return
		}
		activeSensorManager?.unregisterListener(sensorEventListener)
		synchronized(stateLock) {
			resetImuStateLocked()
		}
		registerMotionSensorsForTargetLocked(preferredManager, preferredId, handler)
		controllerStateUpdated()
	}

	private fun clearPhysicalAndTouchSourcesLocked() {
		keyControllerState.buttons = 0U
		keyControllerState.l2State = 0U
		keyControllerState.r2State = 0U
		motionControllerState.buttons = 0U
		motionControllerState.l2State = 0U
		motionControllerState.r2State = 0U
		motionControllerState.leftX = 0
		motionControllerState.leftY = 0
		motionControllerState.rightX = 0
		motionControllerState.rightY = 0
		keyboardMouseMapper.reset()
		cachedKbMouseState.buttons = 0U
		cachedKbMouseState.l2State = 0U
		cachedKbMouseState.r2State = 0U
		cachedKbMouseState.leftX = 0
		cachedKbMouseState.leftY = 0
		cachedKbMouseState.rightX = 0
		cachedKbMouseState.rightY = 0
		_touchControllerState = emptyControllerState
		multiTouchPadMapper.resetAll()
	}

	fun resetPhysicalGamepadState() {
		mainHandler.removeCallbacks(relativeTouchpadExpireRunnable)
		mainHandler.removeCallbacks(uncapturedClickPromoteRunnable)
		mainHandler.removeCallbacks(mouseDecayRunnable)
		uncapturedTapFilter.reset()
		comboMenuDetector.reset()
		activeControllerProfile = null
		activeDeviceHasAnalogL2 = false
		activeDeviceHasAnalogR2 = false
		synchronized(stateLock) {
			clearPhysicalAndTouchSourcesLocked()
		}
		controllerStateUpdated()
	}

	fun resetUsbControllerState() {
		usbDualSenseControllerState = emptyControllerState
	}

	fun resetAllInputStates() {
		mainHandler.removeCallbacks(relativeTouchpadExpireRunnable)
		mainHandler.removeCallbacks(uncapturedClickPromoteRunnable)
		mainHandler.removeCallbacks(mouseDecayRunnable)
		uncapturedTapFilter.reset()
		comboMenuDetector.reset()
		activeControllerProfile = null
		activeDeviceHasAnalogL2 = false
		activeDeviceHasAnalogR2 = false
		synchronized(stateLock) {
			clearPhysicalAndTouchSourcesLocked()
			_usbDualSenseControllerState = emptyControllerState
			resetImuStateLocked()
		}
		controllerStateUpdated()
	}

	private val motionLifecycleObserver = object: LifecycleObserver {
		@OnLifecycleEvent(Lifecycle.Event.ON_RESUME)
		fun onResume()
		{
			updateDisplayRotation()
			if(!preferences.motionEnabled) return
			isMotionResumed = true
			if(sensorThread == null)
			{
				val (sensorManager, deviceId) = resolvePreferredSensorTarget()
				val thread = HandlerThread("chiaki-imu").apply { start() }
				sensorThread = thread
				val handler = Handler(thread.looper)
				sensorHandler = handler
				lastImuFlushNs = 0L
				imuPendingFlush = false
				registerMotionSensorsForTargetLocked(sensorManager, deviceId, handler)
			}
		}

		@OnLifecycleEvent(Lifecycle.Event.ON_PAUSE)
		fun onPause()
		{
			isMotionResumed = false
			sensorHandler?.removeCallbacks(imuFlushRunnable)
			sensorHandler = null
			imuPendingFlush = false
			val sensorManager = activeSensorManager ?: (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)
			sensorManager?.unregisterListener(sensorEventListener)
			activeSensorManager = null
			activeSensorDeviceId = -1
			usingExternalGamepadSensor = false
			sensorThread?.quitSafely()
			sensorThread = null
			resetAllInputStates()
		}
	}

	fun observe(lifecycleOwner: LifecycleOwner)
	{
		lifecycleOwner.lifecycle.addObserver(motionLifecycleObserver)
	}

	private fun controllerStateUpdated()
	{
		val comboTriggered: Boolean
		synchronized(stateLock) {
			mergeIntoLocked(mergedControllerState)
			comboTriggered = comboMenuDetector.update(mergedControllerState.buttons, SystemClock.elapsedRealtime())
			controllerStateChangedCallback?.let { it(mergedControllerState) }
		}
		if(comboTriggered)
		{
			comboMenuTriggeredCallback?.invoke()
		}
	}

	fun isControllerTouchpadEvent(event: MotionEvent): Boolean =
		ControllerTouchpadHelper.isControllerTouchpadMotion(event)

	fun dispatchKeyEvent(event: KeyEvent): Boolean
	{
		if(event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP)
			return false

		event.device?.let { device ->
			if(GamepadDeviceClassifier.isPhysicalGamepad(device))
			{
				val info = resolveCachedInputInfo(device)
				activeControllerProfile = info.profile
				activeDeviceHasAnalogL2 = info.hasAnalogL2
				activeDeviceHasAnalogR2 = info.hasAnalogR2
			}
			else if(activeControllerProfile == null && device.vendorId != 0 && ControllerTouchpadHelper.isControllerTouchpadDevice(device))
			{
				activeControllerProfile = resolveCachedProfile(device)
			}
		}

		if(ControllerTouchpadHelper.isTouchpadClickKeyEvent(event))
		{
			synchronized(stateLock) {
				keyControllerState.buttons = when(event.action)
				{
					KeyEvent.ACTION_DOWN -> keyControllerState.buttons or ControllerState.BUTTON_TOUCHPAD
					KeyEvent.ACTION_UP -> keyControllerState.buttons and ControllerState.BUTTON_TOUCHPAD.inv()
					else -> keyControllerState.buttons
				}
			}
			controllerStateUpdated()
			return true
		}

		when(event.keyCode)
		{
			KeyEvent.KEYCODE_BUTTON_L2 -> {
				synchronized(stateLock) {
					keyControllerState.l2State = if(event.action == KeyEvent.ACTION_DOWN) UByte.MAX_VALUE else 0U
				}
				controllerStateUpdated()
				return true
			}
			KeyEvent.KEYCODE_BUTTON_R2 -> {
				synchronized(stateLock) {
					keyControllerState.r2State = if(event.action == KeyEvent.ACTION_DOWN) UByte.MAX_VALUE else 0U
				}
				controllerStateUpdated()
				return true
			}
		}

		val isGamepadEvent = (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
			(event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
			GamepadDeviceClassifier.isPhysicalGamepad(event.device)

		val faceMask = GamepadFaceButtonMapper.resolveFaceButtonMask(
			keyCode = event.keyCode,
			swapCrossMoonPreference = swapCrossMoon,
			profile = activeControllerProfile
		)
		val buttonMask: UInt = if(faceMask != 0U) {
			faceMask
		} else {
			when(event.keyCode)
			{
				KeyEvent.KEYCODE_BUTTON_L1 -> ControllerState.BUTTON_L1
				KeyEvent.KEYCODE_BUTTON_R1 -> ControllerState.BUTTON_R1
				KeyEvent.KEYCODE_BUTTON_THUMBL -> ControllerState.BUTTON_L3
				KeyEvent.KEYCODE_BUTTON_THUMBR -> ControllerState.BUTTON_R3
				KeyEvent.KEYCODE_BUTTON_SELECT -> ControllerState.BUTTON_SHARE
				KeyEvent.KEYCODE_BUTTON_START -> ControllerState.BUTTON_OPTIONS
				KeyEvent.KEYCODE_BUTTON_C -> ControllerState.BUTTON_PS
				KeyEvent.KEYCODE_BUTTON_MODE -> ControllerState.BUTTON_PS
				KeyEvent.KEYCODE_DPAD_UP -> if(isGamepadEvent) ControllerState.BUTTON_DPAD_UP else 0U
				KeyEvent.KEYCODE_DPAD_DOWN -> if(isGamepadEvent) ControllerState.BUTTON_DPAD_DOWN else 0U
				KeyEvent.KEYCODE_DPAD_LEFT -> if(isGamepadEvent) ControllerState.BUTTON_DPAD_LEFT else 0U
				KeyEvent.KEYCODE_DPAD_RIGHT -> if(isGamepadEvent) ControllerState.BUTTON_DPAD_RIGHT else 0U
				else -> 0U
			}
		}

		if(buttonMask == 0U)
		{
			if(keyboardMouseMapper.onKey(event.keyCode, event.action == KeyEvent.ACTION_DOWN))
			{
				synchronized(stateLock) {
					keyboardMouseMapper.buildControllerStateInto(cachedKbMouseState)
				}
				controllerStateUpdated()
				return true
			}
			return false
		}

		synchronized(stateLock) {
			keyControllerState.buttons = keyControllerState.buttons.run {
				when(event.action)
				{
					KeyEvent.ACTION_DOWN -> this or buttonMask
					KeyEvent.ACTION_UP -> this and buttonMask.inv()
					else -> this
				}
			}
		}

		controllerStateUpdated()
		return true
	}

	private fun resolveTouchpadAxisBounds(
		event: MotionEvent,
		fallbackWidth: Float,
		fallbackHeight: Float
	): FloatArray
	{
		val dev = event.device
		val isRawTouchpadSource = (event.source and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
		if(isRawTouchpadSource && dev != null)
		{
			val rangeX = dev.getMotionRange(MotionEvent.AXIS_X, event.source)
				?: dev.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_TOUCHPAD)
				?: dev.getMotionRange(MotionEvent.AXIS_X)
			val rangeY = dev.getMotionRange(MotionEvent.AXIS_Y, event.source)
				?: dev.getMotionRange(MotionEvent.AXIS_Y, InputDevice.SOURCE_TOUCHPAD)
				?: dev.getMotionRange(MotionEvent.AXIS_Y)
			if(rangeX != null && rangeY != null && rangeX.max > rangeX.min && rangeY.max > rangeY.min)
			{
				return floatArrayOf(rangeX.min, rangeX.max, rangeY.min, rangeY.max)
			}
		}
		if(!isRawTouchpadSource && fallbackWidth > 0f && fallbackHeight > 0f)
		{
			return floatArrayOf(0f, fallbackWidth, 0f, fallbackHeight)
		}
		val rangeX = dev?.getMotionRange(MotionEvent.AXIS_X, event.source) ?: dev?.getMotionRange(MotionEvent.AXIS_X)
		val rangeY = dev?.getMotionRange(MotionEvent.AXIS_Y, event.source) ?: dev?.getMotionRange(MotionEvent.AXIS_Y)
		if(rangeX != null && rangeY != null && rangeX.max > rangeX.min && rangeY.max > rangeY.min)
		{
			return floatArrayOf(rangeX.min, rangeX.max, rangeY.min, rangeY.max)
		}
		val defaultMaxX = if(fallbackWidth > 0f && !isRawTouchpadSource) fallbackWidth else multiTouchPadMapper.touchpadWidth.toFloat()
		val defaultMaxY = if(fallbackHeight > 0f && !isRawTouchpadSource) fallbackHeight else multiTouchPadMapper.touchpadHeight.toFloat()
		return floatArrayOf(0f, defaultMaxX, 0f, defaultMaxY)
	}

	fun onControllerTouchpadEvent(
		event: MotionEvent,
		fallbackWidth: Float = 0f,
		fallbackHeight: Float = 0f
	): Boolean
	{
		event.device?.let { device ->
			if(activeControllerProfile == null && device.vendorId != 0)
			{
				activeControllerProfile = resolveCachedProfile(device)
			}
		}

		val isRawTouchpad = (event.source and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
		val rawButtonPressed = ControllerTouchpadHelper.resolveTouchpadButtonState(
			actionMasked = event.actionMasked,
			actionButton = event.actionButton,
			buttonState = event.buttonState,
			currentPressed = if(isRawTouchpad) multiTouchPadMapper.buttonPressed else (uncapturedTapFilter.isPressed || uncapturedTapFilter.isPending)
		)
		val nowMs = SystemClock.elapsedRealtime()
		var stateChanged = false
		synchronized(stateLock) {
			if(isRawTouchpad)
			{
				mainHandler.removeCallbacks(uncapturedClickPromoteRunnable)
				uncapturedTapFilter.reset()
				stateChanged = multiTouchPadMapper.setButtonPressed(rawButtonPressed)
			}
			else
			{
				if(event.actionMasked == MotionEvent.ACTION_CANCEL)
				{
					mainHandler.removeCallbacks(uncapturedClickPromoteRunnable)
					uncapturedTapFilter.reset()
					if(multiTouchPadMapper.setButtonPressed(false)) stateChanged = true
				}
				else if(rawButtonPressed)
				{
					if(!uncapturedTapFilter.isPressed)
					{
						val wasPending = uncapturedTapFilter.isPending
						uncapturedTapFilter.onPrimaryDown(nowMs)
						if(uncapturedTapFilter.evaluateHold(nowMs))
						{
							if(multiTouchPadMapper.setButtonPressed(true)) stateChanged = true
						}
						else if(!wasPending)
						{
							mainHandler.postDelayed(uncapturedClickPromoteRunnable, UNCAPTURED_CLICK_HOLD_MS)
						}
					}
					else if(multiTouchPadMapper.setButtonPressed(true))
					{
						stateChanged = true
					}
				}
				else
				{
					mainHandler.removeCallbacks(uncapturedClickPromoteRunnable)
					if(uncapturedTapFilter.onPrimaryUp())
					{
						if(multiTouchPadMapper.setButtonPressed(false)) stateChanged = true
					}
				}
			}
		}

		val isRelativeMouseMode =
			!isRawTouchpad &&
			(event.source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE

		if(isRelativeMouseMode)
		{
			if(event.actionMasked == MotionEvent.ACTION_CANCEL)
			{
				mainHandler.removeCallbacks(relativeTouchpadExpireRunnable)
				mainHandler.removeCallbacks(uncapturedClickPromoteRunnable)
				uncapturedTapFilter.reset()
				synchronized(stateLock) {
					multiTouchPadMapper.resetAll()
				}
				controllerStateUpdated()
				return true
			}
			val relX = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X).takeIf { it != 0f } ?: event.x
			val relY = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y).takeIf { it != 0f } ?: event.y
			if(relX != 0f || relY != 0f)
			{
				val moved = synchronized(stateLock) {
					multiTouchPadMapper.onRelativeSwipeDelta(relX, relY, nowMs)
				}
				if(moved)
				{
					stateChanged = true
					mainHandler.removeCallbacks(relativeTouchpadExpireRunnable)
					mainHandler.postDelayed(relativeTouchpadExpireRunnable, RELATIVE_TOUCHPAD_IDLE_MS)
				}
			}
			if(stateChanged)
			{
				logTouchpadStateIfDebug(event, isRawTouchpad)
				controllerStateUpdated()
			}
			return stateChanged ||
				event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS ||
				event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE ||
				event.actionMasked == MotionEvent.ACTION_MOVE
		}

		val bounds = resolveTouchpadAxisBounds(event, fallbackWidth, fallbackHeight)
		val minX = bounds[0]
		val maxX = bounds[1]
		val minY = bounds[2]
		val maxY = bounds[3]

		var unhandledAction = false
		synchronized(stateLock) {
			when(event.actionMasked)
			{
				MotionEvent.ACTION_HOVER_ENTER,
				MotionEvent.ACTION_HOVER_MOVE -> {
					if(!isRawTouchpad)
					{
						val spanX = (maxX - minX).takeIf { it > 0f } ?: multiTouchPadMapper.touchpadWidth.toFloat()
						val spanY = (maxY - minY).takeIf { it > 0f } ?: multiTouchPadMapper.touchpadHeight.toFloat()
						if(multiTouchPadMapper.onHoverTouchPoint(event.x - minX, event.y - minY, spanX, spanY, nowMs))
						{
							stateChanged = true
							mainHandler.removeCallbacks(relativeTouchpadExpireRunnable)
							mainHandler.postDelayed(relativeTouchpadExpireRunnable, RELATIVE_TOUCHPAD_IDLE_MS)
						}
					}
				}
				MotionEvent.ACTION_HOVER_EXIT -> {
					if(!isRawTouchpad && multiTouchPadMapper.endHoverTouch())
					{
						stateChanged = true
					}
				}
				MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
					multiTouchPadMapper.endHoverTouch()
					val idx = event.actionIndex
					multiTouchPadMapper.onAxisRangePointerDown(
						event.getPointerId(idx),
						event.getX(idx),
						event.getY(idx),
						minX, maxX, minY, maxY
					)
					stateChanged = true
				}
				MotionEvent.ACTION_MOVE -> {
					for(i in 0 until event.pointerCount)
					{
						if(multiTouchPadMapper.onAxisRangePointerMove(
								event.getPointerId(i),
								event.getX(i),
								event.getY(i),
								minX, maxX, minY, maxY,
								startIfAbsent = isRawTouchpad
							)
						)
						{
							stateChanged = true
						}
					}
				}
				MotionEvent.ACTION_POINTER_UP -> {
					val idx = event.actionIndex
					multiTouchPadMapper.onPointerUp(event.getPointerId(idx))
					stateChanged = true
				}
				MotionEvent.ACTION_UP -> {
					multiTouchPadMapper.clearAll()
					stateChanged = true
				}
				MotionEvent.ACTION_CANCEL -> {
					multiTouchPadMapper.resetAll()
					stateChanged = true
				}
				MotionEvent.ACTION_BUTTON_PRESS,
				MotionEvent.ACTION_BUTTON_RELEASE -> {
					if(isRawTouchpad && event.pointerCount > 0)
					{
						for(i in 0 until event.pointerCount)
						{
							if(multiTouchPadMapper.onAxisRangePointerMove(
									event.getPointerId(i),
									event.getX(i),
									event.getY(i),
									minX, maxX, minY, maxY,
									startIfAbsent = false
								)
							)
							{
								stateChanged = true
							}
						}
					}
				}
				else -> {
					if(!stateChanged) unhandledAction = true
				}
			}
		}
		if(unhandledAction) return false

		if(stateChanged)
		{
			logTouchpadStateIfDebug(event, isRawTouchpad)
			controllerStateUpdated()
		}
		return true
	}

	private fun logTouchpadStateIfDebug(event: MotionEvent, isRawTouchpad: Boolean)
	{
		if(!BuildConfig.DEBUG) return
		if(event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) return
		val t0 = multiTouchPadMapper.state.touches[0]
		val t1 = multiTouchPadMapper.state.touches[1]
		Log.d(
			"ChiakiTouchpad",
			"src=0x${event.source.toString(16)} act=${event.actionMasked} actBtn=${event.actionButton} btnState=0x${event.buttonState.toString(16)} raw=$isRawTouchpad pressed=${multiTouchPadMapper.buttonPressed} t0=(${t0.id}:${t0.x},${t0.y}) t1=(${t1.id}:${t1.x},${t1.y})"
		)
	}

	fun onGenericMotionEvent(
		event: MotionEvent,
		fallbackWidth: Float = 0f,
		fallbackHeight: Float = 0f
	): Boolean
	{
		if(ControllerTouchpadHelper.isControllerTouchpadMotion(event))
		{
			return onControllerTouchpadEvent(event, fallbackWidth, fallbackHeight)
		}

		val isMouseSource =
			(event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
			(event.source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
		if(isMouseSource)
		{
			var handled = false
			if(event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS ||
				event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE ||
				event.actionMasked == MotionEvent.ACTION_MOVE ||
				event.actionMasked == MotionEvent.ACTION_HOVER_MOVE
			)
			{
				val bs = event.buttonState
				keyboardMouseMapper.onMouseButton(
					left = (bs and MotionEvent.BUTTON_PRIMARY) != 0,
					right = (bs and MotionEvent.BUTTON_SECONDARY) != 0,
					middle = (bs and MotionEvent.BUTTON_TERTIARY) != 0
				)
				if(event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS ||
					event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE
				)
				{
					handled = true
				}
			}
			val isRelSource = (event.source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
			val dx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X).takeIf { it != 0f }
				?: if(isRelSource) event.x else 0f
			val dy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y).takeIf { it != 0f }
				?: if(isRelSource) event.y else 0f
			var mouseMoved = false
			if(dx != 0f || dy != 0f)
			{
				keyboardMouseMapper.onMouseMove(dx, dy)
				handled = true
				mouseMoved = true
			}
			if(handled)
			{
				synchronized(stateLock) {
					keyboardMouseMapper.buildControllerStateInto(cachedKbMouseState)
				}
				controllerStateUpdated()
				if(mouseMoved)
				{
					mainHandler.removeCallbacks(mouseDecayRunnable)
					mainHandler.postDelayed(mouseDecayRunnable, MOUSE_DECAY_DELAY_MS)
				}
				return true
			}
		}

		if(event.source and InputDevice.SOURCE_CLASS_JOYSTICK != InputDevice.SOURCE_CLASS_JOYSTICK)
			return false

		val inputInfo = event.device?.let { device ->
			resolveCachedInputInfo(device).also {
				activeControllerProfile = it.profile
				activeDeviceHasAnalogL2 = it.hasAnalogL2
				activeDeviceHasAnalogR2 = it.hasAnalogR2
			}
		}
		val stickDeadzone = inputInfo?.stickFlat ?: 0.0f
		val useRxRy = inputInfo?.useRxRyForRightStick == true
		val rawRightX = if(useRxRy) event.getAxisValue(MotionEvent.AXIS_RX) else event.getAxisValue(MotionEvent.AXIS_Z)
		val rawRightY = if(useRxRy) event.getAxisValue(MotionEvent.AXIS_RY) else event.getAxisValue(MotionEvent.AXIS_RZ)

		synchronized(stateLock) {
			motionControllerState.leftX = GamepadAxisMapper.normalizeSignedAxis(event.getAxisValue(MotionEvent.AXIS_X), stickDeadzone)
			motionControllerState.leftY = GamepadAxisMapper.normalizeSignedAxis(event.getAxisValue(MotionEvent.AXIS_Y), stickDeadzone)
			motionControllerState.rightX = GamepadAxisMapper.normalizeSignedAxis(rawRightX, stickDeadzone)
			motionControllerState.rightY = GamepadAxisMapper.normalizeSignedAxis(rawRightY, stickDeadzone)
			motionControllerState.l2State = GamepadAxisMapper.resolveTriggerValue(
				event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
				event.getAxisValue(MotionEvent.AXIS_BRAKE)
			)
			motionControllerState.r2State = GamepadAxisMapper.resolveTriggerValue(
				event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
				event.getAxisValue(MotionEvent.AXIS_GAS)
			)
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
		}
		controllerStateUpdated()
		return true
	}

	fun onMultiTouchPadEvent(event: MotionEvent, viewWidth: Float, viewHeight: Float): Boolean
	{
		var handled = true
		synchronized(stateLock) {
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
				else -> handled = false
			}
		}
		if(!handled) return false
		controllerStateUpdated()
		return true
	}
}
