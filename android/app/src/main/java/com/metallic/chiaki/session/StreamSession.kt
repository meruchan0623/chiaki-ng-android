// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.session

import android.graphics.SurfaceTexture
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

class StreamSession(val connectInfo: ConnectInfo, val logManager: LogManager, val logVerbose: Boolean, val input: StreamInput)
{
	var session: Session? = null
		private set

	private val _state = MutableLiveData<StreamState>(StreamStateIdle)
	val state: LiveData<StreamState> get() = _state
	private val _rumbleState = MutableLiveData<RumbleEvent>(RumbleEvent(0U, 0U))
	val rumbleState: LiveData<RumbleEvent> get() = _rumbleState
	private val _diagnostics = MutableLiveData<StreamDiagnosticsSnapshot>(StreamDiagnosticsSnapshot())
	val diagnostics: LiveData<StreamDiagnosticsSnapshot> get() = _diagnostics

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
	private var dualSenseTriggerIntensity: Int = 0x00
	private var micCapture: MicrophoneOpusCapture? = null
	private var surfaceTexture: SurfaceTexture? = null
	private var surface: Surface? = null

	init
	{
		input.controllerStateChangedCallback = {
			session?.setControllerState(it)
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
		rttMs: Double = 0.0
	)
	{
		val snapshot = diagnosticsTracker.recordSample(
			nowUs = nowUs,
			receivedVideoMbps = receivedVideoMbps,
			receivedVideoFps = receivedVideoFps,
			targetVideoMbps = targetVideoMbps,
			packetLossPercent = packetLossPercent,
			totalFramesLost = totalFramesLost,
			rttMs = rttMs
		)
		_diagnostics.postValue(snapshot)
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
				dualSenseTransport.clearAdaptiveTriggers()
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
		diagnosticsTracker.reset()
		_state.value = StreamStateIdle
	}

	fun pause()
	{
		shutdown()
	}

	fun resume()
	{
		if(session != null)
			return
		try
		{
			dualSenseTransport.openIfAvailable()
			val session = Session(connectInfo, logManager.createNewFile().file.absolutePath, logVerbose)
			_state.value = StreamStateConnecting
			session.eventCallback = this::eventCallback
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
					intensity = dualSenseTriggerIntensity
				)
			}
			is TriggerIntensityEvent -> {
				dualSenseTriggerIntensity = event.intensity
			}
			is LedColorEvent -> {
				if(dualSenseTransport.isConnected)
				{
					dualSenseTransport.sendOutputReport(
						com.metallic.chiaki.controller.DualSenseHidProtocol.buildUsbOutputReport(
							ledRgb = Triple(event.r, event.g, event.b)
						)
					)
				}
			}
			is PlayerIndexEvent -> {
				if(dualSenseTransport.isConnected)
				{
					dualSenseTransport.sendOutputReport(
						com.metallic.chiaki.controller.DualSenseHidProtocol.buildUsbOutputReport(
							playerLights = event.index
						)
					)
				}
			}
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
