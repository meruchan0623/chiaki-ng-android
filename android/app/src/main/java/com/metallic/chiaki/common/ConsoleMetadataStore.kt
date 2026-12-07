// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import android.content.Context
import android.content.SharedPreferences
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ConsoleQualityPreset(val id: String) {
    GLOBAL("global"),
    LOW_LATENCY("low_latency"),
    HDR_NATIVE("hdr_native"),
    WEAK_NETWORK("weak_network");

    companion object {
        fun fromId(id: String?): ConsoleQualityPreset =
            entries.firstOrNull { it.id == id } ?: GLOBAL
    }
}

@JsonClass(generateAdapter = true)
data class ConsoleMetadata(
    @Json(name = "key") val key: String,
    @Json(name = "last_known_ip") val lastKnownIp: String? = null,
    @Json(name = "custom_alias") val customAlias: String? = null,
    @Json(name = "quality_preset") val qualityPreset: String = ConsoleQualityPreset.GLOBAL.id,
    @Json(name = "cloud_duid") val cloudDuid: String? = null,
    @Json(name = "is_ps5") val isPs5: Boolean = true,
    @Json(name = "last_seen_ms") val lastSeenMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class PsnCloudHostRecord(
    @Json(name = "duid") val duid: String,
    @Json(name = "name") val name: String,
    @Json(name = "is_ps5") val isPs5: Boolean,
    @Json(name = "remote_play_enabled") val remotePlayEnabled: Boolean = true
)

class ConsoleMetadataStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val moshi = Moshi.Builder().build()
    private val metaListType = Types.newParameterizedType(List::class.java, ConsoleMetadata::class.java)
    private val metaAdapter = moshi.adapter<List<ConsoleMetadata>>(metaListType)
    private val cloudListType = Types.newParameterizedType(List::class.java, PsnCloudHostRecord::class.java)
    private val cloudAdapter = moshi.adapter<List<PsnCloudHostRecord>>(cloudListType)

    private val _metadataFlow = MutableStateFlow(loadMetadataMap())
    val metadataFlow: StateFlow<Map<String, ConsoleMetadata>> = _metadataFlow.asStateFlow()

    private val _cloudHostsFlow = MutableStateFlow(loadCloudHosts())
    val cloudHostsFlow: StateFlow<List<PsnCloudHostRecord>> = _cloudHostsFlow.asStateFlow()

    private fun loadMetadataMap(): Map<String, ConsoleMetadata> {
        val raw = prefs.getString(KEY_METADATA_JSON, null) ?: return emptyMap()
        return runCatching {
            metaAdapter.fromJson(raw).orEmpty().associateBy { it.key.lowercase() }
        }.getOrDefault(emptyMap())
    }

    private fun saveMetadataMap(map: Map<String, ConsoleMetadata>) {
        prefs.edit().putString(KEY_METADATA_JSON, metaAdapter.toJson(map.values.toList())).apply()
        _metadataFlow.value = map
    }

    fun get(key: String): ConsoleMetadata? = _metadataFlow.value[key.lowercase()]

    fun updateDiscoveryObservation(macKey: String, ip: String?, isPs5: Boolean, nowMs: Long = System.currentTimeMillis()) {
        if (macKey.isBlank()) return
        val normalized = macKey.lowercase()
        val current = _metadataFlow.value.toMutableMap()
        val prev = current[normalized] ?: ConsoleMetadata(key = normalized)
        val cleanIp = ip?.takeIf { it.isNotBlank() } ?: prev.lastKnownIp
        if (prev.lastKnownIp == cleanIp && prev.isPs5 == isPs5 && (nowMs - prev.lastSeenMs) < 15_000L) {
            return
        }
        current[normalized] = prev.copy(
            lastKnownIp = cleanIp,
            isPs5 = isPs5,
            lastSeenMs = nowMs
        )
        saveMetadataMap(current)
    }

    fun setAlias(key: String, alias: String?) {
        val normalized = key.lowercase()
        val current = _metadataFlow.value.toMutableMap()
        val prev = current[normalized] ?: ConsoleMetadata(key = normalized)
        current[normalized] = prev.copy(customAlias = alias?.trim()?.takeIf { it.isNotEmpty() })
        saveMetadataMap(current)
    }

    fun setQualityPreset(key: String, preset: ConsoleQualityPreset) {
        val normalized = key.lowercase()
        val current = _metadataFlow.value.toMutableMap()
        val prev = current[normalized] ?: ConsoleMetadata(key = normalized)
        current[normalized] = prev.copy(qualityPreset = preset.id)
        saveMetadataMap(current)
    }

    fun setCloudDuid(key: String, duid: String?) {
        val normalized = key.lowercase()
        val current = _metadataFlow.value.toMutableMap()
        val prev = current[normalized] ?: ConsoleMetadata(key = normalized)
        current[normalized] = prev.copy(cloudDuid = duid?.takeIf { it.isNotBlank() })
        saveMetadataMap(current)
    }

    private fun loadCloudHosts(): List<PsnCloudHostRecord> {
        val raw = prefs.getString(KEY_CLOUD_HOSTS_JSON, null) ?: return emptyList()
        return runCatching { cloudAdapter.fromJson(raw).orEmpty() }.getOrDefault(emptyList())
    }

    fun saveCloudHosts(hosts: List<PsnCloudHostRecord>) {
        prefs.edit().putString(KEY_CLOUD_HOSTS_JSON, cloudAdapter.toJson(hosts)).apply()
        _cloudHostsFlow.value = hosts
    }

    companion object {
        private const val PREFS_NAME = "chiaki_console_metadata"
        private const val KEY_METADATA_JSON = "metadata_json"
        private const val KEY_CLOUD_HOSTS_JSON = "cloud_hosts_json"
    }
}
