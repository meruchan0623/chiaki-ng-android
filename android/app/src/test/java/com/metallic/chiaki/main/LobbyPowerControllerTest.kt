// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import com.metallic.chiaki.common.ConsoleMetadata
import com.metallic.chiaki.common.MacAddress
import com.metallic.chiaki.common.PsnCloudHostRecord
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.common.UnifiedDisplayHost
import com.metallic.chiaki.discovery.DiscoveryManager
import com.metallic.chiaki.lib.ConnectInfo
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.lib.Target
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LobbyPowerControllerTest {

	private fun sampleRegisteredHost(isPs5: Boolean = true): RegisteredHost = RegisteredHost(
		id = 1L,
		target = if (isPs5) Target.PS5_1 else Target.PS4_10,
		apSsid = "HomeWifi",
		apBssid = null,
		apKey = null,
		apName = null,
		serverMac = MacAddress(byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte())),
		serverNickname = "PS5-LivingRoom",
		rpRegistKey = "00112233".toByteArray(StandardCharsets.UTF_8),
		rpKeyType = 0,
		rpKey = ByteArray(16)
	)

	private fun sampleDiscoveredHost(
		state: DiscoveryHost.State,
		addr: String = "192.168.1.50",
		hostId: String = "aabbccddeeff",
		isPs5: Boolean = true
	): DiscoveryHost = DiscoveryHost(
		state = state,
		hostRequestPort = 9295U,
		hostAddr = addr,
		systemVersion = "10000000",
		deviceDiscoveryProtocolVersion = if (isPs5) "00030010" else "00020020",
		hostName = "PS5-LivingRoom",
		hostType = if (isPs5) "PS5" else "PS4",
		hostId = hostId,
		runningAppTitleid = null,
		runningAppName = null
	)

	private fun sampleUnifiedHost(
		state: DiscoveryHost.State? = DiscoveryHost.State.STANDBY,
		registered: RegisteredHost? = sampleRegisteredHost(),
		cloudDuid: String? = null,
		lastKnownIp: String? = null
	): UnifiedDisplayHost {
		return UnifiedDisplayHost(
			uniqueKey = "aa:bb:cc:dd:ee:ff",
			registeredHost = registered,
			discoveredHost = state?.let { sampleDiscoveredHost(it) },
			cloudHost = cloudDuid?.let { PsnCloudHostRecord(duid = it, name = "PS5-LivingRoom", isPs5 = true) },
			metadata = lastKnownIp?.let { ConsoleMetadata(key = "aa:bb:cc:dd:ee:ff", lastKnownIp = it, isPs5 = true) }
		)
	}

	private class FakeWakeTransport : LobbyWakeTransport {
		val lanCalls = mutableListOf<Triple<String, String, Boolean>>()
		val cloudCalls = mutableListOf<String>()
		var lanShouldSucceed = true
		var cloudShouldSucceed = true

		override fun sendLanWakeup(hostAddress: String, registKey: ByteArray, isPs5: Boolean): Boolean {
			lanCalls.add(Triple(hostAddress, registKey.toString(StandardCharsets.UTF_8), isPs5))
			return lanShouldSucceed
		}

		override suspend fun sendCloudWakeup(
			hostAddress: String,
			registKey: ByteArray?,
			cloudDuid: String,
			isPs5: Boolean
		): Boolean {
			cloudCalls.add(cloudDuid)
			return cloudShouldSucceed
		}
	}

	private class FakeSleepSession : LobbySleepSession {
		override var onEvent: ((LobbySleepEvent) -> Unit)? = null
		var started = false
		var gotoBedCalled = false
		var stopped = false
		var disposed = false
		var submittedPin: String? = null

		var startResult = true
		var gotoBedResult = true
		var behavior: (FakeSleepSession) -> Unit = {}

		override fun start(): Boolean {
			started = true
			if (!startResult) return false
			behavior(this)
			return true
		}

		override fun gotoBed(): Boolean {
			gotoBedCalled = true
			return gotoBedResult
		}

		override fun setLoginPin(pin: String) {
			submittedPin = pin
		}

		override fun stop() {
			stopped = true
		}

		override fun dispose() {
			disposed = true
		}
	}

	@Test
	fun parseRegistKeyCredential_parsesNullTerminatedAndWhitespaceHex() {
		val nullTerminated = byteArrayOf('1'.code.toByte(), 'a'.code.toByte(), '2'.code.toByte(), 'b'.code.toByte(), 0, 'x'.code.toByte())
		assertEquals(0x1a2bUL, DiscoveryManager.parseRegistKeyCredential(nullTerminated))

		val whitespaceHex = "  deadbeef \n".toByteArray(StandardCharsets.UTF_8)
		assertEquals(0xdeadbeefUL, DiscoveryManager.parseRegistKeyCredential(whitespaceHex))

		assertNull(DiscoveryManager.parseRegistKeyCredential(ByteArray(0)))
		assertNull(DiscoveryManager.parseRegistKeyCredential("not-hex".toByteArray(StandardCharsets.UTF_8)))
	}

	@Test
	fun lobbyPowerPolicy_resolvesPrimaryActionByChannelState() {
		assertEquals(LobbyPowerAction.WAKE, LobbyPowerPolicy.resolvePrimaryPowerAction(sampleUnifiedHost(DiscoveryHost.State.STANDBY)))
		assertEquals(LobbyPowerAction.WAKE, LobbyPowerPolicy.resolvePrimaryPowerAction(sampleUnifiedHost(state = null, lastKnownIp = "192.168.1.50")))
		assertEquals(LobbyPowerAction.WAKE, LobbyPowerPolicy.resolvePrimaryPowerAction(sampleUnifiedHost(state = null, registered = null, cloudDuid = "DUID123")))
		assertEquals(LobbyPowerAction.SLEEP, LobbyPowerPolicy.resolvePrimaryPowerAction(sampleUnifiedHost(DiscoveryHost.State.READY)))
		assertNull(LobbyPowerPolicy.resolvePrimaryPowerAction(sampleUnifiedHost(state = null, registered = null, cloudDuid = null)))
	}

	@Test
	fun wakeHost_retriesUntilDiscoveredReadyAndEmitsSuccess() = runBlocking {
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
		try {
			val hostsFlow = MutableStateFlow(listOf(sampleDiscoveredHost(DiscoveryHost.State.STANDBY)))
			val wakeTransport = FakeWakeTransport()
			val releaseCount = AtomicInteger(0)

			val controller = LobbyPowerController(
				scope = scope,
				discoveryObserverProvider = { hostsFlow to { releaseCount.incrementAndGet() } },
				wakeTransport = wakeTransport,
				sleepSessionFactory = object : LobbySleepSessionFactory {
					override fun create(connectInfo: ConnectInfo): LobbySleepSession = FakeSleepSession()
				},
				ioDispatcher = Dispatchers.Default,
				wakeMaxAttempts = 10,
				wakeIntervalMs = 25L
			)

			val events = CopyOnWriteArrayList<LobbyPowerEvent>()
			val collectJob = launch(start = CoroutineStart.UNDISPATCHED) { controller.events.collect { events.add(it) } }

			val host = sampleUnifiedHost(DiscoveryHost.State.STANDBY)
			controller.wakeHost(host)

			// Wait for 3 LAN wakeup attempts, then flip discovery state to READY
			withTimeout(2_000L) {
				while (wakeTransport.lanCalls.size < 3) {
					delay(10L)
				}
			}
			hostsFlow.value = listOf(sampleDiscoveredHost(DiscoveryHost.State.READY))

			val feedback = withTimeout(2_000L) {
				while (events.isEmpty()) {
					delay(10L)
				}
				events.first() as LobbyPowerEvent.Feedback
			}

			assertFalse(feedback.isError)
			assertTrue(feedback.message.contains("已从待机恢复"))
			assertTrue(wakeTransport.lanCalls.size >= 3)
			withTimeout(2_000L) {
				while (releaseCount.get() < 1) {
					delay(10L)
				}
			}
			assertEquals(1, releaseCount.get())
			assertTrue(controller.powerStates.value.isEmpty())
			collectJob.cancel()
		} finally {
			scope.cancel()
		}
	}

	@Test
	fun wakeHost_supportsBlankIpBroadcastAndCloudWakeup() = runBlocking {
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
		try {
			val hostsFlow = MutableStateFlow<List<DiscoveryHost>>(emptyList())
			val wakeTransport = FakeWakeTransport()

			val controller = LobbyPowerController(
				scope = scope,
				discoveryObserverProvider = { hostsFlow to {} },
				wakeTransport = wakeTransport,
				sleepSessionFactory = object : LobbySleepSessionFactory {
					override fun create(connectInfo: ConnectInfo): LobbySleepSession = FakeSleepSession()
				},
				ioDispatcher = Dispatchers.Default,
				wakeMaxAttempts = 2,
				wakeIntervalMs = 20L
			)

			val events = CopyOnWriteArrayList<LobbyPowerEvent>()
			val collectJob = launch(start = CoroutineStart.UNDISPATCHED) { controller.events.collect { events.add(it) } }

			val offlineHost = sampleUnifiedHost(state = null, cloudDuid = "CLOUD_DUID_01", lastKnownIp = null)
			controller.wakeHost(offlineHost)

			val feedback = withTimeout(2_000L) {
				while (events.isEmpty()) {
					delay(10L)
				}
				events.first() as LobbyPowerEvent.Feedback
			}

			assertTrue(feedback.isError)
			assertEquals(2, wakeTransport.lanCalls.size)
			assertEquals("", wakeTransport.lanCalls[0].first)
			assertEquals(listOf("CLOUD_DUID_01"), wakeTransport.cloudCalls)
			collectJob.cancel()
		} finally {
			scope.cancel()
		}
	}

	@Test
	fun triggerPowerToggle_cancelsInFlightWakeWhenPressedAgain() = runBlocking {
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
		try {
			val hostsFlow = MutableStateFlow(listOf(sampleDiscoveredHost(DiscoveryHost.State.STANDBY)))
			val wakeTransport = FakeWakeTransport()
			val released = AtomicBoolean(false)

			val controller = LobbyPowerController(
				scope = scope,
				discoveryObserverProvider = { hostsFlow to { released.set(true) } },
				wakeTransport = wakeTransport,
				sleepSessionFactory = object : LobbySleepSessionFactory {
					override fun create(connectInfo: ConnectInfo): LobbySleepSession = FakeSleepSession()
				},
				ioDispatcher = Dispatchers.Default,
				wakeMaxAttempts = 100,
				wakeIntervalMs = 50L
			)

			val events = CopyOnWriteArrayList<LobbyPowerEvent>()
			val collectJob = launch(start = CoroutineStart.UNDISPATCHED) { controller.events.collect { events.add(it) } }

			val host = sampleUnifiedHost(DiscoveryHost.State.STANDBY)
			controller.triggerPowerToggle(host)

			withTimeout(2_000L) {
				controller.powerStates.first { it[host.uniqueKey]?.status == LobbyPowerStatus.WAKING }
			}

			controller.triggerPowerToggle(host)

			withTimeout(2_000L) {
				while (events.none { it is LobbyPowerEvent.Feedback && it.message.contains("已取消唤醒") }) {
					delay(10L)
				}
				while (!released.get()) {
					delay(10L)
				}
			}
			assertTrue(controller.powerStates.value.isEmpty())
			collectJob.cancel()
		} finally {
			scope.cancel()
		}
	}

	@Test
	fun sleepHost_connectsHeadlessSessionSendsGotoBedAndDisposes() = runBlocking {
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
		try {
			val hostsFlow = MutableStateFlow(listOf(sampleDiscoveredHost(DiscoveryHost.State.READY)))
			val wakeTransport = FakeWakeTransport()
			val fakeSession = FakeSleepSession().apply {
				behavior = { s ->
					scope.launch(Dispatchers.Default) {
						delay(15L)
						s.onEvent?.invoke(LobbySleepEvent.Connected)
						delay(15L)
						hostsFlow.value = listOf(sampleDiscoveredHost(DiscoveryHost.State.STANDBY))
						s.onEvent?.invoke(LobbySleepEvent.Quit(1, "Stopped"))
					}
				}
			}

			val controller = LobbyPowerController(
				scope = scope,
				discoveryObserverProvider = { hostsFlow to {} },
				wakeTransport = wakeTransport,
				sleepSessionFactory = object : LobbySleepSessionFactory {
					override fun create(connectInfo: ConnectInfo): LobbySleepSession = fakeSession
				},
				ioDispatcher = Dispatchers.Default,
				sleepConnectTimeoutMs = 2_000L,
				sleepMinFlushMs = 20L,
				sleepConfirmWaitMs = 200L,
				sleepPostDiscoveryWaitMs = 200L
			)

			val events = mutableListOf<LobbyPowerEvent>()
			val collectJob = launch { controller.events.collect { events.add(it) } }

			val host = sampleUnifiedHost(DiscoveryHost.State.READY)
			controller.triggerPowerToggle(host)

			val feedback = withTimeout(2_000L) {
				while (events.isEmpty()) {
					delay(10L)
				}
				events.first() as LobbyPowerEvent.Feedback
			}

			assertFalse(feedback.isError)
			assertTrue(feedback.message.contains("切换到待机模式"))
			assertTrue(fakeSession.started)
			assertTrue(fakeSession.gotoBedCalled)
			assertTrue(fakeSession.stopped)
			assertTrue(fakeSession.disposed)
			assertTrue(controller.powerStates.value.isEmpty())
			collectJob.cancel()
		} finally {
			scope.cancel()
		}
	}

	@Test
	fun sleepHost_handlesPinRequestAndForwardsPin() = runBlocking {
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
		try {
			val hostsFlow = MutableStateFlow(listOf(sampleDiscoveredHost(DiscoveryHost.State.READY)))
			val fakeSession = FakeSleepSession().apply {
				behavior = { s ->
					scope.launch(Dispatchers.Default) {
						delay(15L)
						s.onEvent?.invoke(LobbySleepEvent.LoginPinRequested(pinIncorrect = false))
					}
				}
			}

			val controller = LobbyPowerController(
				scope = scope,
				discoveryObserverProvider = { hostsFlow to {} },
				wakeTransport = FakeWakeTransport(),
				sleepSessionFactory = object : LobbySleepSessionFactory {
					override fun create(connectInfo: ConnectInfo): LobbySleepSession = fakeSession
				},
				ioDispatcher = Dispatchers.Default,
				sleepConnectTimeoutMs = 40L,
				sleepPinWaitTimeoutMs = 2_000L,
				sleepMinFlushMs = 20L,
				sleepConfirmWaitMs = 100L,
				sleepPostDiscoveryWaitMs = 100L
			)

			val events = mutableListOf<LobbyPowerEvent>()
			val collectJob = launch { controller.events.collect { events.add(it) } }

			val host = sampleUnifiedHost(DiscoveryHost.State.READY)
			controller.sleepHost(host)

			val prompt = withTimeout(2_000L) {
				controller.pinPrompt.first { it != null }!!
			}
			assertEquals(host.uniqueKey, prompt.hostKey)
			assertFalse(prompt.pinIncorrect)

			controller.submitLoginPin(host.uniqueKey, "1234")
			assertEquals("1234", fakeSession.submittedPin)
			assertNull(controller.pinPrompt.value)

			fakeSession.onEvent?.invoke(LobbySleepEvent.Connected)
			hostsFlow.value = listOf(sampleDiscoveredHost(DiscoveryHost.State.STANDBY))
			fakeSession.onEvent?.invoke(LobbySleepEvent.Quit(1, "Stopped"))

			val feedback = withTimeout(2_000L) {
				while (events.isEmpty()) {
					delay(10L)
				}
				events.first() as LobbyPowerEvent.Feedback
			}

			assertFalse(feedback.isError)
			assertTrue(fakeSession.gotoBedCalled)
			assertTrue(fakeSession.disposed)
			collectJob.cancel()
		} finally {
			scope.cancel()
		}
	}

	@Test
	fun sleepHost_reportsRpInUseErrorAndDisposesSession() = runBlocking {
		val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
		try {
			val hostsFlow = MutableStateFlow(listOf(sampleDiscoveredHost(DiscoveryHost.State.READY)))
			val fakeSession = FakeSleepSession().apply {
				behavior = { s ->
					scope.launch(Dispatchers.Default) {
						delay(15L)
						s.onEvent?.invoke(LobbySleepEvent.Quit(4, "Remote Play on Console is already in use"))
					}
				}
			}

			val controller = LobbyPowerController(
				scope = scope,
				discoveryObserverProvider = { hostsFlow to {} },
				wakeTransport = FakeWakeTransport(),
				sleepSessionFactory = object : LobbySleepSessionFactory {
					override fun create(connectInfo: ConnectInfo): LobbySleepSession = fakeSession
				},
				ioDispatcher = Dispatchers.Default,
				sleepConnectTimeoutMs = 2_000L,
				sleepMinFlushMs = 20L,
				sleepConfirmWaitMs = 100L,
				sleepPostDiscoveryWaitMs = 100L
			)

			val events = mutableListOf<LobbyPowerEvent>()
			val collectJob = launch { controller.events.collect { events.add(it) } }

			controller.sleepHost(sampleUnifiedHost(DiscoveryHost.State.READY))

			val feedback = withTimeout(2_000L) {
				while (events.isEmpty()) {
					delay(10L)
				}
				events.first() as LobbyPowerEvent.Feedback
			}

			assertTrue(feedback.isError)
			assertTrue(feedback.message.contains("占用"))
			assertFalse(fakeSession.gotoBedCalled)
			assertTrue(fakeSession.stopped)
			assertTrue(fakeSession.disposed)
			collectJob.cancel()
		} finally {
			scope.cancel()
		}
	}
}
