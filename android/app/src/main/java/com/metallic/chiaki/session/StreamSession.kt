// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.wifi.WifiManager
import android.os.Build
import android.view.*
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.metallic.chiaki.common.LogManager
import com.metallic.chiaki.controller.DualSenseUsbTransport
import com.metallic.chiaki.lib.*

sealed class StreamState
object StreamStateIdle: StreamState()
object StreamStateConnecting: StreamState()
object StreamStateConnected: StreamState()
data class StreamStateCreateError(val error: CreateError): StreamState()
data class StreamStateQuit(val reason: QuitReason, val reasonString: String?): StreamState()
data class StreamStateLoginPinRequest(val pinIncorrect: Boolean): StreamState()

class StreamSession(var connectInfo: ConnectInfo, val logManager: LogManager, val logVerbose: Boolean, val input: StreamInput)
{
	var session: Session? = null
		private set

	private val _state = MutableLiveData<StreamState>(StreamStateIdle)
	val state: LiveData<StreamState> get() = _state
	private val _rumbleState = MutableLiveData<RumbleEvent>(RumbleEvent(0U, 0U))
	val rumbleState: LiveData<RumbleEvent> get() = _rumbleState
	private val _diagnostics = MutableLiveData<StreamDiagnosticsSnapshot>(StreamDiagnosticsSnapshot())
	val diagnostics: LiveData<StreamDiagnosticsSnapshot> get() = _diagnostics
	private val _uiEvent = MutableLiveData<Event?>()
	val uiEvent: LiveData<Event?> get() = _uiEvent

	val dualSenseTransport = DualSenseUsbTransport(input.context)
	val diagnosticsTracker = StreamDiagnosticsTracker()

	/**
	 * Optional HolepunchSession whose dispose() (chiaki_holepunch_session_fini) is
	 * guaranteed to be invoked ONLY AFTER ChiakiSession has exited (stop + join).
	 */
	var holepunchSession: HolepunchSession? = null

	/**
	 * Optional callback wired to native chiaki_holepunch_session_fini(holepunchPtr).
	 * Guaranteed to be invoked ONLY AFTER ChiakiSession has exited (stop + join).
	 */
	var holepunchSessionFiniCallback: (() -> Unit)? = null

	/**
	 * Optional callback wired to native ChiakiAudioSender Opus packet submission.
	 */
	var audioSenderOpusCallback: ((ByteArray) -> Unit)? = null

	private var audioSender: AudioSender? = null
	private var micCapture: MicrophoneOpusCapture? = null
	private var surfaceTexture: SurfaceTexture? = null
	private var surface: Surface? = null
	private var wifiLock: WifiManager.WifiLock? = null

	init
	{
		dualSenseTransport.ps5TouchpadMode = connectInfo.ps5
		input.ps5TouchpadMode = connectInfo.ps5
		input.controllerStateChangedCallback = {
			session?.setControllerStateFast(it)
			dualSenseTransport.onTriggerInputUpdated(it.l2State, it.r2State)
		}
		dualSenseTransport.onUsbInputState = { usbState ->
			input.usbDualSenseControllerState = usbState
		}
	}

	fun setMicrophoneEnabled(enabled: Boolean): Boolean
	{
		if(enabled)
		{
			session?.connectMicrophone()
			if(audioSender == null)
			{
				audioSender = session?.createAudioSender()
			}
			if(micCapture == null)
			{
				micCapture = MicrophoneOpusCapture { opusPacket ->
					audioSender?.pushOpus(opusPacket, opusPacket.size)
					audioSenderOpusCallback?.invoke(opusPacket)
				}
			}
			return micCapture?.start() == true
		}
		else
		{
			micCapture?.stop()
			micCapture = null
			audioSender?.dispose()
			audioSender = null
			return true
		}
	}

	fun setMicrophoneMuted(muted: Boolean)
	{
		micCapture?.isMuted = muted
		session?.toggleMicrophone(muted)
	}

	fun recordDiagnosticsSample(
		nowUs: Long,
		receivedVideoMbps: Double,
		receivedVideoFps: Double,
		targetVideoMbps: Double,
		packetLossPercent: Double,
		totalFramesLost: Long,
		rttMs: Double = 0.0,
		totalPipelineDropped: Long = 0L
	): StreamDiagnosticsSnapshot
	{
		val snapshot = diagnosticsTracker.recordSample(
			nowUs = nowUs,
			receivedVideoMbps = receivedVideoMbps,
			receivedVideoFps = receivedVideoFps,
			targetVideoMbps = targetVideoMbps,
			packetLossPercent = packetLossPercent,
			totalFramesLost = totalFramesLost,
			rttMs = rttMs,
			totalPipelineDropped = totalPipelineDropped
		)
		_diagnostics.postValue(snapshot)
		return snapshot
	}

	fun putConsoleToSleepAndShutdown()
	{
		if(session != null)
		{
			session?.gotoBed()
			try
			{
				Thread.sleep(150L)
			}
			catch(_: InterruptedException)
			{
			}
		}
		shutdown()
	}

	fun shutdown()
	{
		val activeSession = session
		session = null
		val activeHolepunch = holepunchSession
		holepunchSession = null
		val finiHolepunch = holepunchSessionFiniCallback
		holepunchSessionFiniCallback = null

		val coordinator = SessionShutdownCoordinator(
			clearAdaptiveTriggers = {
				dualSenseTransport.stopRumbleAndClearTriggers()
				dualSenseTransport.close()
			},
			stopMicrophone = {
				micCapture?.stop()
				micCapture = null
				audioSender?.dispose()
				audioSender = null
			},
			stopAndJoinSession = {
				// Must wait for ChiakiSession thread to exit (dispose calls sessionJoin)
				activeSession?.stop()
				activeSession?.dispose()
			},
			finiHolepunchSession = {
				// Called strictly AFTER ChiakiSession has exited
				activeHolepunch?.dispose()
				finiHolepunch?.invoke()
			}
		)
		coordinator.shutdown()
		input.resetAllInputStates()
		releaseWifiLowLatencyLock()
		diagnosticsTracker.reset()
		_state.value = StreamStateIdle
	}

	fun setSurface(newSurface: Surface?)
	{
		surface = newSurface
		session?.setSurface(newSurface)
	}

	private fun acquireWifiLowLatencyLock()
	{
		if(wifiLock?.isHeld == true) return
		try
		{
			val wm = input.context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
			@Suppress("DEPRECATION")
			val mode = if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
				WifiManager.WIFI_MODE_FULL_LOW_LATENCY
			} else {
				WifiManager.WIFI_MODE_FULL_HIGH_PERF
			}
			val lock = wm.createWifiLock(mode, "chiaki:stream_low_latency")
			lock.setReferenceCounted(false)
			lock.acquire()
			wifiLock = lock
		}
		catch(_: Exception)
		{
		}
	}

	private fun releaseWifiLowLatencyLock()
	{
		try
		{
			if(wifiLock?.isHeld == true)
				wifiLock?.release()
		}
		catch(_: Exception)
		{
		}
		wifiLock = null
	}

	fun refreshConnectedGamepads()
	{
		dualSenseTransport.refreshConnectedGamepads()
	}

	fun pause()
	{
		shutdown()
	}

	fun resume()
	{
		if(session != null)
		{
			surface?.let { session?.setSurface(it) }
			return
		}
		try
		{
			acquireWifiLowLatencyLock()
			dualSenseTransport.ps5TouchpadMode = connectInfo.ps5
			input.ps5TouchpadMode = connectInfo.ps5
			dualSenseTransport.resetPs5Intensities()
			dualSenseTransport.refreshConnectedGamepads()
			dualSenseTransport.openIfAvailable()
			val session = Session(connectInfo, logManager.createNewFile().file.absolutePath, logVerbose)
			_state.value = StreamStateConnecting
			session.eventCallback = this::eventCallback
			session.setHapticsEnabled(connectInfo.enableDualsense)
			session.start()
			val surface = surface
			if(surface != null)
				session.setSurface(surface)
			this.session = session
		}
		catch(e: CreateError)
		{
			_state.value = StreamStateCreateError(e)
		}
	}

	private fun eventCallback(event: Event)
	{
		when(event)
		{
			is ConnectedEvent -> _state.postValue(StreamStateConnected)
			is QuitEvent -> _state.postValue(
				StreamStateQuit(
					event.reason,
					event.reasonString
				)
			)
			is LoginPinRequestEvent -> _state.postValue(
				StreamStateLoginPinRequest(
					event.pinIncorrect
				)
			)
			is RumbleEvent -> {
				dualSenseTransport.sendRumble(event.left, event.right)
				if(_rumbleState.hasObservers())
					_rumbleState.postValue(event)
			}
			is HapticsFrameEvent -> {
				dualSenseTransport.sendHapticsPcm(event.data)
			}
			is TriggerEffectsEvent -> {
				dualSenseTransport.sendTriggerEffects(
					leftType = event.typeLeft.toByte(),
					leftData = event.left,
					rightType = event.typeRight.toByte(),
					rightData = event.right,
					intensity = dualSenseTransport.combinedIntensityByte
				)
			}
			is HapticIntensityEvent -> {
				dualSenseTransport.setPs5HapticIntensity(event.intensity)
			}
			is TriggerIntensityEvent -> {
				dualSenseTransport.setPs5TriggerIntensity(event.intensity)
			}
			is LedColorEvent -> {
				dualSenseTransport.sendLedColor(event.r, event.g, event.b)
			}
			is PlayerIndexEvent -> {
				dualSenseTransport.sendPlayerIndex(event.index)
			}
			is KeyboardOpenEvent,
			is KeyboardTextChangeEvent,
			is KeyboardRemoteCloseEvent,
			is VideoFecFailureEvent -> _uiEvent.postValue(event)
			else -> {}
		}
	}

	fun attachToSurfaceView(surfaceView: SurfaceView)
	{
		surfaceView.holder.addCallback(object: SurfaceHolder.Callback {
			override fun surfaceCreated(holder: SurfaceHolder) { }

			override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int)
			{
				val surface = holder.surface
				this@StreamSession.surface = surface
				session?.setSurface(surface)
			}

			override fun surfaceDestroyed(holder: SurfaceHolder)
			{
				this@StreamSession.surface = null
				session?.setSurface(null)
			}
		})
	}

	fun attachToTextureView(textureView: TextureView)
	{
		textureView.surfaceTextureListener = object: TextureView.SurfaceTextureListener {
			override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int)
			{
				if(surfaceTexture != null)
					return
				surfaceTexture = surface
				this@StreamSession.surface = Surface(surfaceTexture)
				session?.setSurface(Surface(surface))
			}

			override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean
			{
				// return false if we want to keep the surface texture
				return surfaceTexture == null
			}

			override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) { }
			override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
		}

		val surfaceTexture = surfaceTexture
		if(surfaceTexture != null)
			textureView.setSurfaceTexture(surfaceTexture)
	}

	fun setLoginPin(pin: String)
	{
		session?.setLoginPin(pin)
	}
}
