// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.content.Context
import android.util.Log
import com.metallic.chiaki.common.ConsoleChannelState
import com.metallic.chiaki.common.ProfileManager
import com.metallic.chiaki.common.UnifiedDisplayHost
import com.metallic.chiaki.discovery.DiscoveryManager
import com.metallic.chiaki.discovery.serverMac
import com.metallic.chiaki.lib.Codec
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.lib.ConnectVideoProfile
import com.metallic.chiaki.lib.ConnectedEvent
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.lib.LoginPinRequestEvent
import com.metallic.chiaki.lib.QuitEvent
import com.metallic.chiaki.lib.Session
import com.metallic.chiaki.remote.NativeHolepunchPsnBackend
import com.metallic.chiaki.remote.PsnOAuthClient
import com.metallic.chiaki.remote.PsnRemoteController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class LobbyPowerAction {
	WAKE,
	SLEEP
}

enum class LobbyPowerStatus {
	IDLE,
	WAKING,
	SLEEPING
}

data class LobbyHostPowerState(
	val status: LobbyPowerStatus = LobbyPowerStatus.IDLE,
	val elapsedSec: Int = 0,
	val packetsSent: Int = 0,
	val message: String? = null
)

data class LobbyPinPrompt(
	val hostKey: String,
	val hostLabel: String,
	val pinIncorrect: Boolean
)

sealed class LobbyPowerEvent {
	data class Feedback(
		val hostKey: String,
		val message: String,
		val isError: Boolean = false
	) : LobbyPowerEvent()
}

sealed class LobbySleepEvent {
	object Connected : LobbySleepEvent()
	data class LoginPinRequested(val pinIncorrect: Boolean) : LobbySleepEvent()
	data class Quit(val reasonCode: Int, val reasonString: String?) : LobbySleepEvent()
}

interface LobbyWakeTransport {
	fun sendLanWakeup(hostAddress: String, registKey: ByteArray, isPs5: Boolean): Boolean
	suspend fun sendCloudWakeup(hostAddress: String, registKey: ByteArray?, cloudDuid: String, isPs5: Boolean): Boolean
}

interface LobbySleepSession {
	var onEvent: ((LobbySleepEvent) -> Unit)?
	fun start(): Boolean
	fun gotoBed(): Boolean
	fun setLoginPin(pin: String)
	fun stop()
	fun dispose()
}

interface LobbySleepSessionFactory {
	fun create(connectInfo: ConnectInfo): LobbySleepSession
}

object LobbyPowerPolicy {
	fun resolvePrimaryPowerAction(host: UnifiedDisplayHost): LobbyPowerAction? {
		return when (host.channelState) {
			ConsoleChannelState.LAN_READY -> {
				if (host.registeredHost != null && host.host.isNotBlank()) LobbyPowerAction.SLEEP else null
			}
			else -> {
				if (host.registeredHost != null || !host.effectiveCloudDuid.isNullOrBlank()) LobbyPowerAction.WAKE else null
			}
		}
	}

	fun matchesDiscoveredHost(host: UnifiedDisplayHost, discovered: DiscoveryHost): Boolean {
		val regMac = host.registeredHost?.serverMac
		val discMac = discovered.serverMac
		if (regMac != null && discMac != null && regMac == discMac) {
			return true
		}
		val hostId = host.id?.trim()
		val discId = discovered.hostId?.trim()
		if (!hostId.isNullOrEmpty() && !discId.isNullOrEmpty() && hostId.equals(discId, ignoreCase = true)) {
			return true
		}
		return host.host.isNotBlank() && discovered.hostAddr == host.host
	}

	fun describeSleepFailure(reasonCode: Int, reasonString: String?): String {
		return when (reasonCode) {
			4 -> "主机正被其他设备占用远程游玩，无法切换到待机"
			3, 8, 9 -> "无法连接主机控制端口，请确认主机正在运行且局域网可达"
			5 -> "主机远程游玩服务异常，请稍后重试"
			6 -> "主机远程游玩协议版本不匹配"
			else -> "切换到待机失败：${reasonString?.takeIf { it.isNotBlank() } ?: "错误码 $reasonCode"}"
		}
	}
}

class LobbyPowerController(
	private val scope: CoroutineScope,
	private val discoveryObserverProvider: () -> Pair<StateFlow<List<DiscoveryHost>>, () -> Unit>,
	private val wakeTransport: LobbyWakeTransport,
	private val sleepSessionFactory: LobbySleepSessionFactory,
	private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
	private val wakeMaxAttempts: Int = 25,
	private val wakeIntervalMs: Long = 1000L,
	private val sleepConnectTimeoutMs: Long = 12_000L,
	private val sleepPinWaitTimeoutMs: Long = 60_000L,
	private val sleepMinFlushMs: Long = 250L,
	private val sleepConfirmWaitMs: Long = 1_500L,
	private val sleepPostDiscoveryWaitMs: Long = 3_000L
) {
	private val _powerStates = MutableStateFlow<Map<String, LobbyHostPowerState>>(emptyMap())
	val powerStates: StateFlow<Map<String, LobbyHostPowerState>> = _powerStates.asStateFlow()

	private val _pinPrompt = MutableStateFlow<LobbyPinPrompt?>(null)
	val pinPrompt: StateFlow<LobbyPinPrompt?> = _pinPrompt.asStateFlow()

	private val _events = MutableSharedFlow<LobbyPowerEvent>(extraBufferCapacity = 16)
	val events: SharedFlow<LobbyPowerEvent> = _events.asSharedFlow()

	private val activeJobs = ConcurrentHashMap<String, Job>()
	private val activeSleepSessions = ConcurrentHashMap<String, LobbySleepSession>()

	fun triggerPowerToggle(host: UnifiedDisplayHost) {
		val key = host.uniqueKey
		val label = hostLabel(host)
		when (_powerStates.value[key]?.status) {
			LobbyPowerStatus.WAKING -> {
				cancelOperation(key)
				emitFeedback(key, "已取消唤醒 $label")
				return
			}
			LobbyPowerStatus.SLEEPING -> return
			LobbyPowerStatus.IDLE, null -> Unit
		}

		when (LobbyPowerPolicy.resolvePrimaryPowerAction(host)) {
			LobbyPowerAction.WAKE -> wakeHost(host)
			LobbyPowerAction.SLEEP -> sleepHost(host)
			null -> emitFeedback(key, "请先配对并绑定主机后再进行电源操作", isError = true)
		}
	}

	fun wakeHost(host: UnifiedDisplayHost) {
		val key = host.uniqueKey
		val label = hostLabel(host)
		if (host.channelState == ConsoleChannelState.LAN_READY) {
			emitFeedback(key, "$label 已处于运行状态")
			return
		}
		val registeredHost = host.registeredHost
		val cloudDuid = host.effectiveCloudDuid?.takeIf { it.isNotBlank() }
		if (registeredHost == null && cloudDuid == null) {
			emitFeedback(key, "请先配对或登录 PSN 绑定主机后再唤醒", isError = true)
			return
		}
		if (activeJobs.containsKey(key)) {
			return
		}

		val job = scope.launch(ioDispatcher) {
			val (hostsFlow, releaseDiscovery) = discoveryObserverProvider()
			var woken = false
			var packetsSent = 0
			var cloudSent = false

			try {
				val cloudDeferred = cloudDuid?.let { duid ->
					async {
						runCatching {
							wakeTransport.sendCloudWakeup(host.host, registeredHost?.rpRegistKey, duid, host.isPS5)
						}.getOrDefault(false)
					}
				}

				for (attempt in 0 until wakeMaxAttempts) {
					if (hostsFlow.value.any { LobbyPowerPolicy.matchesDiscoveredHost(host, it) && it.state == DiscoveryHost.State.READY }) {
						woken = true
						break
					}

					if (registeredHost != null) {
						val sent = runCatching {
							wakeTransport.sendLanWakeup(host.host, registeredHost.rpRegistKey, host.isPS5)
						}.getOrDefault(false)
						if (sent) {
							packetsSent++
						}
					}

					updateState(
						key,
						LobbyHostPowerState(
							status = LobbyPowerStatus.WAKING,
							elapsedSec = attempt + 1,
							packetsSent = packetsSent,
							message = "正在从待机恢复…"
						)
					)

					val readyHost = withTimeoutOrNull(wakeIntervalMs) {
						hostsFlow.first { list ->
							list.any { LobbyPowerPolicy.matchesDiscoveredHost(host, it) && it.state == DiscoveryHost.State.READY }
						}
					}
					if (readyHost != null) {
						woken = true
						break
					}
				}

				if (!woken && hostsFlow.value.any { LobbyPowerPolicy.matchesDiscoveredHost(host, it) && it.state == DiscoveryHost.State.READY }) {
					woken = true
				}
				if (cloudDeferred != null) {
					cloudSent = if (cloudDeferred.isCompleted) {
						runCatching { cloudDeferred.await() }.getOrDefault(false)
					} else {
						withTimeoutOrNull(1_000L) { runCatching { cloudDeferred.await() }.getOrDefault(false) } ?: false
					}
				}

				when {
					woken -> emitFeedback(key, "$label 已从待机恢复")
					packetsSent > 0 || cloudSent -> emitFeedback(
						key,
						"已向 $label 持续发送唤醒包，暂未检测到主机上线，请检查主机网络唤醒设置",
						isError = true
					)
					else -> emitFeedback(
						key,
						"唤醒 $label 失败：未能发送唤醒指令，请检查网络连接或配对信息",
						isError = true
					)
				}
			} finally {
				withContext(NonCancellable) {
					releaseDiscovery()
					clearState(key)
					activeJobs.remove(key)
				}
			}
		}

		activeJobs[key] = job
	}

	fun sleepHost(host: UnifiedDisplayHost) {
		val key = host.uniqueKey
		val label = hostLabel(host)
		if (host.channelState == ConsoleChannelState.LAN_STANDBY) {
			emitFeedback(key, "$label 已处于待机状态")
			return
		}
		val registeredHost = host.registeredHost
		if (registeredHost == null) {
			emitFeedback(key, "请先配对主机后再切换到待机", isError = true)
			return
		}
		if (host.host.isBlank()) {
			emitFeedback(key, "缺少 $label 的局域网地址，无法切换到待机", isError = true)
			return
		}
		if (activeJobs.containsKey(key)) {
			return
		}

		val job = scope.launch(ioDispatcher) {
			updateState(
				key,
				LobbyHostPowerState(
					status = LobbyPowerStatus.SLEEPING,
					message = "正在连接主机…"
				)
			)

			val connectInfo = ConnectInfo(
				ps5 = host.isPS5,
				host = host.host,
				registKey = registeredHost.rpRegistKey,
				morning = registeredHost.rpKey,
				videoProfile = ConnectVideoProfile(
					width = 640,
					height = 360,
					maxFPS = 30,
					bitrate = 2000,
					codec = Codec.CODEC_H264
				),
				enableKeyboard = false,
				enableDualsense = false
			)

			val session = sleepSessionFactory.create(connectInfo)
			activeSleepSessions[key] = session

			val gotoBedSent = AtomicBoolean(false)
			val connectedDeferred = CompletableDeferred<Boolean>()
			val quitDeferred = CompletableDeferred<LobbySleepEvent.Quit>()
			val lastQuitEvent = AtomicReference<LobbySleepEvent.Quit?>(null)
			val pinRequested = AtomicBoolean(false)

			session.onEvent = { event ->
				when (event) {
					LobbySleepEvent.Connected -> {
						val ok = runCatching { session.gotoBed() }.getOrDefault(false)
						gotoBedSent.set(ok)
						connectedDeferred.complete(ok)
					}
					is LobbySleepEvent.LoginPinRequested -> {
						pinRequested.set(true)
						_pinPrompt.value = LobbyPinPrompt(
							hostKey = key,
							hostLabel = label,
							pinIncorrect = event.pinIncorrect
						)
					}
					is LobbySleepEvent.Quit -> {
						clearPinPromptIfMatches(key)
						lastQuitEvent.set(event)
						quitDeferred.complete(event)
						connectedDeferred.complete(false)
					}
				}
			}

			var startFailed = false
			try {
				if (!session.start()) {
					startFailed = true
				} else {
					var connected = withTimeoutOrNull(sleepConnectTimeoutMs) {
						connectedDeferred.await()
					}
					if (connected == null && pinRequested.get()) {
						updateState(
							key,
							LobbyHostPowerState(
								status = LobbyPowerStatus.SLEEPING,
								message = "等待输入登录 PIN…"
							)
						)
						connected = withTimeoutOrNull(sleepPinWaitTimeoutMs) {
							connectedDeferred.await()
						}
					}

					if (connected == true && gotoBedSent.get()) {
						updateState(
							key,
							LobbyHostPowerState(
								status = LobbyPowerStatus.SLEEPING,
								message = "已发送待机指令…"
							)
						)
						delay(sleepMinFlushMs)
						withTimeoutOrNull(sleepConfirmWaitMs) {
							quitDeferred.await()
						}
					}
				}
			} finally {
				withContext(NonCancellable + ioDispatcher) {
					activeSleepSessions.remove(key)
					clearPinPromptIfMatches(key)
					runCatching { session.stop() }
					runCatching { session.dispose() }
				}
			}

			try {
				when {
					startFailed -> {
						emitFeedback(key, "无法启动待机控制会话，请确认网络和配对信息", isError = true)
					}
					gotoBedSent.get() -> {
						val (hostsFlow, releaseDiscovery) = discoveryObserverProvider()
						try {
							withTimeoutOrNull(sleepPostDiscoveryWaitMs) {
								hostsFlow.first { list ->
									list.firstOrNull { LobbyPowerPolicy.matchesDiscoveredHost(host, it) }?.state != DiscoveryHost.State.READY
								}
							}
						} finally {
							withContext(NonCancellable) {
								releaseDiscovery()
							}
						}
						emitFeedback(key, "已将 $label 切换到待机模式")
					}
					lastQuitEvent.get() != null -> {
						val quit = lastQuitEvent.get()!!
						emitFeedback(
							key,
							LobbyPowerPolicy.describeSleepFailure(quit.reasonCode, quit.reasonString),
							isError = true
						)
					}
					else -> {
						emitFeedback(key, "切换 $label 待机超时，请确认主机仍在运行且局域网可达", isError = true)
					}
				}
			} finally {
				withContext(NonCancellable) {
					clearState(key)
					activeJobs.remove(key)
				}
			}
		}

		activeJobs[key] = job
	}

	fun submitLoginPin(hostKey: String, pin: String) {
		clearPinPromptIfMatches(hostKey)
		activeSleepSessions[hostKey]?.setLoginPin(pin)
	}

	fun dismissLoginPin(hostKey: String) {
		clearPinPromptIfMatches(hostKey)
		cancelOperation(hostKey)
	}

	fun cancelOperation(hostKey: String) {
		clearPinPromptIfMatches(hostKey)
		activeSleepSessions[hostKey]?.let { session ->
			runCatching { session.stop() }
		}
		activeJobs.remove(hostKey)?.cancel()
		clearState(hostKey)
	}

	fun cancelAll() {
		val keys = activeJobs.keys.toList()
		for (key in keys) {
			cancelOperation(key)
		}
		_pinPrompt.value = null
		_powerStates.value = emptyMap()
	}

	private fun updateState(hostKey: String, state: LobbyHostPowerState) {
		_powerStates.update { current -> current + (hostKey to state) }
	}

	private fun clearState(hostKey: String) {
		_powerStates.update { current -> current - hostKey }
	}

	private fun clearPinPromptIfMatches(hostKey: String) {
		_pinPrompt.update { current -> if (current?.hostKey == hostKey) null else current }
	}

	private fun emitFeedback(hostKey: String, message: String, isError: Boolean = false) {
		_events.tryEmit(LobbyPowerEvent.Feedback(hostKey = hostKey, message = message, isError = isError))
	}

	private fun hostLabel(host: UnifiedDisplayHost): String =
		host.name ?: host.host.ifBlank { "PlayStation" }
}

class RealLobbyWakeTransport(
	private val appContext: Context,
	private val discoveryManager: DiscoveryManager
) : LobbyWakeTransport {
	override fun sendLanWakeup(hostAddress: String, registKey: ByteArray, isPs5: Boolean): Boolean {
		return discoveryManager.sendWakeup(hostAddress, registKey, isPs5)
	}

	override suspend fun sendCloudWakeup(
		hostAddress: String,
		registKey: ByteArray?,
		cloudDuid: String,
		isPs5: Boolean
	): Boolean {
		return runCatching {
			val psn = PsnRemoteController(
				oauthClient = PsnOAuthClient(),
				profileManager = ProfileManager.create(appContext),
				backend = NativeHolepunchPsnBackend(),
				caCacheDir = appContext.cacheDir
			)
			psn.ensureCaBundleExported()
			psn.wakeConsoleFromStandby(hostAddress, registKey, cloudDuid, isPs5)
		}.onFailure { err ->
			Log.w("LobbyPowerController", "Cloud wakeup failed: ${err.message}")
		}.getOrDefault(false)
	}
}

class RealLobbySleepSessionFactory : LobbySleepSessionFactory {
	override fun create(connectInfo: ConnectInfo): LobbySleepSession {
		return NativeLobbySleepSession(connectInfo)
	}

	private class NativeLobbySleepSession(connectInfo: ConnectInfo) : LobbySleepSession {
		private val session = Session(connectInfo, logFile = null, logVerbose = false)
		override var onEvent: ((LobbySleepEvent) -> Unit)? = null

		init {
			session.eventCallback = { event ->
				when (event) {
					is ConnectedEvent -> onEvent?.invoke(LobbySleepEvent.Connected)
					is LoginPinRequestEvent -> onEvent?.invoke(LobbySleepEvent.LoginPinRequested(event.pinIncorrect))
					is QuitEvent -> onEvent?.invoke(LobbySleepEvent.Quit(event.reason.value, event.reasonString))
					else -> Unit
				}
			}
		}

		override fun start(): Boolean = session.start().isSuccess

		override fun gotoBed(): Boolean = session.gotoBed().isSuccess

		override fun setLoginPin(pin: String) {
			session.setLoginPin(pin)
		}

		override fun stop() {
			session.stop()
		}

		override fun dispose() {
			session.dispose()
		}
	}
}
