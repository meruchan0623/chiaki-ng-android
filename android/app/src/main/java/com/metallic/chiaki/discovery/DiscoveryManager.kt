// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.discovery

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.metallic.chiaki.common.MacAddress
import com.metallic.chiaki.common.ext.hexToByteArray
import com.metallic.chiaki.lib.CreateError
import com.metallic.chiaki.lib.DiscoveryHost
import com.metallic.chiaki.lib.DiscoveryService
import com.metallic.chiaki.lib.DiscoveryServiceOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets

val DiscoveryHost.serverMac get() = this.hostId?.hexToByteArray()?.let {
	if(it.size == MacAddress.LENGTH)
		MacAddress(it)
	else
		null
}

class DiscoveryManager(private val context: Context? = null)
{
	companion object
	{
		const val HOSTS_MAX: ULong = 16U
		const val DROP_PINGS: ULong = 3U
		const val PING_MS: ULong = 500U
		const val PORT = 987

		fun resolveDirectedBroadcastAddress(): String
		{
			try
			{
				val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
				val scored = mutableListOf<Pair<Int, String>>()
				for(iface in interfaces)
				{
					if(!iface.isUp || iface.isLoopback || iface.isPointToPoint)
						continue
					val name = iface.name.lowercase()
					if(name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("wg") || name.startsWith("utun"))
						continue
					val score = when
					{
						name.startsWith("wlan") || name.startsWith("wl") -> 100
						name.startsWith("eth") || name.startsWith("en") -> 80
						else -> 40
					}
					for(addr in iface.interfaceAddresses)
					{
						val inet = addr.address as? Inet4Address ?: continue
						if(inet.isLoopbackAddress || inet.isLinkLocalAddress)
							continue
						val bcast = addr.broadcast ?: continue
						scored.add(score to (bcast.hostAddress ?: continue))
					}
				}
				scored.maxByOrNull { it.first }?.second?.let { return it }
			}
			catch(e: Exception)
			{
				Log.w("DiscoveryManager", "Failed to resolve directed broadcast: ${e.message}")
			}
			return "255.255.255.255"
		}

		fun parseRegistKeyCredential(registKey: ByteArray): ULong?
		{
			val end = registKey.indexOfFirst { it == 0.toByte() }
			val raw = if(end >= 0) registKey.copyOfRange(0, end) else registKey
			val str = raw.toString(StandardCharsets.UTF_8).trim()
			if(str.isEmpty())
				return null
			return str.toULongOrNull(16)
		}
	}

	private var discoveryService: DiscoveryService? = null
	private var multicastLock: WifiManager.MulticastLock? = null
	private var activeBroadcastHost: String = "255.255.255.255"

	private val _discoveryActive = MutableStateFlow(false)
	val discoveryActive: StateFlow<Boolean> get() = _discoveryActive.asStateFlow()
	var active = false
		set(value)
		{
			field = value
			_discoveryActive.value = value
			updateService()
		}
	private var paused = false

	private val _discoveredHosts = MutableStateFlow<List<DiscoveryHost>>(listOf())
	val discoveredHosts: StateFlow<List<DiscoveryHost>> get() = _discoveredHosts.asStateFlow()

	fun resume()
	{
		paused = false
		updateService()
	}

	fun pause()
	{
		paused = true
		updateService()
	}

	fun dispose()
	{
		active = false
	}

	fun sendWakeup(host: String, registKey: ByteArray, ps5: Boolean): Boolean
	{
		val credential = parseRegistKeyCredential(registKey)
		if(credential == null)
		{
			Log.e("DiscoveryManager", "Failed to convert registKey to hex credential")
			return false
		}
		val targets = linkedSetOf<String>()
		val trimmedHost = host.trim()
		if(trimmedHost.isNotEmpty())
			targets.add(trimmedHost)
		val subnetBroadcast = resolveDirectedBroadcastAddress()
		if(subnetBroadcast.isNotBlank())
			targets.add(subnetBroadcast)
		targets.add("255.255.255.255")

		var anySuccess = false
		for(target in targets)
		{
			val err = DiscoveryService.wakeup(null, target, credential, ps5)
			if(err.isSuccess)
			{
				anySuccess = true
			}
			else
			{
				Log.w("DiscoveryManager", "Wakeup send to $target failed: $err")
			}
		}
		return anySuccess
	}

	private fun acquireMulticastLock()
	{
		val appCtx = context?.applicationContext ?: return
		if(multicastLock?.isHeld == true) return
		runCatching {
			val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
			multicastLock = wm.createMulticastLock("chiaki:discovery").apply {
				setReferenceCounted(false)
				acquire()
			}
		}
	}

	private fun releaseMulticastLock()
	{
		runCatching {
			if(multicastLock?.isHeld == true)
				multicastLock?.release()
		}
		multicastLock = null
	}

	private fun updateService()
	{
		if(active && !paused && discoveryService == null)
		{
			_discoveredHosts.value = listOf()
			acquireMulticastLock()
			activeBroadcastHost = resolveDirectedBroadcastAddress()
			try
			{
				discoveryService = DiscoveryService(DiscoveryServiceOptions(
					HOSTS_MAX, DROP_PINGS, PING_MS, InetSocketAddress(activeBroadcastHost, PORT)
				)) { hosts -> _discoveredHosts.value = hosts }
				Log.i("DiscoveryManager", "DiscoveryService started on broadcast $activeBroadcastHost")
			}
			catch(e: CreateError)
			{
				Log.e("DiscoveryManager", "Failed to start Discovery Service on $activeBroadcastHost: $e")
				if(activeBroadcastHost != "255.255.255.255")
				{
					runCatching {
						discoveryService = DiscoveryService(DiscoveryServiceOptions(
							HOSTS_MAX, DROP_PINGS, PING_MS, InetSocketAddress("255.255.255.255", PORT)
						)) { hosts -> _discoveredHosts.value = hosts }
					}
				}
			}
		}
		else if((!active || paused) && discoveryService != null)
		{
			val service = discoveryService ?: return
			service.dispose()
			discoveryService = null
			releaseMulticastLock()
			if(!active)
				_discoveredHosts.value = listOf()
		}
	}
}
