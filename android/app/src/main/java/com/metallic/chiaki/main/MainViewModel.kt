// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.main

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import com.metallic.chiaki.common.*
import com.metallic.chiaki.discovery.DiscoveryManager
import com.metallic.chiaki.discovery.serverMac
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainViewModel(
	val database: AppDatabase,
	val preferences: Preferences,
	private val appContext: Context? = null
): ViewModel()
{
	val metadataStore: ConsoleMetadataStore? = appContext?.let { ConsoleMetadataStore(it) }

	val discoveryManager = DiscoveryManager(appContext).also {
		it.active = preferences.discoveryEnabled
		viewModelScope.launch {
			it.discoveryActive.collect { active ->
				preferences.discoveryEnabled = active
			}
		}
		if(metadataStore != null)
		{
			viewModelScope.launch(Dispatchers.IO) {
				it.discoveredHosts.collect { hosts ->
					for(host in hosts)
					{
						val mac = host.serverMac?.toString() ?: continue
						metadataStore.updateDiscoveryObservation(mac, host.hostAddr, host.isPS5)
					}
				}
			}
		}
	}

	private val lobbyPowerController: LobbyPowerController? by lazy {
		val ctx = appContext?.applicationContext ?: return@lazy null
		LobbyPowerController(
			scope = viewModelScope,
			discoveryObserverProvider = {
				if (discoveryManager.active) {
					discoveryManager.discoveredHosts to {}
				} else {
					val tempDiscovery = DiscoveryManager(ctx).apply {
						active = true
						resume()
					}
					tempDiscovery.discoveredHosts to { tempDiscovery.dispose() }
				}
			},
			wakeTransport = RealLobbyWakeTransport(ctx, discoveryManager),
			sleepSessionFactory = RealLobbySleepSessionFactory()
		)
	}

	val powerStates: StateFlow<Map<String, LobbyHostPowerState>>?
		get() = lobbyPowerController?.powerStates

	val pinPrompt: StateFlow<LobbyPinPrompt?>?
		get() = lobbyPowerController?.pinPrompt

	val powerEvents: SharedFlow<LobbyPowerEvent>?
		get() = lobbyPowerController?.events

	val displayHosts by lazy {
		val metaFlow = metadataStore?.metadataFlow
		val cloudFlow = metadataStore?.cloudHostsFlow
		if(metaFlow != null && cloudFlow != null)
		{
			combine(
				database.manualHostDao().getAll(),
				database.registeredHostDao().getVisible(),
				discoveryManager.discoveredHosts,
				cloudFlow,
				metaFlow
			) { manualHosts, registeredHosts, discoveredHosts, cloudHosts, metadataMap ->
				ConsoleAggregator.merge(
					manualHosts = manualHosts,
					registeredHosts = registeredHosts,
					discoveredHosts = discoveredHosts,
					cloudHosts = cloudHosts,
					metadataMap = metadataMap
				)
			}.asLiveData()
		}
		else
		{
			combine(
				database.manualHostDao().getAll(),
				database.registeredHostDao().getVisible(),
				discoveryManager.discoveredHosts
			) { manualHosts, registeredHosts, discoveredHosts ->
				ConsoleAggregator.merge(
					manualHosts = manualHosts,
					registeredHosts = registeredHosts,
					discoveredHosts = discoveredHosts
				)
			}.asLiveData()
		}
	}

	val discoveryActive by lazy {
		discoveryManager.discoveryActive.asLiveData()
	}

	fun deleteManualHost(manualHost: ManualHost)
	{
		viewModelScope.launch(Dispatchers.IO) {
			try {
				database.manualHostDao().delete(manualHost)
			} catch(_: Exception) {}
		}
	}

	fun deleteRegisteredHost(registeredHost: RegisteredHost)
	{
		viewModelScope.launch(Dispatchers.IO) {
			try {
				database.registeredHostDao().delete(registeredHost)
			} catch(_: Exception) {}
		}
	}

	fun renameConsole(uniqueKey: String, alias: String?)
	{
		metadataStore?.setAlias(uniqueKey, alias)
	}

	fun setConsoleQualityPreset(uniqueKey: String, preset: ConsoleQualityPreset)
	{
		metadataStore?.setQualityPreset(uniqueKey, preset)
	}

	fun wakeHost(host: UnifiedDisplayHost)
	{
		lobbyPowerController?.wakeHost(host)
	}

	fun sleepHost(host: UnifiedDisplayHost)
	{
		lobbyPowerController?.sleepHost(host)
	}

	fun toggleHostPower(host: UnifiedDisplayHost)
	{
		lobbyPowerController?.triggerPowerToggle(host)
	}

	fun cancelPowerOp(hostKey: String)
	{
		lobbyPowerController?.cancelOperation(hostKey)
	}

	fun cancelAllPowerOps()
	{
		lobbyPowerController?.cancelAll()
	}

	fun submitPowerPin(hostKey: String, pin: String)
	{
		lobbyPowerController?.submitLoginPin(hostKey, pin)
	}

	fun dismissPowerPin(hostKey: String)
	{
		lobbyPowerController?.dismissLoginPin(hostKey)
	}

	override fun onCleared()
	{
		super.onCleared()
		lobbyPowerController?.cancelAll()
		discoveryManager.dispose()
	}
}
