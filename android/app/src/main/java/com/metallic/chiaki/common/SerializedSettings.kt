// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.room.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.metallic.chiaki.R
import com.metallic.chiaki.lib.Target
import com.metallic.chiaki.render.ScaleMode
import com.metallic.chiaki.render.ShaderConfig
import com.metallic.chiaki.render.ShaderPreferences
import com.metallic.chiaki.render.SharpeningMode
import com.metallic.chiaki.render.VideoPreset
import com.metallic.chiaki.render.VideoPresetStore
import com.metallic.chiaki.runtime.RuntimeKnobs
import com.metallic.chiaki.runtime.RuntimeKnobsStore
import com.squareup.moshi.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException

@JsonClass(generateAdapter = true)
data class SerializedRegisteredHost(
	@Json(name = "target") val target: Target,
	@Json(name = "ap_ssid") val apSsid: String?,
	@Json(name = "ap_bssid") val apBssid: String?,
	@Json(name = "ap_key") val apKey: String?,
	@Json(name = "ap_name") val apName: String?,
	@Json(name = "server_mac") val serverMac: MacAddress,
	@Json(name = "server_nickname") val serverNickname: String?,
	@Json(name = "rp_regist_key") val rpRegistKey: ByteArray,
	@Json(name = "rp_key_type") val rpKeyType: Int,
	@Json(name = "rp_key") val rpKey: ByteArray,
	@Json(name = "console_pin") val consolePin: String? = null,
	@Json(name = "hidden_host") val hiddenHost: Boolean = false
){
	constructor(registeredHost: RegisteredHost) : this(
		registeredHost.target,
		registeredHost.apSsid,
		registeredHost.apBssid,
		registeredHost.apKey,
		registeredHost.apName,
		registeredHost.serverMac,
		registeredHost.serverNickname,
		registeredHost.rpRegistKey,
		registeredHost.rpKeyType,
		registeredHost.rpKey,
		registeredHost.consolePin,
		registeredHost.hiddenHost
	)

	override fun equals(other: Any?): Boolean
	{
		if(this === other) return true
		if(javaClass != other?.javaClass) return false
		other as SerializedRegisteredHost
		if(target != other.target) return false
		if(apSsid != other.apSsid) return false
		if(apBssid != other.apBssid) return false
		if(apKey != other.apKey) return false
		if(apName != other.apName) return false
		if(serverMac != other.serverMac) return false
		if(serverNickname != other.serverNickname) return false
		if(!rpRegistKey.contentEquals(other.rpRegistKey)) return false
		if(rpKeyType != other.rpKeyType) return false
		if(!rpKey.contentEquals(other.rpKey)) return false
		if(consolePin != other.consolePin) return false
		if(hiddenHost != other.hiddenHost) return false
		return true
	}

	override fun hashCode(): Int
	{
		var result = target.hashCode()
		result = 31 * result + (apSsid?.hashCode() ?: 0)
		result = 31 * result + (apBssid?.hashCode() ?: 0)
		result = 31 * result + (apKey?.hashCode() ?: 0)
		result = 31 * result + (apName?.hashCode() ?: 0)
		result = 31 * result + serverMac.hashCode()
		result = 31 * result + (serverNickname?.hashCode() ?: 0)
		result = 31 * result + rpRegistKey.contentHashCode()
		result = 31 * result + rpKeyType
		result = 31 * result + rpKey.contentHashCode()
		result = 31 * result + (consolePin?.hashCode() ?: 0)
		result = 31 * result + hiddenHost.hashCode()
		return result
	}
}

@JsonClass(generateAdapter = true)
data class SerializedManualHost(
	@Json(name = "host") val host: String,
	@Json(name = "server_mac") val serverMac: MacAddress?
)

@JsonClass(generateAdapter = true)
data class SerializedRuntimeKnobs(
	@Json(name = "low_latency_mode") val lowLatencyMode: String = "vendor",
	@Json(name = "reorder_timeout_us") val reorderTimeoutUs: Int = 2000,
	@Json(name = "fec_early_flush") val fecEarlyFlush: Boolean = true,
	@Json(name = "audio_backend") val audioBackend: String = "libopus",
	@Json(name = "audio_prefill_frames") val audioPrefillFrames: Int = 2,
	@Json(name = "oboe_sharing_mode") val oboeSharingMode: String = "shared",
	@Json(name = "background_mode") val backgroundMode: String = "pip",
	@Json(name = "force_gl_pipeline") val forceGlPipeline: Boolean = false,
	@Json(name = "recvmmsg_enabled") val recvmmsgEnabled: Boolean = true,
	@Json(name = "refresh_rate_policy") val refreshRatePolicy: String = "low_latency_120hz"
)
{
	fun toRuntimeKnobs(): RuntimeKnobs = RuntimeKnobs(
		lowLatencyMode = RuntimeKnobsStore.normalizeLowLatencyMode(lowLatencyMode),
		reorderTimeoutUs = reorderTimeoutUs.coerceIn(0, 16000),
		fecEarlyFlush = fecEarlyFlush,
		audioBackend = RuntimeKnobsStore.normalizeAudioBackend(audioBackend),
		audioPrefillFrames = audioPrefillFrames.coerceIn(1, 4),
		oboeSharingMode = RuntimeKnobsStore.normalizeOboeSharingMode(oboeSharingMode),
		backgroundMode = RuntimeKnobsStore.normalizeBackgroundMode(backgroundMode),
		forceGlPipeline = forceGlPipeline,
		recvmmsgEnabled = recvmmsgEnabled,
		refreshRatePolicy = RuntimeKnobsStore.normalizeRefreshRatePolicy(refreshRatePolicy)
	)

	companion object
	{
		fun fromRuntimeKnobs(knobs: RuntimeKnobs): SerializedRuntimeKnobs = SerializedRuntimeKnobs(
			lowLatencyMode = knobs.lowLatencyMode,
			reorderTimeoutUs = knobs.reorderTimeoutUs,
			fecEarlyFlush = knobs.fecEarlyFlush,
			audioBackend = knobs.audioBackend,
			audioPrefillFrames = knobs.audioPrefillFrames,
			oboeSharingMode = knobs.oboeSharingMode,
			backgroundMode = knobs.backgroundMode,
			forceGlPipeline = knobs.forceGlPipeline,
			recvmmsgEnabled = knobs.recvmmsgEnabled,
			refreshRatePolicy = knobs.refreshRatePolicy
		)
	}
}

@JsonClass(generateAdapter = true)
data class SerializedShaderConfig(
	@Json(name = "force_gl_pipeline") val forceGlPipeline: Boolean = false,
	@Json(name = "scale_mode") val scaleMode: String = ScaleMode.FIT.id,
	@Json(name = "custom_zoom") val customZoom: Float = 1.0f,
	@Json(name = "shadow_boost_percent") val shadowBoostPercent: Int = 0,
	@Json(name = "sharpening_mode") val sharpeningMode: String = SharpeningMode.OFF.id,
	@Json(name = "sharpening_strength") val sharpeningStrength: Float = 0.5f,
	@Json(name = "debanding_enabled") val debandingEnabled: Boolean = false,
	@Json(name = "debanding_threshold") val debandingThreshold: Float = 0.35f,
	@Json(name = "debanding_iterations") val debandingIterations: Int = 2,
	@Json(name = "brightness") val brightness: Float = 0.0f,
	@Json(name = "contrast") val contrast: Float = 1.0f,
	@Json(name = "saturation") val saturation: Float = 1.0f,
	@Json(name = "gamma") val gamma: Float = 1.0f,
	@Json(name = "color_temperature") val colorTemperature: Float = 0.0f,
	@Json(name = "hdr_output") val hdrOutput: Boolean = false
)
{
	fun toShaderConfig(): ShaderConfig = ShaderConfig(
		forceGlPipeline = forceGlPipeline,
		scaleMode = ScaleMode.fromId(scaleMode),
		customZoom = customZoom,
		shadowBoostPercent = shadowBoostPercent,
		sharpeningMode = SharpeningMode.fromId(sharpeningMode),
		sharpeningStrength = sharpeningStrength,
		debandingEnabled = debandingEnabled,
		debandingThreshold = debandingThreshold,
		debandingIterations = debandingIterations,
		brightness = brightness,
		contrast = contrast,
		saturation = saturation,
		gamma = gamma,
		colorTemperature = colorTemperature,
		hdrOutput = hdrOutput
	)

	companion object
	{
		fun fromShaderConfig(config: ShaderConfig): SerializedShaderConfig = SerializedShaderConfig(
			forceGlPipeline = config.forceGlPipeline,
			scaleMode = config.scaleMode.id,
			customZoom = config.customZoom,
			shadowBoostPercent = config.shadowBoostPercent,
			sharpeningMode = config.sharpeningMode.id,
			sharpeningStrength = config.sharpeningStrength,
			debandingEnabled = config.debandingEnabled,
			debandingThreshold = config.debandingThreshold,
			debandingIterations = config.debandingIterations,
			brightness = config.brightness,
			contrast = config.contrast,
			saturation = config.saturation,
			gamma = config.gamma,
			colorTemperature = config.colorTemperature,
			hdrOutput = config.hdrOutput
		)
	}
}

@JsonClass(generateAdapter = true)
data class SerializedSettings(
	@Json(name = "registered_hosts") val registeredHosts: List<SerializedRegisteredHost>,
	@Json(name = "manual_hosts") val manualHosts: List<SerializedManualHost>,
	@Json(name = "profiles") val profiles: List<SerializedProfile> = emptyList(),
	@Json(name = "active_profile") val activeProfile: String = ProfileManager.DEFAULT_PROFILE,
	@Json(name = "video_presets") val videoPresets: List<VideoPreset> = emptyList(),
	@Json(name = "active_video_preset_id") val activeVideoPresetId: String? = null,
	@Json(name = "runtime_knobs") val runtimeKnobs: SerializedRuntimeKnobs? = null,
	@Json(name = "shader_config") val shaderConfig: SerializedShaderConfig? = null
)
{
	companion object
	{
		suspend fun fromDatabase(
			db: AppDatabase,
			profileManager: ProfileManager? = null,
			videoPresetStore: VideoPresetStore? = null,
			runtimeKnobsStore: RuntimeKnobsStore? = null,
			shaderPreferences: ShaderPreferences? = null
		): SerializedSettings
		{
			val registeredHosts = db.registeredHostDao().getAll().first()
			val manualHosts = db.manualHostDao().getAll().first()
			val shader = shaderPreferences?.load()
			val knobs = runtimeKnobsStore?.load()?.let { loaded ->
				if(shader != null) loaded.copy(forceGlPipeline = shader.forceGlPipeline) else loaded
			}
			return SerializedSettings(
				registeredHosts = registeredHosts.map { SerializedRegisteredHost(it) },
				manualHosts = manualHosts.map { manualHost ->
					SerializedManualHost(
						manualHost.host,
						manualHost.registeredHost?.let { registeredHostId ->
							registeredHosts.firstOrNull { it.id == registeredHostId }
						}?.serverMac
					)
				},
				profiles = profileManager?.exportProfiles().orEmpty(),
				activeProfile = profileManager?.getCurrentProfile() ?: ProfileManager.DEFAULT_PROFILE,
				videoPresets = videoPresetStore?.exportCustomPresets().orEmpty(),
				activeVideoPresetId = videoPresetStore?.getActivePresetId(),
				runtimeKnobs = knobs?.let { SerializedRuntimeKnobs.fromRuntimeKnobs(it) },
				shaderConfig = shader?.let { SerializedShaderConfig.fromShaderConfig(it) }
			)
		}
	}
}

internal object Base64Codec
{
	private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
	private val DECODE_TABLE = IntArray(128) { -1 }.apply {
		for(i in ALPHABET.indices) this[ALPHABET[i].code] = i
	}

	fun encode(input: ByteArray): String
	{
		if(input.isEmpty()) return ""
		val out = StringBuilder(((input.size + 2) / 3) * 4)
		var i = 0
		while(i < input.size)
		{
			val b0 = input[i].toInt() and 0xFF
			val b1 = if(i + 1 < input.size) input[i + 1].toInt() and 0xFF else 0
			val b2 = if(i + 2 < input.size) input[i + 2].toInt() and 0xFF else 0
			out.append(ALPHABET[b0 shr 2])
			out.append(ALPHABET[((b0 and 0x03) shl 4) or (b1 shr 4)])
			out.append(if(i + 1 < input.size) ALPHABET[((b1 and 0x0F) shl 2) or (b2 shr 6)] else '=')
			out.append(if(i + 2 < input.size) ALPHABET[b2 and 0x3F] else '=')
			i += 3
		}
		return out.toString()
	}

	fun decode(input: String): ByteArray
	{
		val clean = input.filter { !it.isWhitespace() }
		if(clean.isEmpty()) return ByteArray(0)
		val out = ByteArray((clean.length * 3) / 4)
		var outIdx = 0
		var i = 0
		while(i + 3 < clean.length)
		{
			val c0 = decodeChar(clean[i])
			val c1 = decodeChar(clean[i + 1])
			val c2 = if(clean[i + 2] == '=') -1 else decodeChar(clean[i + 2])
			val c3 = if(clean[i + 3] == '=') -1 else decodeChar(clean[i + 3])
			out[outIdx++] = ((c0 shl 2) or (c1 shr 4)).toByte()
			if(c2 >= 0) out[outIdx++] = (((c1 and 0x0F) shl 4) or (c2 shr 2)).toByte()
			if(c3 >= 0) out[outIdx++] = (((c2 and 0x03) shl 6) or c3).toByte()
			i += 4
		}
		return out.copyOf(outIdx)
	}

	private fun decodeChar(c: Char): Int
	{
		val code = c.code
		if(code >= DECODE_TABLE.size || DECODE_TABLE[code] < 0)
			throw IllegalArgumentException("Invalid Base64 character: $c")
		return DECODE_TABLE[code]
	}
}

private class ByteArrayJsonAdapter
{
	@ToJson fun toJson(byteArray: ByteArray) = Base64Codec.encode(byteArray)
	@FromJson fun fromJson(string: String) = Base64Codec.decode(string)
}

private fun moshi() =
	Moshi.Builder()
	.add(MacAddressJsonAdapter())
	.add(ByteArrayJsonAdapter())
	.build()

private fun Moshi.serializedSettingsAdapter() =
	adapter(SerializedSettings::class.java)
	.serializeNulls()

private const val KEY_FORMAT = "format"
private const val FORMAT = "chiaki-settings"
private const val KEY_VERSION = "version"
private const val MIN_SUPPORTED_VERSION = 2
private const val VERSION = 3
private const val KEY_SETTINGS = "settings"

fun serializeSettingsToJson(settings: SerializedSettings): String
{
	val buffer = Buffer()
	val writer = JsonWriter.of(buffer)
	val adapter = moshi().serializedSettingsAdapter()
	writer.indent = "  "
	writer
		.beginObject()
		.name(KEY_FORMAT).value(FORMAT)
		.name(KEY_VERSION).value(VERSION)
		.name(KEY_SETTINGS)
	adapter.toJson(writer, settings)
	writer.endObject()
	return buffer.readUtf8()
}

fun deserializeSettingsFromJson(json: String): SerializedSettings
{
	val buffer = Buffer().writeUtf8(json)
	val reader = JsonReader.of(buffer)
	val adapter = moshi().serializedSettingsAdapter()

	var format: String? = null
	var version: Int? = null
	var settingsValue: Any? = null

	reader.beginObject()
	while(reader.hasNext())
	{
		when(reader.nextName())
		{
			KEY_FORMAT -> format = reader.nextString()
			KEY_VERSION -> version = reader.nextInt()
			KEY_SETTINGS -> settingsValue = reader.readJsonValue()
			else -> reader.skipValue()
		}
	}
	reader.endObject()

	if(format == null || version == null || settingsValue == null)
		throw IOException("Missing required settings fields")
	if(format != FORMAT)
		throw IOException("Invalid settings format: $format")
	if(version < MIN_SUPPORTED_VERSION || version > VERSION)
		throw IOException("Unsupported settings version: $version")

	return adapter.fromJsonValue(settingsValue)
		?: throw JsonDataException("Failed to parse settings payload")
}

suspend fun exportAllSettings(
	db: AppDatabase,
	profileManager: ProfileManager? = null,
	videoPresetStore: VideoPresetStore? = null,
	runtimeKnobsStore: RuntimeKnobsStore? = null,
	shaderPreferences: ShaderPreferences? = null
): String = withContext(Dispatchers.IO) {
	val settings = SerializedSettings.fromDatabase(
		db = db,
		profileManager = profileManager,
		videoPresetStore = videoPresetStore,
		runtimeKnobsStore = runtimeKnobsStore,
		shaderPreferences = shaderPreferences
	)
	serializeSettingsToJson(settings)
}

fun applyImportedAuxSettings(context: Context, settings: SerializedSettings)
{
	val appContext = context.applicationContext
	val profileManager = ProfileManager.create(appContext)
	val preferences = Preferences(appContext)
	val videoPresetStore = VideoPresetStore(appContext)
	val knobsStore = RuntimeKnobsStore(appContext)
	val shaderPreferences = ShaderPreferences(appContext)

	if(settings.profiles.isNotEmpty())
	{
		profileManager.importProfiles(settings.profiles, settings.activeProfile)
		val active = profileManager.getCurrentProfile()
		preferences.applyProfileSettings(profileManager.getProfileSettings(active))
	}
	if(settings.videoPresets.isNotEmpty() || settings.activeVideoPresetId != null)
	{
		videoPresetStore.importCustomPresets(settings.videoPresets, settings.activeVideoPresetId)
	}
	settings.shaderConfig?.let {
		shaderPreferences.save(it.toShaderConfig())
	}
	settings.runtimeKnobs?.let {
		val restoredKnobs = it.toRuntimeKnobs().let { knobs ->
			val shaderCfg = settings.shaderConfig
			if(shaderCfg != null) knobs.copy(forceGlPipeline = shaderCfg.forceGlPipeline) else knobs
		}
		knobsStore.save(restoredKnobs)
	}
	knobsStore.applyToNative()
}

fun exportAndShareAllSettings(activity: Activity, scope: CoroutineScope)
{
	val db = getDatabase(activity)
	val profileManager = ProfileManager.create(activity)
	val videoPresetStore = VideoPresetStore(activity)
	val runtimeKnobsStore = RuntimeKnobsStore(activity)
	val shaderPreferences = ShaderPreferences(activity)
	val dir = File(activity.cacheDir, "export_settings")
	dir.mkdirs()
	val file = File(dir, "chiaki-settings.json")
	scope.launch {
		val json = exportAllSettings(
			db = db,
			profileManager = profileManager,
			videoPresetStore = videoPresetStore,
			runtimeKnobsStore = runtimeKnobsStore,
			shaderPreferences = shaderPreferences
		)
		withContext(Dispatchers.IO) {
			file.writeText(json, Charsets.UTF_8)
		}
		val uri = FileProvider.getUriForFile(activity, fileProviderAuthority(activity), file)
		Intent(Intent.ACTION_SEND).also {
			it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			it.type = "application/json"
			it.putExtra(Intent.EXTRA_STREAM, uri)
			it.clipData = ClipData.newRawUri("", uri)
			activity.startActivity(Intent.createChooser(it, activity.getString(R.string.action_share_log)))
		}
	}
}

fun importSettingsFromUri(activity: Activity, uri: Uri, scope: CoroutineScope)
{
	fun loadFail(msg: String)
	{
		MaterialAlertDialogBuilder(activity)
			.setMessage(activity.getString(R.string.alert_message_import_failed, msg))
			.setPositiveButton(R.string.action_import_failed_ack) { _, _ -> }
			.create()
			.show()
	}

	try
	{
		val inputStream = activity.contentResolver.openInputStream(uri) ?: throw IOException()
		val json = inputStream.source().buffer().use { it.readUtf8() }
		val settings = deserializeSettingsFromJson(json)
		Log.i("SerializedSettings", "would import: $settings")

		MaterialAlertDialogBuilder(activity)
			.setMessage(activity.getString(R.string.alert_message_import,
				settings.registeredHosts.let {
					if(it.isEmpty())
						"-"
					else
						it.joinToString(separator = "") { host -> "\n - ${host.serverNickname ?: "?"} / ${host.serverMac}" }
				},
				settings.manualHosts.let {
					if(it.isEmpty())
						"-"
					else
						it.joinToString(separator = "") { host -> "\n - ${host.host} / ${host.serverMac ?: activity.getString(R.string.host_unregistered)}" }
				}
			))
			.setTitle(R.string.alert_title_import)
			.setNegativeButton(R.string.action_import_cancel) { _, _ ->  }
			.setPositiveButton(R.string.action_import_import) { _, _ ->
				scope.launch(Dispatchers.IO) {
					getDatabase(activity).importDao().import(settings)
					applyImportedAuxSettings(activity, settings)
				}
			}
			.create()
			.show()
	}
	catch(e: IOException)
	{
		e.printStackTrace()
		loadFail(e.message ?: "")
	}
	catch(e: JsonDataException)
	{
		e.printStackTrace()
		loadFail(e.message ?: "")
	}
}

@Dao
abstract class ImportDao
{
	@Insert
	abstract fun insertRegisteredHosts(hosts: List<RegisteredHost>)

	@Insert
	abstract fun insertManualHosts(hosts: List<ManualHost>)

	class IdWithMac(val id: Long, val mac: MacAddress)

	@Query("SELECT id, server_mac AS mac FROM registered_host WHERE server_mac IN (:macs)")
	abstract fun registeredHostsByMac(macs: List<MacAddress>): List<IdWithMac>

	@Transaction
	fun import(settings: SerializedSettings)
	{
		insertRegisteredHosts(
			settings.registeredHosts.map {
				RegisteredHost(
					target = it.target,
					apSsid = it.apSsid,
					apBssid = it.apBssid,
					apKey = it.apKey,
					apName = it.apName,
					serverMac = it.serverMac,
					serverNickname = it.serverNickname,
					rpRegistKey = it.rpRegistKey,
					rpKeyType = it.rpKeyType,
					rpKey = it.rpKey,
					consolePin = it.consolePin,
					hiddenHost = it.hiddenHost
				)
		})

		val macs = settings.manualHosts.mapNotNull { it.serverMac }
		val idMacs =
			if(macs.isNotEmpty())
				registeredHostsByMac(macs)
			else
				listOf()

		insertManualHosts(
			settings.manualHosts.map {
				ManualHost(
					host = it.host,
					registeredHost = idMacs.firstOrNull { regHost -> regHost.mac == it.serverMac }?.id
				)
		})
	}
}
