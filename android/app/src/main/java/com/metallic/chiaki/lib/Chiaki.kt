package com.metallic.chiaki.lib

import android.os.Parcelable
import android.util.Log
import android.view.Surface
import kotlinx.parcelize.Parcelize
import java.lang.Exception
import java.net.InetSocketAddress
import kotlin.math.abs

enum class Target(val value: Int)
{
	PS4_UNKNOWN(0),
	PS4_8(800),
	PS4_9(900),
	PS4_10(1000),
	PS5_UNKNOWN(1000000),
	PS5_1(1000100);

	companion object
	{
		@JvmStatic
		fun fromValue(value: Int) = values().firstOrNull { it.value == value } ?: PS4_10
	}

	val isPS5 get() = value >= PS5_UNKNOWN.value
}

enum class VideoResolutionPreset(val value: Int)
{
	RES_360P(1),
	RES_540P(2),
	RES_720P(3),
	RES_1080P(4)
}

enum class VideoFPSPreset(val value: Int)
{
	FPS_30(30),
	FPS_60(60)
}

enum class Codec(val value: Int)
{
	CODEC_H264(0),
	CODEC_H265(1),
	CODEC_H265_HDR(2)
}

enum class HolepunchConsoleType(val value: Int)
{
	PS4(0),
	PS5(1);

	companion object
	{
		fun fromValue(value: Int) = if(value == 1) PS5 else PS4
	}
}

enum class HolepunchPortType(val value: Int)
{
	CTRL(0),
	DATA(1)
}

@Parcelize
data class ConnectVideoProfile(
	val width: Int,
	val height: Int,
	val maxFPS: Int,
	val bitrate: Int,
	val codec: Codec
): Parcelable
{
	companion object
	{
		fun preset(resolutionPreset: VideoResolutionPreset, fpsPreset: VideoFPSPreset, codec: Codec)
				= ChiakiNative.videoProfilePreset(resolutionPreset.value, fpsPreset.value, codec)
	}
}

@Parcelize
data class ConnectInfo(
	val ps5: Boolean,
	val host: String,
	val registKey: ByteArray,
	val morning: ByteArray,
	val videoProfile: ConnectVideoProfile,
	val videoProfileAutoDowngrade: Boolean = true,
	val enableKeyboard: Boolean = true,
	val enableDualsense: Boolean = true,
	val autoRegist: Boolean = false,
	val holepunchSessionPtr: Long = 0L,
	val psnAccountId: ByteArray? = null,
	val packetLossMax: Double = 0.05,
	val enableIdrOnFecFailure: Boolean = true
): Parcelable

private class ChiakiNative
{
	data class CreateResult(var errorCode: Int, var ptr: Long)
	companion object
	{
		init
		{
			System.loadLibrary("chiaki-jni")
		}
		@JvmStatic external fun errorCodeToString(value: Int): String
		@JvmStatic external fun quitReasonToString(value: Int): String
		@JvmStatic external fun quitReasonIsError(value: Int): Boolean
		@JvmStatic external fun videoProfilePreset(resolutionPreset: Int, fpsPreset: Int, codec: Codec): ConnectVideoProfile
		@JvmStatic external fun sessionCreate(result: CreateResult, connectInfo: ConnectInfo, logFile: String?, logVerbose: Boolean, javaSession: Session)
		@JvmStatic external fun sessionFree(ptr: Long)
		@JvmStatic external fun sessionStart(ptr: Long): Int
		@JvmStatic external fun sessionStop(ptr: Long): Int
		@JvmStatic external fun sessionJoin(ptr: Long): Int
		@JvmStatic external fun sessionSetSurface(ptr: Long, surface: Surface?)
		@JvmStatic external fun sessionSetControllerState(ptr: Long, controllerState: ControllerState)
		@JvmStatic external fun sessionSetControllerStateFast(
			ptr: Long,
			buttons: Int,
			l2State: Byte,
			r2State: Byte,
			leftX: Short,
			leftY: Short,
			rightX: Short,
			rightY: Short,
			t0x: Int,
			t0y: Int,
			t0id: Byte,
			t1x: Int,
			t1y: Int,
			t1id: Byte,
			gyroX: Float,
			gyroY: Float,
			gyroZ: Float,
			accelX: Float,
			accelY: Float,
			accelZ: Float,
			orientX: Float,
			orientY: Float,
			orientZ: Float,
			orientW: Float
		)
		@JvmStatic external fun sessionSetLoginPin(ptr: Long, pin: String)
		@JvmStatic external fun discoveryServiceCreate(result: CreateResult, options: DiscoveryServiceOptions, javaService: DiscoveryService)
		@JvmStatic external fun discoveryServiceFree(ptr: Long)
		@JvmStatic external fun discoveryServiceWakeup(ptr: Long, host: String, userCredential: Long, ps5: Boolean): Int
		@JvmStatic external fun registStart(result: CreateResult, registInfo: RegistInfo, javaLog: ChiakiLog, javaRegist: Regist)
		@JvmStatic external fun registStop(ptr: Long)
		@JvmStatic external fun registFree(ptr: Long)

		// Extended Session controls (primitive types for R8 safety)
		@JvmStatic external fun sessionRequestIdr(ptr: Long): Int
		@JvmStatic external fun sessionGotoBed(ptr: Long): Int
		@JvmStatic external fun sessionGoHome(ptr: Long): Int
		@JvmStatic external fun sessionToggleMicrophone(ptr: Long, muted: Boolean): Int
		@JvmStatic external fun sessionConnectMicrophone(ptr: Long): Int
		@JvmStatic external fun sessionKeyboardSetText(ptr: Long, text: String): Int
		@JvmStatic external fun sessionKeyboardAccept(ptr: Long): Int
		@JvmStatic external fun sessionKeyboardReject(ptr: Long): Int
		@JvmStatic external fun sessionGetStats(ptr: Long, outStats: LongArray): Boolean
		@JvmStatic external fun sessionGetDiagnosticsJson(ptr: Long): String?
		@JvmStatic external fun nativeSetRuntimeKnobs(
			reorderTimeoutUs: Int,
			fecEarlyFlush: Boolean,
			audioPrefillFrames: Int,
			lowLatencyMode: Int,
			audioBackend: Int,
			oboeSharingMode: Int,
			recvmmsgEnabled: Boolean
		)
		@JvmStatic external fun nativeRunVideoSelftest(surface: Surface, hevc: Boolean): String?
		@JvmStatic external fun nativeRunAudioSelftest(): String?
		@JvmStatic external fun sessionSetHapticsEnabled(ptr: Long, enabled: Boolean)
		@JvmStatic external fun sessionSetDisplaySinkEnabled(ptr: Long, enabled: Boolean)

		// Microphone / ChiakiAudioSender (primitive types)
		@JvmStatic external fun audioSenderCreate(sessionPtr: Long): Long
		@JvmStatic external fun audioSenderFree(ptr: Long)
		@JvmStatic external fun audioSenderPushOpus(ptr: Long, opusData: ByteArray, size: Int)

		// Holepunch / Remote Play over Internet (primitive types)
		@JvmStatic external fun holepunchGenerateClientDeviceUid(): String?
		@JvmStatic external fun holepunchListDevices(oauth2Token: String, consoleType: Int): Array<String>?
		@JvmStatic external fun holepunchSessionInit(oauth2Token: String): Long
		@JvmStatic external fun holepunchSessionFini(ptr: Long)
		@JvmStatic external fun holepunchSessionCreate(ptr: Long): Int
		@JvmStatic external fun holepunchSessionStart(ptr: Long, consoleUid: ByteArray, consoleType: Int): Int
		@JvmStatic external fun holepunchSessionCreateOffer(ptr: Long): Int
		@JvmStatic external fun holepunchSessionPunchHole(ptr: Long, portType: Int): Int
		@JvmStatic external fun holepunchSessionCancel(ptr: Long, stopThread: Boolean)
		@JvmStatic external fun holepunchSessionUpnpDiscover(ptr: Long): Int
		@JvmStatic external fun holepunchSessionConfigurePortGuessing(ptr: Long, force: Boolean, ports: Int, socks: Int, wsFqdnOverride: String?)
		@JvmStatic external fun holepunchSessionGetStunAllocation(ptr: Long, outResult: IntArray): Boolean
		@JvmStatic external fun holepunchSessionGetSelectedAddr(ptr: Long): String?

		// Orientation / Motion Sensor Tracker (primitive types)
		@JvmStatic external fun orientationTrackerCreate(): Long
		@JvmStatic external fun orientationTrackerFree(ptr: Long)
		@JvmStatic external fun orientationTrackerUpdate(ptr: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float, timestampUs: Int, outQuat: FloatArray)
		@JvmStatic external fun orientationTrackerSetAccelZero(ptr: Long, active: Boolean, ax: Float, ay: Float, az: Float, realAccel: Boolean)
	}
}

class ErrorCode(val value: Int)
{
	override fun toString() = ChiakiNative.errorCodeToString(value)
	var isSuccess = value == 0
}

class ChiakiLog(val levelMask: Int, val callback: (level: Int, text: String) -> Unit)
{
	companion object
	{
		fun formatLog(level: Int, text: String) =
			"[${when(level)
				{
					Level.DEBUG.value -> "D"
					Level.VERBOSE.value -> "V"
					Level.INFO.value -> "I"
					Level.WARNING.value -> "W"
					Level.ERROR.value -> "E"
					else -> "?"
				}
			}] $text"
	}

	enum class Level(val value: Int)
	{
		DEBUG(1 shl 4),
		VERBOSE(1 shl 3),
		INFO(1 shl 2),
		WARNING(1 shl 1),
		ERROR(1 shl 0),
		ALL(0.inv())
	}

	private fun log(level: Int, text: String)
	{
		callback(level, text)
	}

	fun d(text: String) = log(Level.DEBUG.value, text)
	fun v(text: String) = log(Level.VERBOSE.value, text)
	fun i(text: String) = log(Level.INFO.value, text)
	fun w(text: String) = log(Level.WARNING.value, text)
	fun e(text: String) = log(Level.ERROR.value, text)
}

private fun maxAbs(a: Short, b: Short) = if(abs(a.toInt()) > abs(b.toInt())) a else b

private val CONTROLLER_TOUCHES_MAX = 2 // must be the same as CHIAKI_CONTROLLER_TOUCHES_MAX

data class ControllerTouch(
	var x: UShort = 0U,
	var y: UShort = 0U,
	var id: Byte = -1 // -1 = up
)

data class ControllerState constructor(
	var buttons: UInt = 0U,
	var l2State: UByte = 0U,
	var r2State: UByte = 0U,
	var leftX: Short = 0,
	var leftY: Short = 0,
	var rightX: Short = 0,
	var rightY: Short = 0,
	private var touchIdNext: UByte = 0U,
	var touches: Array<ControllerTouch> = arrayOf(ControllerTouch(), ControllerTouch()),
	var gyroX: Float = 0.0f,
	var gyroY: Float = 0.0f,
	var gyroZ: Float = 0.0f,
	var accelX: Float = 0.0f,
	var accelY: Float = 1.0f,
	var accelZ: Float = 0.0f,
	var orientX: Float = 0.0f,
	var orientY: Float = 0.0f,
	var orientZ: Float = 0.0f,
	var orientW: Float = 1.0f
){
	companion object
	{
		val BUTTON_CROSS 		= (1 shl 0).toUInt()
		val BUTTON_MOON 		= (1 shl 1).toUInt()
		val BUTTON_BOX 			= (1 shl 2).toUInt()
		val BUTTON_PYRAMID 		= (1 shl 3).toUInt()
		val BUTTON_DPAD_LEFT 	= (1 shl 4).toUInt()
		val BUTTON_DPAD_RIGHT	= (1 shl 5).toUInt()
		val BUTTON_DPAD_UP 		= (1 shl 6).toUInt()
		val BUTTON_DPAD_DOWN 	= (1 shl 7).toUInt()
		val BUTTON_L1 			= (1 shl 8).toUInt()
		val BUTTON_R1 			= (1 shl 9).toUInt()
		val BUTTON_L3			= (1 shl 10).toUInt()
		val BUTTON_R3			= (1 shl 11).toUInt()
		val BUTTON_OPTIONS		= (1 shl 12).toUInt()
		val BUTTON_SHARE 		= (1 shl 13).toUInt()
		val BUTTON_TOUCHPAD		= (1 shl 14).toUInt()
		val BUTTON_PS			= (1 shl 15).toUInt()
		val TOUCHPAD_WIDTH: UShort = 1920U
		val TOUCHPAD_HEIGHT: UShort = 942U
	}

	infix fun or(o: ControllerState) = ControllerState(
		buttons = buttons or o.buttons,
		l2State = maxOf(l2State, o.l2State),
		r2State = maxOf(r2State, o.r2State),
		leftX = maxAbs(leftX, o.leftX),
		leftY = maxAbs(leftY, o.leftY),
		rightX = maxAbs(rightX, o.rightX),
		rightY = maxAbs(rightY, o.rightY),
		touches = touches.zip(o.touches) { a, b -> if(a.id >= 0) a else b }.toTypedArray(),
		gyroX = gyroX,
		gyroY = gyroY,
		gyroZ = gyroZ,
		accelX = accelX,
		accelY = accelY,
		accelZ = accelZ,
		orientX = orientX,
		orientY = orientY,
		orientZ = orientZ,
		orientW = orientW
	)

	override fun equals(other: Any?): Boolean
	{
		if(this === other) return true
		if(javaClass != other?.javaClass) return false

		other as ControllerState

		if(buttons != other.buttons) return false
		if(l2State != other.l2State) return false
		if(r2State != other.r2State) return false
		if(leftX != other.leftX) return false
		if(leftY != other.leftY) return false
		if(rightX != other.rightX) return false
		if(rightY != other.rightY) return false
		if(touchIdNext != other.touchIdNext) return false
		if(!touches.contentEquals(other.touches)) return false
		if(gyroX != other.gyroX) return false
		if(gyroY != other.gyroY) return false
		if(gyroZ != other.gyroZ) return false
		if(accelX != other.accelX) return false
		if(accelY != other.accelY) return false
		if(accelZ != other.accelZ) return false
		if(orientX != other.orientX) return false
		if(orientY != other.orientY) return false
		if(orientZ != other.orientZ) return false
		if(orientW != other.orientW) return false

		return true
	}

	override fun hashCode(): Int
	{
		var result = buttons.hashCode()
		result = 31 * result + l2State.hashCode()
		result = 31 * result + r2State.hashCode()
		result = 31 * result + leftX
		result = 31 * result + leftY
		result = 31 * result + rightX
		result = 31 * result + rightY
		result = 31 * result + touchIdNext.hashCode()
		result = 31 * result + touches.contentHashCode()
		result = 31 * result + gyroX.hashCode()
		result = 31 * result + gyroY.hashCode()
		result = 31 * result + gyroZ.hashCode()
		result = 31 * result + accelX.hashCode()
		result = 31 * result + accelY.hashCode()
		result = 31 * result + accelZ.hashCode()
		result = 31 * result + orientX.hashCode()
		result = 31 * result + orientY.hashCode()
		result = 31 * result + orientZ.hashCode()
		result = 31 * result + orientW.hashCode()
		return result
	}

	fun startTouch(x: UShort, y: UShort): UByte? =
		touches
			.find { it.id < 0 }
			?.also {
				it.id = touchIdNext.toByte()
				it.x = x
				it.y = y
				touchIdNext = ((touchIdNext + 1U) and 0x7fU).toUByte()
			}?.id?.toUByte()

	fun stopTouch(id: UByte)
	{
		touches.find {
			it.id >= 0 && it.id == id.toByte()
		}?.let {
			it.id = -1
		}
	}

	fun setTouchPos(id: UByte, x: UShort, y: UShort): Boolean
		= touches.find {
			it.id >= 0 && it.id == id.toByte()
		}?.let {
			val r = it.x != x || it.y != y
			it.x = x
			it.y = y
			r
		} ?: false
}

class QuitReason(val value: Int)
{
	override fun toString() = ChiakiNative.quitReasonToString(value)

	val isError = ChiakiNative.quitReasonIsError(value)
}

data class SessionStats(
	val mtuIn: Long,
	val mtuOut: Long,
	val rttUs: Long,
	val packetsReceived: Long,
	val packetsLost: Long,
	val targetValue: Int,
	val completedFps: Double = -1.0,
	val completedBitrateMbps: Double = -1.0,
	val framesLostTotal: Long = 0L,
	val videoDecodedFrames: Long = 0L,
	val audioXruns: Long = 0L,
	val firstFrameLatencyMs: Double = 0.0,
	val frameDecodeMs: Double = 0.0,
	val effectiveContentFps: Double = -1.0,
	val lowCadenceMs: Long = 0L,
	val videoStatsValid: Boolean = false,
	val targetBitrateMbps: Double = -1.0,
	val decoderDroppedFrames: Long = 0L,
	val inputSubmitMs: Double = -1.0,
	val decoderDroppedQueue: Long = 0L,
	val decoderDroppedOutput: Long = 0L,
	val audioReopenCount: Long = 0L
)

object ChiakiRuntimeNative {
	fun setRuntimeKnobs(
		reorderTimeoutUs: Int,
		fecEarlyFlush: Boolean,
		audioPrefillFrames: Int,
		lowLatencyMode: Int,
		audioBackend: Int,
		oboeSharingMode: Int,
		recvmmsgEnabled: Boolean
	) = ChiakiNative.nativeSetRuntimeKnobs(
		reorderTimeoutUs,
		fecEarlyFlush,
		audioPrefillFrames,
		lowLatencyMode,
		audioBackend,
		oboeSharingMode,
		recvmmsgEnabled
	)

	fun getDiagnosticsJson(sessionPtr: Long = 0L): String? =
		ChiakiNative.sessionGetDiagnosticsJson(sessionPtr)

	fun runVideoSelftest(surface: Surface, hevc: Boolean): String? =
		ChiakiNative.nativeRunVideoSelftest(surface, hevc)

	fun runAudioSelftest(): String? =
		ChiakiNative.nativeRunAudioSelftest()
}

sealed class Event
object ConnectedEvent: Event()
data class LoginPinRequestEvent(val pinIncorrect: Boolean): Event()
data class QuitEvent(val reason: QuitReason, val reasonString: String?): Event()
data class RumbleEvent(val left: UByte, val right: UByte): Event()
object KeyboardOpenEvent: Event()
data class KeyboardTextChangeEvent(val text: String?): Event()
object KeyboardRemoteCloseEvent: Event()
data class TriggerEffectsEvent(val typeLeft: Int, val typeRight: Int, val left: ByteArray, val right: ByteArray): Event()
object MotionResetEvent: Event()
data class LedColorEvent(val r: Int, val g: Int, val b: Int): Event()
data class PlayerIndexEvent(val index: Int): Event()
data class HapticIntensityEvent(val intensity: Int): Event()
data class TriggerIntensityEvent(val intensity: Int): Event()
data class VideoFecFailureEvent(val frameIndex: Int, val idrRequestSent: Boolean): Event()
data class NicknameReceivedEvent(val nickname: String): Event()
data class HolepunchEvent(val finished: Boolean): Event()
data class CantDisplayEvent(val cantDisplay: Boolean): Event()
data class HapticsHeaderEvent(val channels: Int, val bits: Int, val rate: Int, val frameSize: Int): Event()
data class HapticsFrameEvent(val data: ByteArray): Event()

class CreateError(val errorCode: ErrorCode): Exception("Failed to create a native object: $errorCode")

class Session(connectInfo: ConnectInfo, logFile: String?, logVerbose: Boolean)
{
	interface EventCallback
	{
		fun sessionEvent(event: Event)
	}

	private var nativePtr: Long
	private val statsBuffer = LongArray(22)
	var eventCallback: ((event: Event) -> Unit)? = null

	init
	{
		val result = ChiakiNative.CreateResult(0, 0)
		ChiakiNative.sessionCreate(result, connectInfo, logFile, logVerbose, this)
		val errorCode = ErrorCode(result.errorCode)
		if(!errorCode.isSuccess)
			throw CreateError(errorCode)
		nativePtr = result.ptr
	}

	fun start() = ErrorCode(ChiakiNative.sessionStart(nativePtr))
	fun stop() = ErrorCode(ChiakiNative.sessionStop(nativePtr))

	fun dispose()
	{
		if(nativePtr == 0L)
			return
		ChiakiNative.sessionJoin(nativePtr)
		ChiakiNative.sessionFree(nativePtr)
		nativePtr = 0L
	}

	private fun event(event: Event)
	{
		eventCallback?.let { it(event) }
	}

	private fun eventConnected() = event(ConnectedEvent)
	private fun eventLoginPinRequest(pinIncorrect: Boolean) = event(LoginPinRequestEvent(pinIncorrect))
	private fun eventQuit(reasonValue: Int, reasonString: String?) = event(QuitEvent(QuitReason(reasonValue), reasonString))
	private fun eventRumble(left: Int, right: Int) = event(RumbleEvent(left.toUByte(), right.toUByte()))
	private fun eventKeyboardOpen() = event(KeyboardOpenEvent)
	private fun eventKeyboardTextChange(text: String?) = event(KeyboardTextChangeEvent(text))
	private fun eventKeyboardRemoteClose() = event(KeyboardRemoteCloseEvent)
	private fun eventTriggerEffects(typeLeft: Int, typeRight: Int, left: ByteArray, right: ByteArray) =
		event(TriggerEffectsEvent(typeLeft, typeRight, left, right))
	private fun eventMotionReset() = event(MotionResetEvent)
	private fun eventLedColor(r: Int, g: Int, b: Int) = event(LedColorEvent(r, g, b))
	private fun eventPlayerIndex(index: Int) = event(PlayerIndexEvent(index))
	private fun eventHapticIntensity(intensity: Int) = event(HapticIntensityEvent(intensity))
	private fun eventTriggerIntensity(intensity: Int) = event(TriggerIntensityEvent(intensity))
	private fun eventVideoFecFailure(frameIndex: Int, idrRequestSent: Boolean) = event(VideoFecFailureEvent(frameIndex, idrRequestSent))
	private fun eventNicknameReceived(nickname: String) = event(NicknameReceivedEvent(nickname))
	private fun eventHolepunch(finished: Boolean) = event(HolepunchEvent(finished))
	private fun eventCantDisplay(cantDisplay: Boolean) = event(CantDisplayEvent(cantDisplay))
	private fun eventHapticsHeader(channels: Int, bits: Int, rate: Int, frameSize: Int) =
		event(HapticsHeaderEvent(channels, bits, rate, frameSize))
	private fun eventHapticsFrame(data: ByteArray) = event(HapticsFrameEvent(data))

	fun setSurface(surface: Surface?) = ChiakiNative.sessionSetSurface(nativePtr, surface)
	fun setControllerState(controllerState: ControllerState) = ChiakiNative.sessionSetControllerState(nativePtr, controllerState)
	fun setControllerStateFast(controllerState: ControllerState) {
		if(nativePtr == 0L) return
		val t0 = controllerState.touches.getOrNull(0)
		val t1 = controllerState.touches.getOrNull(1)
		ChiakiNative.sessionSetControllerStateFast(
			nativePtr,
			controllerState.buttons.toInt(),
			controllerState.l2State.toByte(),
			controllerState.r2State.toByte(),
			controllerState.leftX,
			controllerState.leftY,
			controllerState.rightX,
			controllerState.rightY,
			t0?.x?.toInt() ?: 0,
			t0?.y?.toInt() ?: 0,
			t0?.id ?: -1,
			t1?.x?.toInt() ?: 0,
			t1?.y?.toInt() ?: 0,
			t1?.id ?: -1,
			controllerState.gyroX,
			controllerState.gyroY,
			controllerState.gyroZ,
			controllerState.accelX,
			controllerState.accelY,
			controllerState.accelZ,
			controllerState.orientX,
			controllerState.orientY,
			controllerState.orientZ,
			controllerState.orientW
		)
	}
	fun setLoginPin(pin: String) = ChiakiNative.sessionSetLoginPin(nativePtr, pin)

	fun requestIdr() = ErrorCode(ChiakiNative.sessionRequestIdr(nativePtr))
	fun gotoBed() = ErrorCode(ChiakiNative.sessionGotoBed(nativePtr))
	fun goHome() = ErrorCode(ChiakiNative.sessionGoHome(nativePtr))
	fun toggleMicrophone(muted: Boolean) = ErrorCode(ChiakiNative.sessionToggleMicrophone(nativePtr, muted))
	fun connectMicrophone() = ErrorCode(ChiakiNative.sessionConnectMicrophone(nativePtr))
	fun keyboardSetText(text: String) = ErrorCode(ChiakiNative.sessionKeyboardSetText(nativePtr, text))
	fun keyboardAccept() = ErrorCode(ChiakiNative.sessionKeyboardAccept(nativePtr))
	fun keyboardReject() = ErrorCode(ChiakiNative.sessionKeyboardReject(nativePtr))
	fun setHapticsEnabled(enabled: Boolean) = ChiakiNative.sessionSetHapticsEnabled(nativePtr, enabled)
	fun setDisplaySinkEnabled(enabled: Boolean) = ChiakiNative.sessionSetDisplaySinkEnabled(nativePtr, enabled)

	fun getDiagnosticsJson(): String? =
		if(nativePtr == 0L) null else ChiakiNative.sessionGetDiagnosticsJson(nativePtr)

	fun getStats(): SessionStats?
	{
		if(nativePtr == 0L)
			return null
		synchronized(statsBuffer) {
			if(!ChiakiNative.sessionGetStats(nativePtr, statsBuffer))
				return null
			val videoValid = statsBuffer[15] != 0L
			val completedFps = if(videoValid && statsBuffer[6] >= 0L) statsBuffer[6] / 100.0 else -1.0
			val completedMbps = if(videoValid && statsBuffer[7] >= 0L) statsBuffer[7] / 1_000_000.0 else -1.0
			val effectiveContentFps = if(statsBuffer[13] >= 0L) statsBuffer[13] / 100.0 else -1.0
			val targetBitrateMbps = if(statsBuffer[16] >= 0L) statsBuffer[16] / 1_000_000.0 else -1.0
			val inputSubmitMs = if(statsBuffer[18] >= 0L) statsBuffer[18] / 1000.0 else -1.0
			return SessionStats(
				mtuIn = statsBuffer[0],
				mtuOut = statsBuffer[1],
				rttUs = statsBuffer[2],
				packetsReceived = statsBuffer[3],
				packetsLost = statsBuffer[4],
				targetValue = statsBuffer[5].toInt(),
				completedFps = completedFps,
				completedBitrateMbps = completedMbps,
				framesLostTotal = statsBuffer[8],
				videoDecodedFrames = statsBuffer[9],
				audioXruns = statsBuffer[10],
				firstFrameLatencyMs = statsBuffer[11] / 100.0,
				frameDecodeMs = statsBuffer[12] / 1000.0,
				effectiveContentFps = effectiveContentFps,
				lowCadenceMs = statsBuffer[14],
				videoStatsValid = videoValid,
				targetBitrateMbps = targetBitrateMbps,
				decoderDroppedFrames = statsBuffer[17],
				inputSubmitMs = inputSubmitMs,
				decoderDroppedQueue = statsBuffer[19],
				decoderDroppedOutput = statsBuffer[20],
				audioReopenCount = statsBuffer[21]
			)
		}
	}

	fun createAudioSender(): AudioSender?
	{
		if(nativePtr == 0L)
			return null
		val ptr = ChiakiNative.audioSenderCreate(nativePtr)
		return if(ptr != 0L) AudioSender(ptr) else null
	}
}

class AudioSender internal constructor(private var nativePtr: Long)
{
	fun pushOpus(opusData: ByteArray, size: Int = opusData.size)
	{
		if(nativePtr != 0L)
			ChiakiNative.audioSenderPushOpus(nativePtr, opusData, size)
	}

	fun dispose()
	{
		if(nativePtr == 0L)
			return
		ChiakiNative.audioSenderFree(nativePtr)
		nativePtr = 0L
	}
}

data class HolepunchDevice(
	val type: HolepunchConsoleType,
	val deviceName: String,
	val deviceUid: ByteArray,
	val remotePlayEnabled: Boolean
)

data class StunAllocation(
	val allocationIncrement: Int,
	val randomAllocation: Boolean
)

class HolepunchSession(oauth2Token: String)
{
	companion object
	{
		fun generateClientDeviceUid(): String? = ChiakiNative.holepunchGenerateClientDeviceUid()

		fun listDevices(oauth2Token: String, consoleType: HolepunchConsoleType): List<HolepunchDevice>
		{
			val raw = ChiakiNative.holepunchListDevices(oauth2Token, consoleType.value) ?: return emptyList()
			return raw.mapNotNull { entry ->
				val parts = entry.split('|')
				if(parts.size < 4) return@mapNotNull null
				val type = HolepunchConsoleType.fromValue(parts[0].toIntOrNull() ?: 0)
				val name = parts[1]
				val hex = parts[2]
				val uid = ByteArray(hex.length / 2) { i ->
					hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
				}
				val enabled = parts[3] == "1"
				HolepunchDevice(type, name, uid, enabled)
			}
		}
	}

	var nativePtr: Long = ChiakiNative.holepunchSessionInit(oauth2Token)
		private set

	val isValid: Boolean get() = nativePtr != 0L

	fun create() = ErrorCode(ChiakiNative.holepunchSessionCreate(nativePtr))
	fun start(consoleUid: ByteArray, consoleType: HolepunchConsoleType) =
		ErrorCode(ChiakiNative.holepunchSessionStart(nativePtr, consoleUid, consoleType.value))
	fun createOffer() = ErrorCode(ChiakiNative.holepunchSessionCreateOffer(nativePtr))
	fun punchHole(portType: HolepunchPortType) = ErrorCode(ChiakiNative.holepunchSessionPunchHole(nativePtr, portType.value))
	fun cancel(stopThread: Boolean = true) = ChiakiNative.holepunchSessionCancel(nativePtr, stopThread)
	fun upnpDiscover() = ErrorCode(ChiakiNative.holepunchSessionUpnpDiscover(nativePtr))
	fun configurePortGuessing(force: Boolean, ports: Int = 0, socks: Int = 0, wsFqdnOverride: String? = null) =
		ChiakiNative.holepunchSessionConfigurePortGuessing(nativePtr, force, ports, socks, wsFqdnOverride)

	fun getStunAllocation(): StunAllocation?
	{
		if(nativePtr == 0L) return null
		val out = IntArray(2)
		if(!ChiakiNative.holepunchSessionGetStunAllocation(nativePtr, out)) return null
		return StunAllocation(out[0], out[1] != 0)
	}

	fun getSelectedAddr(): String? = if(nativePtr != 0L) ChiakiNative.holepunchSessionGetSelectedAddr(nativePtr) else null

	fun dispose()
	{
		if(nativePtr == 0L)
			return
		ChiakiNative.holepunchSessionFini(nativePtr)
		nativePtr = 0L
	}
}

class OrientationTracker
{
	private var nativePtr: Long = ChiakiNative.orientationTrackerCreate()
	private val quatBuf = FloatArray(4)

	fun update(gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float, timestampUs: Int): FloatArray
	{
		if(nativePtr != 0L)
			ChiakiNative.orientationTrackerUpdate(nativePtr, gx, gy, gz, ax, ay, az, timestampUs, quatBuf)
		return quatBuf
	}

	fun setAccelZero(active: Boolean, ax: Float = 0f, ay: Float = 0f, az: Float = 0f, realAccel: Boolean = false)
	{
		if(nativePtr != 0L)
			ChiakiNative.orientationTrackerSetAccelZero(nativePtr, active, ax, ay, az, realAccel)
	}

	fun dispose()
	{
		if(nativePtr == 0L)
			return
		ChiakiNative.orientationTrackerFree(nativePtr)
		nativePtr = 0L
	}
}

data class DiscoveryHost(
	val state: State,
	val hostRequestPort: UShort,
	val hostAddr: String?,
	val systemVersion: String?,
	val deviceDiscoveryProtocolVersion: String?,
	val hostName: String?,
	val hostType: String?,
	val hostId: String?,
	val runningAppTitleid: String?,
	val runningAppName: String?)
{
	enum class State
	{
		UNKNOWN,
		READY,
		STANDBY
	}
	
	val isPS5 get() = deviceDiscoveryProtocolVersion == "00030010"
}


data class DiscoveryServiceOptions(
	val hostsMax: ULong,
	val hostDropPings: ULong,
	val pingMs: ULong,
	val sendAddr: InetSocketAddress
)

class DiscoveryService(
	options: DiscoveryServiceOptions,
	val callback: ((hosts: List<DiscoveryHost>) -> Unit)?)
{
	companion object
	{
		fun wakeup(service: DiscoveryService?, host: String, userCredential: ULong, ps5: Boolean) =
			ErrorCode(ChiakiNative.discoveryServiceWakeup(service?.nativePtr ?: 0, host, userCredential.toLong(), ps5))
	}

	private var nativePtr: Long

	init
	{
		val result = ChiakiNative.CreateResult(0, 0)
		ChiakiNative.discoveryServiceCreate(result, options, this)
		val errorCode = ErrorCode(result.errorCode)
		if(!errorCode.isSuccess)
			throw CreateError(errorCode)
		nativePtr = result.ptr
	}

	fun dispose()
	{
		if(nativePtr == 0L)
			return
		ChiakiNative.discoveryServiceFree(nativePtr)
		nativePtr = 0L
	}

	private fun hostsUpdated(hosts: Array<DiscoveryHost>)
	{
		val hostsList = hosts.toList()
		Log.i("Chiaki", "got hosts from native: $hostsList")
		callback?.let { it(hostsList) }
	}

}

@Parcelize
data class RegistInfo(
	val target: Target,
	val host: String,
	val broadcast: Boolean,
	val psnOnlineId: String?,
	val psnAccountId: ByteArray?,
	val pin: Int
): Parcelable
{
	companion object
	{
		const val ACCOUNT_ID_SIZE = 8
	}
}

data class RegistHost(
	val target: Target,
	val apSsid: String,
	val apBssid: String,
	val apKey: String,
	val apName: String,
	val serverMac: ByteArray,
	val serverNickname: String,
	val rpRegistKey: ByteArray,
	val rpKeyType: UInt,
	val rpKey: ByteArray
)

sealed class RegistEvent
object RegistEventCanceled: RegistEvent()
object RegistEventFailed: RegistEvent()
class RegistEventSuccess(val host: RegistHost): RegistEvent()

class Regist(
	info: RegistInfo,
	log: ChiakiLog,
	val callback: (RegistEvent) -> Unit
)
{
	private var nativePtr: Long

	init
	{
		val result = ChiakiNative.CreateResult(0, 0)
		ChiakiNative.registStart(result, info, log, this)
		val errorCode = ErrorCode(result.errorCode)
		if(!errorCode.isSuccess)
			throw CreateError(errorCode)
		nativePtr = result.ptr
	}

	fun stop()
	{
		ChiakiNative.registStop(nativePtr)
	}

	fun dispose()
	{
		if(nativePtr == 0L)
			return
		ChiakiNative.registFree(nativePtr)
		nativePtr = 0L
	}

	private fun event(event: RegistEvent)
	{
		callback(event)
	}
}
