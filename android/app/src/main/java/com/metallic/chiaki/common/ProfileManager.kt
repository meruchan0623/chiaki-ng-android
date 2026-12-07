// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.common

import android.content.Context
import android.content.SharedPreferences
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types

@JsonClass(generateAdapter = true)
data class ProfileSettings(
	@Json(name = "resolution") val resolution: String = "720p",
	@Json(name = "fps") val fps: String = "60",
	@Json(name = "bitrate") val bitrate: Int? = null,
	@Json(name = "codec") val codec: String = "h265",
	@Json(name = "audio_buffer_size") val audioBufferSize: Int = 9600,
	@Json(name = "discovery_enabled") val discoveryEnabled: Boolean = true,
	@Json(name = "on_screen_controls_enabled") val onScreenControlsEnabled: Boolean = true,
	@Json(name = "touchpad_only_enabled") val touchpadOnlyEnabled: Boolean = false,
	@Json(name = "rumble_enabled") val rumbleEnabled: Boolean = true,
	@Json(name = "rumble_gain") val rumbleGain: Float = 1.0f,
	@Json(name = "motion_enabled") val motionEnabled: Boolean = true,
	@Json(name = "button_haptic_enabled") val buttonHapticEnabled: Boolean = true,
	@Json(name = "swap_cross_moon") val swapCrossMoon: Boolean = false,
	@Json(name = "log_verbose") val logVerbose: Boolean = false,
	@Json(name = "dualsense_direct_usb") val dualSenseDirectUsb: Boolean = true,
	@Json(name = "bluetooth_trigger_haptics") val bluetoothTriggerHaptics: Boolean = true,
	@Json(name = "menu_shortcut_enabled") val menuShortcutEnabled: Boolean = true,
	@Json(name = "streamer_mode") val streamerMode: Boolean = false,
	@Json(name = "background_mode") val backgroundMode: String = "pip",
	@Json(name = "prompt_sleep_on_disconnect") val promptSleepOnDisconnect: Boolean = true,
	@Json(name = "psn_auth_token") val psnAuthToken: String? = null,
	@Json(name = "psn_refresh_token") val psnRefreshToken: String? = null,
	@Json(name = "psn_auth_token_expiry_epoch_sec") val psnAuthTokenExpiryEpochSec: Long? = null,
	@Json(name = "psn_account_id") val psnAccountId: String? = null
)

@JsonClass(generateAdapter = true)
data class SerializedProfile(
	@Json(name = "name") val name: String,
	@Json(name = "settings") val settings: ProfileSettings = ProfileSettings()
)

interface ProfileStore
{
	fun getString(key: String, defaultValue: String?): String?
	fun putString(key: String, value: String?)
}

class InMemoryProfileStore : ProfileStore
{
	private val map = linkedMapOf<String, String?>()

	override fun getString(key: String, defaultValue: String?): String? =
		if(map.containsKey(key)) map[key] else defaultValue

	override fun putString(key: String, value: String?)
	{
		if(value == null)
			map.remove(key)
		else
			map[key] = value
	}
}

class SharedPreferencesProfileStore(private val prefs: SharedPreferences) : ProfileStore
{
	override fun getString(key: String, defaultValue: String?): String? =
		prefs.getString(key, defaultValue)

	override fun putString(key: String, value: String?)
	{
		prefs.edit().apply {
			if(value == null) remove(key) else putString(key, value)
		}.apply()
	}
}

class ProfileManager(private val store: ProfileStore)
{
	companion object
	{
		const val DEFAULT_PROFILE = "default"
		private const val KEY_ACTIVE_PROFILE = "chiaki.profile.active"
		private const val KEY_PROFILES_JSON = "chiaki.profile.all_json"

		fun create(context: Context): ProfileManager
		{
			val prefs = context.applicationContext.getSharedPreferences("chiaki_profiles", Context.MODE_PRIVATE)
			return ProfileManager(SharedPreferencesProfileStore(prefs))
		}
	}

	private val moshi = Moshi.Builder().build()
	private val listType = Types.newParameterizedType(List::class.java, SerializedProfile::class.java)
	private val listAdapter = moshi.adapter<List<SerializedProfile>>(listType)

	private fun loadMap(): LinkedHashMap<String, ProfileSettings>
	{
		val raw = store.getString(KEY_PROFILES_JSON, null)
		val result = linkedMapOf<String, ProfileSettings>()
		if(!raw.isNullOrBlank())
		{
			val parsed = listAdapter.fromJson(raw).orEmpty()
			for(p in parsed)
			{
				if(p.name.isNotBlank())
					result[p.name] = p.settings
			}
		}
		if(!result.containsKey(DEFAULT_PROFILE))
			result[DEFAULT_PROFILE] = ProfileSettings()
		return result
	}

	private fun saveMap(map: Map<String, ProfileSettings>)
	{
		val list = map.entries.map { SerializedProfile(it.key, it.value) }
		store.putString(KEY_PROFILES_JSON, listAdapter.toJson(list))
	}

	fun listProfiles(): List<String> = loadMap().keys.toList()

	fun getCurrentProfile(): String
	{
		val map = loadMap()
		val current = store.getString(KEY_ACTIVE_PROFILE, DEFAULT_PROFILE)
		return if(current != null && map.containsKey(current)) current else DEFAULT_PROFILE
	}

	fun setCurrentProfile(name: String): Boolean
	{
		val trimmed = name.trim()
		if(trimmed.isEmpty()) return false
		val map = loadMap()
		if(!map.containsKey(trimmed))
		{
			map[trimmed] = ProfileSettings()
			saveMap(map)
		}
		store.putString(KEY_ACTIVE_PROFILE, trimmed)
		return true
	}

	fun createProfile(name: String, settings: ProfileSettings = ProfileSettings()): Boolean
	{
		val trimmed = name.trim()
		if(trimmed.isEmpty()) return false
		val map = loadMap()
		if(map.containsKey(trimmed)) return false
		map[trimmed] = settings
		saveMap(map)
		return true
	}

	fun deleteProfile(name: String): Boolean
	{
		if(name == DEFAULT_PROFILE) return false
		val map = loadMap()
		if(map.remove(name) == null) return false
		saveMap(map)
		if(store.getString(KEY_ACTIVE_PROFILE, DEFAULT_PROFILE) == name)
			store.putString(KEY_ACTIVE_PROFILE, DEFAULT_PROFILE)
		return true
	}

	fun getProfileSettings(name: String = getCurrentProfile()): ProfileSettings =
		loadMap()[name] ?: ProfileSettings()

	fun saveProfileSettings(name: String, settings: ProfileSettings)
	{
		val trimmed = name.trim().ifEmpty { DEFAULT_PROFILE }
		val map = loadMap()
		map[trimmed] = settings
		saveMap(map)
	}

	fun exportProfiles(): List<SerializedProfile> =
		loadMap().entries.map { SerializedProfile(it.key, it.value) }

	fun importProfiles(profiles: List<SerializedProfile>, activeProfile: String?)
	{
		val map = linkedMapOf<String, ProfileSettings>()
		for(p in profiles)
		{
			val trimmed = p.name.trim()
			if(trimmed.isNotEmpty())
				map[trimmed] = p.settings
		}
		if(!map.containsKey(DEFAULT_PROFILE))
			map[DEFAULT_PROFILE] = ProfileSettings()
		saveMap(map)
		val targetActive = activeProfile?.trim()?.takeIf { map.containsKey(it) } ?: DEFAULT_PROFILE
		store.putString(KEY_ACTIVE_PROFILE, targetActive)
	}
}
