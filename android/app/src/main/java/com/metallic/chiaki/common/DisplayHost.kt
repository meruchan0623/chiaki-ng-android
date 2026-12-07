// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import com.metallic.chiaki.discovery.serverMac
import com.metallic.chiaki.lib.DiscoveryHost

enum class ConsoleChannelState {
	LAN_READY,
	LAN_STANDBY,
	CLOUD_REMOTE,
	OFFLINE_MEMORY,
	MANUAL_UNPAIRED
}

sealed class DisplayHost
{
	abstract val registeredHost: RegisteredHost?
	abstract val host: String
	abstract val name: String?
	abstract val id: String?
	abstract val isPS5: Boolean

	val isRegistered get() = registeredHost != null
}

class DiscoveredDisplayHost(
	override val registeredHost: RegisteredHost?,
	val discoveredHost: DiscoveryHost
): DisplayHost()
{
	override val host get() = discoveredHost.hostAddr ?: ""
	override val name get() = discoveredHost.hostName ?: registeredHost?.serverNickname
	override val id get() = discoveredHost.hostId ?: registeredHost?.serverMac?.toString()
	override val isPS5 get() = discoveredHost.isPS5

	override fun equals(other: Any?): Boolean =
		if(other !is DiscoveredDisplayHost)
			false
		else
			other.discoveredHost == discoveredHost && other.registeredHost == registeredHost

	override fun hashCode() = 31 * (registeredHost?.hashCode() ?: 0) + discoveredHost.hashCode()

	override fun toString() = "DiscoveredDisplayHost{${registeredHost}, ${discoveredHost}}"
}

class ManualDisplayHost(
	override val registeredHost: RegisteredHost?,
	val manualHost: ManualHost
): DisplayHost()
{
	override val host get() = manualHost.host
	override val name get() = registeredHost?.serverNickname
	override val id get() = registeredHost?.serverMac?.toString()
	override val isPS5: Boolean get() = registeredHost?.target?.isPS5 ?: false

	override fun equals(other: Any?): Boolean =
		if(other !is ManualDisplayHost)
			false
		else
			other.manualHost == manualHost && other.registeredHost == registeredHost

	override fun hashCode() = 31 * (registeredHost?.hashCode() ?: 0) + manualHost.hashCode()

	override fun toString() = "ManualDisplayHost{${registeredHost}, ${manualHost}}"
}

data class UnifiedDisplayHost(
	val uniqueKey: String,
	override val registeredHost: RegisteredHost?,
	val discoveredHost: DiscoveryHost? = null,
	val manualHost: ManualHost? = null,
	val cloudHost: PsnCloudHostRecord? = null,
	val metadata: ConsoleMetadata? = null
) : DisplayHost() {
	override val host: String
		get() = discoveredHost?.hostAddr?.takeIf { it.isNotBlank() }
			?: manualHost?.host?.takeIf { it.isNotBlank() }
			?: metadata?.lastKnownIp?.takeIf { it.isNotBlank() }
			?: ""

	override val name: String?
		get() = metadata?.customAlias?.takeIf { it.isNotBlank() }
			?: discoveredHost?.hostName?.takeIf { it.isNotBlank() }
			?: registeredHost?.serverNickname?.takeIf { it.isNotBlank() }
			?: cloudHost?.name?.takeIf { it.isNotBlank() }
			?: host.takeIf { it.isNotBlank() }

	override val id: String?
		get() = discoveredHost?.hostId
			?: registeredHost?.serverMac?.toString()
			?: cloudHost?.duid

	override val isPS5: Boolean
		get() = discoveredHost?.isPS5
			?: registeredHost?.target?.isPS5
			?: cloudHost?.isPs5
			?: metadata?.isPs5
			?: false

	val runningAppName: String?
		get() = discoveredHost?.runningAppName?.takeIf { it.isNotBlank() }

	val channelState: ConsoleChannelState
		get() = when {
			discoveredHost?.state == DiscoveryHost.State.READY -> ConsoleChannelState.LAN_READY
			discoveredHost?.state == DiscoveryHost.State.STANDBY -> ConsoleChannelState.LAN_STANDBY
			cloudHost != null && host.isBlank() -> ConsoleChannelState.CLOUD_REMOTE
			registeredHost != null -> ConsoleChannelState.OFFLINE_MEMORY
			else -> ConsoleChannelState.MANUAL_UNPAIRED
		}

	val qualityPreset: ConsoleQualityPreset
		get() = ConsoleQualityPreset.fromId(metadata?.qualityPreset)

	val effectiveCloudDuid: String?
		get() = cloudHost?.duid ?: metadata?.cloudDuid
}

object ConsoleAggregator {
	fun merge(
		manualHosts: List<ManualHost>,
		registeredHosts: List<RegisteredHost>,
		discoveredHosts: List<DiscoveryHost>,
		cloudHosts: List<PsnCloudHostRecord> = emptyList(),
		metadataMap: Map<String, ConsoleMetadata> = emptyMap()
	): List<UnifiedDisplayHost> {
		val regByMac = registeredHosts.associateBy { it.serverMac.toString().lowercase() }
		val regById = registeredHosts.associateBy { it.id }
		val manualByRegId = manualHosts.filter { it.registeredHost != null }.associateBy { it.registeredHost!! }
		val manualByHost = manualHosts.associateBy { it.host.trim().lowercase() }

		val result = linkedMapOf<String, UnifiedDisplayHost>()
		val consumedManualIds = mutableSetOf<Long>()
		val consumedRegMacs = mutableSetOf<String>()

		// 1. Live LAN discovered hosts (highest priority for IP/status)
		for (d in discoveredHosts) {
			val macKey = d.serverMac?.toString()?.lowercase()
			val reg = macKey?.let { regByMac[it] }
			val ipKey = d.hostAddr?.trim()?.lowercase()
			val linkedManual = reg?.let { manualByRegId[it.id] } ?: ipKey?.let { manualByHost[it] }
			if (linkedManual != null) consumedManualIds.add(linkedManual.id)
			if (macKey != null) consumedRegMacs.add(macKey)

			val uniqueKey = macKey ?: ipKey ?: "disc_${d.hostName}_${result.size}"
			result[uniqueKey] = UnifiedDisplayHost(
				uniqueKey = uniqueKey,
				registeredHost = reg,
				discoveredHost = d,
				manualHost = linkedManual,
				metadata = metadataMap[uniqueKey]
			)
		}

		// 2. Registered hosts that are currently standby/offline/not yet discovered
		for (reg in registeredHosts) {
			val macKey = reg.serverMac.toString().lowercase()
			if (macKey in consumedRegMacs) continue
			val linkedManual = manualByRegId[reg.id]
			if (linkedManual != null) consumedManualIds.add(linkedManual.id)
			consumedRegMacs.add(macKey)
			result[macKey] = UnifiedDisplayHost(
				uniqueKey = macKey,
				registeredHost = reg,
				manualHost = linkedManual,
				metadata = metadataMap[macKey]
			)
		}

		// 3. Remaining unmerged manual hosts
		for (m in manualHosts) {
			if (m.id in consumedManualIds) continue
			val reg = m.registeredHost?.let { regById[it] }
			val key = reg?.serverMac?.toString()?.lowercase() ?: "manual_${m.host.trim().lowercase()}"
			if (result.containsKey(key)) continue
			result[key] = UnifiedDisplayHost(
				uniqueKey = key,
				registeredHost = reg,
				manualHost = m,
				metadata = metadataMap[key]
			)
		}

		// 4. PSN cloud hosts (attach to existing matching registered host or add cloud card)
		for (cloud in cloudHosts) {
			val cloudKey = "cloud:${cloud.duid.lowercase()}"
			val matchingKey = result.entries.firstOrNull { (_, entry) ->
				entry.metadata?.cloudDuid?.equals(cloud.duid, ignoreCase = true) == true ||
					(entry.registeredHost != null &&
						entry.isPS5 == cloud.isPs5 &&
						entry.registeredHost.serverNickname?.equals(cloud.name, ignoreCase = true) == true)
			}?.key

			if (matchingKey != null) {
				val existing = result[matchingKey]!!
				result[matchingKey] = existing.copy(cloudHost = cloud)
			} else {
				result[cloudKey] = UnifiedDisplayHost(
					uniqueKey = cloudKey,
					registeredHost = null,
					cloudHost = cloud,
					metadata = metadataMap[cloudKey]
				)
			}
		}

		return result.values.toList()
	}
}
